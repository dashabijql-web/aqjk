package com.xkjt.aqjk.screen;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.MineFacts.GasAt;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 把一个库采到的东西算成快照（纯计算，不查库）。口径见改版计划第二阶段"4 件数据口径"，和这里的注释。
 */
final class SnapshotBuilder {

    /** 采集器手里此刻有的东西。sensors / events 是 null 表示这类数据还一次都没载入成功过。 */
    record Input(String db, String name, long version, Instant builtAt, LocalDateTime now, List<Mine> mines,
            List<Sensor> sensors, Map<String, LocalDateTime> lastUpload, List<AlarmEvent> events, StatBook stats, Part realtime,
            Part alarms, Part statsPart) {}

    private final SensorRules rules;
    private final CollectProperties p;

    SnapshotBuilder(SensorRules rules, CollectProperties p) {
        this.rules = rules;
        this.p = p;
    }

    DbSnapshot build(Input in) {
        LocalDateTime now = in.now();
        Map<String, List<Sensor>> sensorsByMine = new HashMap<>();
        Map<String, Sensor> sensorByCode = new HashMap<>();
        if (in.sensors() != null) for (Sensor s : in.sensors()) {
            sensorsByMine.computeIfAbsent(s.mine(), k -> new ArrayList<>()).add(s);
            sensorByCode.put(s.code(), s);
        }
        Map<String, List<AlarmEvent>> eventsByMine = new HashMap<>();
        if (in.events() != null)
            for (AlarmEvent e : in.events()) eventsByMine.computeIfAbsent(e.mine(), k -> new ArrayList<>()).add(e);

        Map<String, MineFacts> mines = new LinkedHashMap<>();
        for (Mine m : in.mines())
            mines.put(m.code(), mine(m, now, in.sensors() != null, sensorsByMine.getOrDefault(m.code(), List.of()), sensorByCode,
                    in.lastUpload() == null ? null : in.lastUpload().get(m.code()), eventsByMine.getOrDefault(m.code(), List.of()),
                    in.stats()));
        return new DbSnapshot(in.db(), in.name(), in.version(), in.builtAt(), now, in.realtime(), in.alarms(), in.statsPart(),
                Collections.unmodifiableMap(mines));
    }

    private MineFacts mine(Mine m, LocalDateTime now, boolean haveRealtime, List<Sensor> sensors, Map<String, Sensor> sensorByCode,
            LocalDateTime lastUpload, List<AlarmEvent> events, StatBook stats) {
        // 离线：服务器超过 mineOfflineMinutes 没收到这个矿的文件。实时表一次都没取到时也当离线（A5 另外标"连接中断"）
        boolean offline = !haveRealtime || lastUpload == null || lastUpload.isBefore(now.minusMinutes(rules.mineOfflineMinutes()));

        int[] kindTotal = new int[SensorKind.values().length], kindOnline = new int[SensorKind.values().length];
        int online = 0;
        Set<String> stations = new HashSet<>();
        Sensor ch4Max = null, coMax = null;
        for (Sensor s : sensors) {
            if (s.station() != null) stations.add(s.station());
            boolean on = !offline && online(s, now);
            if (on) online++;
            SensorKind k = rules.kindOf(m.code(), s.type(), s.address());
            if (k != null) {
                kindTotal[k.ordinal()]++;
                if (on) kindOnline[k.ordinal()]++;
            }
            // 最高值：井下环境的甲烷 / CO，有数据、不在标校（状态位标校，或报警状态是标校）
            if (on && (k == SensorKind.CH4 || k == SensorKind.CO) && s.value() != null && (s.status() & Codes.ST_CALIBRATE) == 0
                    && !Codes.T_CALIBRATE.equals(s.warn())) {
                if (k == SensorKind.CH4 && (ch4Max == null || s.value() > ch4Max.value())) ch4Max = s;
                if (k == SensorKind.CO && (coMax == null || s.value() > coMax.value())) coMax = s;
            }
        }
        List<KindCount> kinds = new ArrayList<>();
        for (SensorKind k : SensorKind.values()) kinds.add(new KindCount(k, kindTotal[k.ordinal()], kindOnline[k.ordinal()]));

        // 曲线：去掉这个测点标校、断线的时段
        Map<String, List<AlarmEvent>> masks = new HashMap<>();
        LocalDateTime trendFrom = now.truncatedTo(ChronoUnit.HOURS).minusHours(p.trendHours() - 1);
        for (AlarmEvent e : events)
            if ((Codes.T_CALIBRATE.equals(e.type()) || Codes.T_BREAK.equals(e.type())) && !e.until(now).isBefore(trendFrom))
                masks.computeIfAbsent(e.sensor(), k -> new ArrayList<>()).add(e);
        List<Double> ch4Trend = trend(m.code(), SensorKind.CH4, sensors, stats, masks, now);
        List<Double> coTrend = trend(m.code(), SensorKind.CO, sensors, stats, masks, now);

        // 进行中：每个 (测点, 类型) 只看开始时间最新的那条（老孤儿被新的盖掉）；它没结束、实时表报警状态正是这个类型、矿在线，才算
        Map<String, AlarmEvent> latest = new HashMap<>();
        for (AlarmEvent e : events) latest.merge(e.sensor() + "|" + e.type(), e, (a, b) -> b.start().isAfter(a.start()) ? b : a);
        List<LiveAlarm> ongoing = new ArrayList<>();
        Set<String> ongoingKeys = new HashSet<>();
        if (!offline) for (AlarmEvent e : latest.values()) {
            if (e.ended()) continue;
            Sensor s = sensorByCode.get(e.sensor());
            if (s == null || !e.type().equals(s.warn())) continue;
            ongoing.add(new LiveAlarm(e, s.value(), s.other()));
            ongoingKeys.add(e.key());
        }
        ongoing.sort(Comparator.comparing((LiveAlarm a) -> a.event().start()).reversed().thenComparing(a -> a.event().key()));

        LocalDateTime eventsFrom = now.minusHours(p.eventHours());
        List<AlarmEvent> recent = new ArrayList<>();
        for (AlarmEvent e : events) if (!e.start().isBefore(eventsFrom) || ongoingKeys.contains(e.key())) recent.add(e);

        return new MineFacts(m.code(), m.name(), m.region(), lastUpload, offline, sensors.size(), online, stations.size(),
                List.copyOf(kinds), offline ? null : gasAt(ch4Max), offline ? null : gasAt(coMax), ch4Trend, coTrend,
                List.copyOf(recent), List.copyOf(ongoing));
    }

    /** 有数据：近 onlineWindowMinutes 有实时值，状态位不是分站故障、不巡检、暂停、传感器故障（断线的测点照样在更新时间）。 */
    boolean online(Sensor s, LocalDateTime now) {
        return s.valueTime() != null && !s.valueTime().isBefore(now.minusMinutes(rules.onlineWindowMinutes()))
                && (s.status() & Codes.ST_NOT_REAL) == 0;
    }

    private static GasAt gasAt(Sensor s) {
        if (s == null) return null;
        return new GasAt(s.value(), s.alarmMax(), s.value() > 0 ? s.address() : null, s.code());
    }

    /** 每小时最高值：这个矿这类气体各测点的 5 分钟最大值，去掉和标校、断线时段重叠的段。 */
    private List<Double> trend(String mine, SensorKind kind, List<Sensor> sensors, StatBook stats, Map<String, List<AlarmEvent>> masks,
            LocalDateTime now) {
        int n = p.trendHours();
        Double[] out = new Double[n];
        if (stats == null || !stats.loaded()) return Collections.unmodifiableList(java.util.Arrays.asList(out));
        LocalDateTime first = now.truncatedTo(ChronoUnit.HOURS).minusHours(n - 1);
        for (Sensor s : sensors) {
            if (rules.envGas(mine, s.type(), s.address()) != kind) continue;
            List<AlarmEvent> mask = masks.getOrDefault(s.code(), List.of());
            for (StatBook.Slot slot : stats.slots(s.code(), first, now.plusMinutes(5))) {
                if (masked(slot, mask, now)) continue;
                int i = (int) ChronoUnit.HOURS.between(first, slot.start().truncatedTo(ChronoUnit.HOURS));
                if (i < 0 || i >= n) continue;
                if (out[i] == null || slot.max() > out[i]) out[i] = slot.max();
            }
        }
        return Collections.unmodifiableList(java.util.Arrays.asList(out));
    }

    private static boolean masked(StatBook.Slot slot, List<AlarmEvent> mask, LocalDateTime now) {
        for (AlarmEvent e : mask) if (e.overlaps(slot.start(), slot.end(), now)) return true;
        return false;
    }
}
