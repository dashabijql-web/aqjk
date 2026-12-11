package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.screen.Codes.Level;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.MineFacts.GasAt;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 把一个库采到的东西算成快照（纯计算，不查库）。口径见改版计划第二阶段"4 件数据口径"、A3"做了什么"，
 * 第十一轮评审后改的地方见 docs/布局评审-Gemini-第十一轮.md 的"逐条对照"（注释里写的 #N 就是那里的序号）。
 */
final class SnapshotBuilder {

    /** 同一测点几种报警开始时间相差多少以内算同一次事件（#6：超限 + 断电常常同一秒，也有先后报的） */
    static final Duration SAME_INCIDENT = Duration.ofMinutes(10);
    /** 没结束的标校（007）最近多久内开始的才当"正在标校"（#8：WARN_STATUS 会卡在 007，不单看它） */
    static final Duration CALIBRATE_OPEN_MAX = Duration.ofHours(2);
    /** 标校结束后多久内读数还可能没回落（#17；12-10 查库：读数 30～60 秒回零，状态位还会多挂 1～6 分钟） */
    static final Duration CALIBRATE_TAIL = Duration.ofMinutes(2);
    /** 标校前多遮一点（标气可能比报警记录先通上） */
    static final Duration CALIBRATE_HEAD = Duration.ofSeconds(30);
    /** 没结束、又不能确认还在进行的老记录（孤儿）最多遮多久（#16：不能把整条曲线遮掉） */
    static final Duration ORPHAN_CALIBRATE = Duration.ofMinutes(15);
    static final Duration ORPHAN_BREAK = Duration.ofMinutes(10);

    /**
     * 采集器手里此刻有的东西。sensors / events 是 null 表示这类数据还一次都没载入成功过。
     *
     * @param now      数据时刻：最后一次实时成功时库的时钟
     * @param lastSeen 矿编码 → 按库的时钟最后一次看到这个矿有新数据的时刻
     */
    record Input(String db, String name, long version, Instant builtAt, LocalDateTime now, List<Mine> mines,
            List<Sensor> sensors, Map<String, LocalDateTime> lastUpload, Map<String, LocalDateTime> lastSeen,
            List<AlarmEvent> events, StatBook stats, Part realtime, Part alarms, Part reconcile, Part statsPart) {}

    /** 一段遮挡（这段时间里这个测点的统计不算进曲线）。 */
    private record Span(LocalDateTime from, LocalDateTime to) {}

    private final SensorRules rules;
    private final CollectProperties p;

    SnapshotBuilder(SensorRules rules, CollectProperties p) {
        this.rules = rules;
        this.p = p;
    }

    DbSnapshot build(Input in) {
        Map<String, List<Sensor>> sensorsByMine = new HashMap<>();
        if (in.sensors() != null)
            for (Sensor s : in.sensors()) sensorsByMine.computeIfAbsent(s.mine(), k -> new ArrayList<>()).add(s);
        Map<String, List<AlarmEvent>> eventsByMine = new HashMap<>();
        if (in.events() != null)
            for (AlarmEvent e : in.events()) eventsByMine.computeIfAbsent(e.mine(), k -> new ArrayList<>()).add(e);

        Map<String, MineFacts> mines = new LinkedHashMap<>();
        for (Mine m : in.mines()) {
            LocalDateTime seen = in.lastSeen() == null ? null : in.lastSeen().get(m.code());
            LocalDateTime up = in.lastUpload() == null ? null : in.lastUpload().get(m.code());
            mines.put(m.code(), mine(m, in.now(), in.sensors() != null, in.events() != null,
                    sensorsByMine.getOrDefault(m.code(), List.of()), up, seen, eventsByMine.getOrDefault(m.code(), List.of()),
                    in.stats()));
        }
        return new DbSnapshot(in.db(), in.name(), in.version(), in.builtAt(), in.now(), in.realtime(), in.alarms(), in.reconcile(),
                in.statsPart(), Collections.unmodifiableMap(mines));
    }

    private MineFacts mine(Mine m, LocalDateTime now, boolean rtLoaded, boolean alLoaded, List<Sensor> sensors,
            LocalDateTime lastUpload, LocalDateTime lastSeen, List<AlarmEvent> events, StatBook stats) {
        // 离线：库连得上（now 是最后一次实时成功时库的时钟），但 mineOfflineMinutes 内没看到这个矿有新数据。
        // 实时一次都没取到时不算离线（不知道），A5 按库的状态标"连接中断"
        boolean offline = rtLoaded && (lastSeen == null || lastSeen.isBefore(now.minusMinutes(rules.mineOfflineMinutes())));

        // 每个测点每种报警类型最新的一条
        Map<String, Map<String, AlarmEvent>> latest = new HashMap<>();
        for (AlarmEvent e : events)
            latest.computeIfAbsent(e.sensor(), k -> new HashMap<>())
                    .merge(e.type(), e, (a, b) -> b.start().isAfter(a.start()) ? b : a);

        Map<String, Sensor> byCode = new HashMap<>();
        for (Sensor s : sensors) byCode.put(s.code(), s);
        // 标校引起的报警、故障（用户 12-11 定"标校不当报警"）：不进行中、不进报警列表（今日报警、逐小时、CO 超限次数都从列表算）
        Set<String> calCaused = calibrationCaused(events, latest, byCode, now);

        // ---- 进行中（不管矿在不在线先算出来）----
        List<LiveAlarm> live = new ArrayList<>();
        Set<String> overSensors = new HashSet<>(); // 正在超限的测点（标校刚结束时也照样算最高值）
        Set<String> breakSensors = new HashSet<>(); // 正在断线的测点（曲线遮到现在）
        for (Sensor s : sensors) {
            LiveAlarm a = liveOf(s, latest.get(s.code()), calCaused);
            if (a == null) continue;
            live.add(a);
            if (Codes.T_OVER.equals(a.event().type())) overSensors.add(s.code());
            if (Codes.T_BREAK.equals(a.event().type()) || a.companions().contains(Codes.T_BREAK)) breakSensors.add(s.code());
        }
        live.sort(Comparator.comparing((LiveAlarm a) -> a.event().start()).reversed().thenComparing(a -> a.event().key()));

        // ---- 测点：在线、7 类、最高值 ----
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
            if (on && (k == SensorKind.CH4 || k == SensorKind.CO) && s.value() != null
                    && !calibrating(s, latest.get(s.code()), overSensors.contains(s.code()), now)) {
                if (k == SensorKind.CH4 && higher(s, ch4Max)) ch4Max = s;
                if (k == SensorKind.CO && higher(s, coMax)) coMax = s;
            }
        }
        List<KindCount> kinds = new ArrayList<>();
        for (SensorKind k : SensorKind.values()) kinds.add(new KindCount(k, kindTotal[k.ordinal()], kindOnline[k.ordinal()]));
        GasAt ch4At = offline ? null : gasAt(ch4Max), coAt = offline ? null : gasAt(coMax);

        // ---- 曲线 ----
        LocalDateTime trendFrom = now.truncatedTo(ChronoUnit.HOURS).minusHours(p.trendHours() - 1);
        Map<String, List<Span>> masks = masks(events, latest, byCode, breakSensors, trendFrom, now);
        boolean fill = rtLoaded && !offline;
        Set<String> liveOver = new HashSet<>(); // 确实正在进行的超限（同一事件里有超限时主报警就是超限）
        for (LiveAlarm a : live)
            if (Codes.T_OVER.equals(a.event().type())) liveOver.add(a.event().key());
        List<Double> ch4Trend = trend(m.code(), SensorKind.CH4, sensors, stats, masks, events, liveOver, fill ? ch4At : null, fill, now);
        List<Double> coTrend = trend(m.code(), SensorKind.CO, sensors, stats, masks, events, liveOver, fill ? coAt : null, fill, now);

        // ---- 快照里给的报警 ----
        List<AlarmEvent> recent = null;
        List<LiveAlarm> ongoing = null, gasBefore = null;
        if (alLoaded) {
            LocalDateTime eventsFrom = now.minusHours(p.eventHours());
            Set<String> liveKeys = new HashSet<>();
            for (LiveAlarm a : live) {
                liveKeys.add(a.event().key());
                Map<String, AlarmEvent> bt = latest.get(a.event().sensor());
                for (String t : a.companions()) liveKeys.add(bt.get(t).key());
            }
            recent = new ArrayList<>();
            // eventHours 内开始的、进行中的，加上 eventHours 内结束的（持续两天多的长报警刚恢复，也要进"最近恢复"，第十二轮 #9）
            for (AlarmEvent e : events)
                if (!calCaused.contains(e.key()) && (!e.start().isBefore(eventsFrom) || liveKeys.contains(e.key())
                        || (e.ended() && e.end() != null && !e.end().isBefore(eventsFrom)))) recent.add(e);
            recent = List.copyOf(recent);
            if (rtLoaded) {
                ongoing = offline ? List.of() : List.copyOf(live);
                gasBefore = !offline ? List.of()
                        : live.stream().filter(a -> a.event().gas() != null && a.event().level() == Level.ALARM).toList();
            }
        }

        return new MineFacts(m.code(), m.name(), m.fullName(), m.region(), rtLoaded, alLoaded, lastUpload, lastSeen, offline,
                sensors.size(), online, stations.size(), List.copyOf(kinds), ch4At, coAt, ch4Trend, coTrend, recent, ongoing, gasBefore);
    }

    /**
     * 一个测点此刻进行中的报警（#6、#7）：先找和实时表报警状态完全对上的那条（这种类型最新的一条、没结束），
     * 同一测点开始时间相差 SAME_INCIDENT 以内、也没结束的别的类型算同一事件；主报警有超限就用超限（报警时刻、声音只认超限），
     * 其余放伴生类型。只要报警、故障、预警三档（标校不算进行中；标校引起的 calCaused 也不算）。
     */
    private static LiveAlarm liveOf(Sensor s, Map<String, AlarmEvent> byType, Set<String> calCaused) {
        if (s.warn() == null || byType == null || !counts(s.warn())) return null;
        AlarmEvent hit = byType.get(s.warn());
        if (hit == null || hit.ended() || calCaused.contains(hit.key())) return null;
        List<AlarmEvent> group = new ArrayList<>(List.of(hit));
        for (AlarmEvent o : byType.values())
            if (o != hit && !o.ended() && counts(o.type()) && !calCaused.contains(o.key())
                    && Duration.between(o.start(), hit.start()).abs().compareTo(SAME_INCIDENT) <= 0) group.add(o);
        AlarmEvent main = group.stream().filter(e -> Codes.T_OVER.equals(e.type())).findFirst().orElse(hit);
        List<String> comp = group.stream().filter(e -> e != main).map(AlarmEvent::type).sorted().toList();
        return new LiveAlarm(main, comp, s.value(), s.other(), switchText(s));
    }

    private static boolean counts(String type) {
        Level lv = Codes.level(type);
        return lv == Level.ALARM || lv == Level.FAULT || lv == Level.WARN;
    }

    /** 开关量此刻的文字：读数 0 / 1 按标准 B.2 表示什么（不用测点自己的 ON_DES / OFF_DES，见 {@link SensorTypes}）。模拟量是 null。 */
    static String switchText(Sensor s) {
        return SensorTypes.stateText(s.type(), s.other());
    }

    /**
     * 正在标校（#8、#17）：状态位是标校；或者这个测点最新的标校记录没结束、而且是 CALIBRATE_OPEN_MAX 内开始的；
     * 或者标校刚结束不到 CALIBRATE_TAIL、此刻又没在超限（读数可能还没回落）。实时表报警状态是 007 不单独算（会卡住）。
     */
    static boolean calibrating(Sensor s, Map<String, AlarmEvent> byType, boolean overNow, LocalDateTime now) {
        if ((s.status() & Codes.ST_CALIBRATE) != 0) return true;
        AlarmEvent c = byType == null ? null : byType.get(Codes.T_CALIBRATE);
        if (c == null) return false;
        if (!c.ended()) return !c.start().isBefore(now.minus(CALIBRATE_OPEN_MAX));
        return !overNow && !c.until(now).isBefore(now.minus(CALIBRATE_TAIL));
    }

    /** 有数据：近 onlineWindowMinutes 有实时值，状态位不是分站故障、不巡检、暂停、传感器故障（断线的测点照样在更新时间）。 */
    boolean online(Sensor s, LocalDateTime now) {
        return s.valueTime() != null && !s.valueTime().isBefore(now.minusMinutes(rules.onlineWindowMinutes()))
                && (s.status() & Codes.ST_NOT_REAL) == 0;
    }

    /** 最高值比较：读数大的（负的零漂当 0）；一样大时测点编码小的（每次刷新选同一个，报警值不来回跳；#20）。 */
    private static boolean higher(Sensor s, Sensor cur) {
        if (cur == null) return true;
        int c = Double.compare(gasValue(s), gasValue(cur));
        return c > 0 || (c == 0 && s.code().compareTo(cur.code()) < 0);
    }

    private static double gasValue(Sensor s) {
        return Math.max(0, s.value());
    }

    private static GasAt gasAt(Sensor s) {
        if (s == null) return null;
        double v = gasValue(s);
        return new GasAt(v, s.alarmMax(), v > 0 ? s.address() : null, s.code());
    }

    /**
     * 曲线要遮掉的时段（#16、#17）：标校 [开始 − 30 秒, 结束 + 2 分钟]，断线 [开始, 结束]。没结束的：
     * 确实还在进行（是这个测点这类最新的一条，标校有状态位或 2 小时内开始、断线正在进行中或状态位是传感器故障）才遮到现在，
     * 否则是孤儿，标校最多遮 15 分钟、断线 10 分钟——不然一条几个月前的孤儿会把整条曲线遮掉。
     */
    private static Map<String, List<Span>> masks(List<AlarmEvent> events, Map<String, Map<String, AlarmEvent>> latest,
            Map<String, Sensor> byCode, Set<String> breakSensors, LocalDateTime trendFrom, LocalDateTime now) {
        Map<String, List<Span>> out = new HashMap<>();
        for (AlarmEvent e : events) {
            Span sp;
            if (Codes.T_CALIBRATE.equals(e.type())) {
                sp = calSpan(e, latest, byCode, now);
            } else if (Codes.T_BREAK.equals(e.type())) {
                LocalDateTime to;
                if (e.ended()) {
                    to = e.end() == null ? e.start() : e.end();
                } else {
                    boolean newest = latest.get(e.sensor()).get(e.type()) == e;
                    Sensor s = byCode.get(e.sensor());
                    boolean going = newest
                            && (breakSensors.contains(e.sensor()) || (s != null && (s.status() & Codes.ST_SENSOR_FAULT) != 0));
                    to = going ? now : e.start().plus(ORPHAN_BREAK);
                }
                sp = new Span(e.start(), to);
            } else {
                continue;
            }
            if (sp.to().isBefore(trendFrom)) continue;
            out.computeIfAbsent(e.sensor(), k -> new ArrayList<>()).add(sp);
        }
        return out;
    }

    /**
     * 一次标校占的时段 [开始 − 30 秒, 结束 + 2 分钟]（曲线遮挡、标校引起的报警共用）。没结束的：确实还在标（是这个测点最新的一条标校，
     * 状态位是标校或 2 小时内开始）到现在，否则是孤儿，最多 15 分钟。
     */
    private static Span calSpan(AlarmEvent c, Map<String, Map<String, AlarmEvent>> latest, Map<String, Sensor> byCode,
            LocalDateTime now) {
        LocalDateTime from = c.start().minus(CALIBRATE_HEAD);
        if (c.ended()) return new Span(from, (c.end() == null ? c.start() : c.end()).plus(CALIBRATE_TAIL));
        boolean newest = latest.get(c.sensor()).get(c.type()) == c;
        Sensor s = byCode.get(c.sensor());
        boolean going = newest
                && ((s != null && (s.status() & Codes.ST_CALIBRATE) != 0) || !c.start().isBefore(now.minus(CALIBRATE_OPEN_MAX)));
        return new Span(from, going ? now : c.start().plus(ORPHAN_CALIBRATE));
    }

    /**
     * 标校引起的报警、故障（用户 12-11 定"标校不当报警"；接入标准的状态位里这叫"标校报警"，调校时数据不是真实情况）：
     * 同一测点、开始在一次标校的时段里（{@link #calSpan}），而且到此刻为止也没超出这个时段（已经结束的看结束时间、
     * 没结束的看现在）。标校时段过了还没恢复的照真报警，不藏真超限。12-11 查库：近 30 天三个库十几条，
     * 甲烷馈电异常和标校分秒不差的就有 6 条（不排掉会全屏、念出来）。
     */
    static Set<String> calibrationCaused(List<AlarmEvent> events, Map<String, Map<String, AlarmEvent>> latest,
            Map<String, Sensor> byCode, LocalDateTime now) {
        Map<String, List<Span>> spans = new HashMap<>();
        for (AlarmEvent c : events)
            if (Codes.T_CALIBRATE.equals(c.type()))
                spans.computeIfAbsent(c.sensor(), k -> new ArrayList<>()).add(calSpan(c, latest, byCode, now));
        if (spans.isEmpty()) return Set.of();
        Set<String> out = new HashSet<>();
        for (AlarmEvent e : events) {
            List<Span> ss = spans.get(e.sensor());
            if (ss == null || Codes.T_CALIBRATE.equals(e.type()) || !counts(e.type())) continue;
            LocalDateTime until = e.until(now);
            for (Span sp : ss)
                if (!e.start().isBefore(sp.from()) && !e.start().isAfter(sp.to()) && !until.isAfter(sp.to())) {
                    out.add(e.key());
                    break;
                }
        }
        return out;
    }

    /**
     * 每小时最高值：这个矿这类气体各测点的 5 分钟最大值，去掉和遮挡时段重叠的段。当前小时（最后一个点）矿在线时再并进
     * 此刻最高值和当前小时里这类气体超限的峰值（#18：刚过整点几分钟还没有统计）。统计没补齐时整条是空的（不是 0）。
     */
    private List<Double> trend(String mine, SensorKind kind, List<Sensor> sensors, StatBook stats, Map<String, List<Span>> masks,
            List<AlarmEvent> events, Set<String> liveOver, GasAt nowAt, boolean fill, LocalDateTime now) {
        int n = p.trendHours();
        Double[] out = new Double[n];
        if (stats == null || !stats.loaded()) return Collections.unmodifiableList(Arrays.asList(out));
        LocalDateTime hourStart = now.truncatedTo(ChronoUnit.HOURS);
        LocalDateTime first = hourStart.minusHours(n - 1);
        for (Sensor s : sensors) {
            if (rules.envGas(mine, s.type(), s.address()) != kind) continue;
            List<Span> mask = masks.getOrDefault(s.code(), List.of());
            for (StatBook.Slot slot : stats.slots(s.code(), first, now.plusMinutes(5))) {
                if (masked(slot, mask)) continue;
                int i = (int) ChronoUnit.HOURS.between(first, slot.start().truncatedTo(ChronoUnit.HOURS));
                if (i < 0 || i >= n) continue;
                if (out[i] == null || slot.max() > out[i]) out[i] = slot.max();
            }
        }
        if (fill) {
            Double v = out[n - 1];
            if (nowAt != null) v = v == null ? nowAt.value() : Math.max(v, nowAt.value());
            for (AlarmEvent e : events) {
                if (e.gas() != kind || !Codes.T_OVER.equals(e.type()) || e.maxValue() == null) continue;
                // 没结束的只认确实正在超限的（和实时表对上的那条）：12-11 0 点连真库看到 5 月、9 月没结束的孤儿超限
                // （标校通气触发的，峰值 500）被当成"到现在还在超"，当前小时一下变成 500
                if (!e.ended() && !liveOver.contains(e.key())) continue;
                if (!e.overlaps(hourStart, now.plusSeconds(1), now)) continue;
                // 和标校、断线遮挡时段重叠的不算：统计那几段已经遮掉了，峰值不能从这里加回来
                if (overlapsMask(e, masks.getOrDefault(e.sensor(), List.of()), now)) continue;
                v = v == null ? e.maxValue() : Math.max(v, e.maxValue());
            }
            out[n - 1] = v;
        }
        return Collections.unmodifiableList(Arrays.asList(out));
    }

    private static boolean masked(StatBook.Slot slot, List<Span> mask) {
        for (Span sp : mask) if (slot.start().isBefore(sp.to()) && slot.end().isAfter(sp.from())) return true;
        return false;
    }

    private static boolean overlapsMask(AlarmEvent e, List<Span> mask, LocalDateTime now) {
        for (Span sp : mask) if (e.overlaps(sp.from(), sp.to(), now)) return true;
        return false;
    }
}
