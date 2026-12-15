package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 停机补算的一段缺口（计划"实时值判出的报警也算"3.8；第十四轮存档第 5 题（3））。后端停了、库断了、矿上的报警没载入的那段时间，
 * 实时判定没跑：按日表把那段的读数按时间顺序一条条回放给<b>同一个</b>实时判定器（重启前没结束的已经接回来了，照读数收尾），
 * 判出当时该判出的平台报警，开始、结束都是读数的时间，记"补算出的"。纯内存，DbCollector 每取到一段日表调一次 {@link #feed}。
 *
 * <ul>
 * <li>日表只有测点、时间、状态位、读数：报警值、解除值、类型、位置用此刻实时表的（停机期间改了报警值的按改后的算）；实时表里已经没有的测点不判</li>
 * <li>比 from 早 {@link #warmup} 开始喂（只记状态、不判）：标校位从几点挂起（挂超 30 分钟不再信）、矿在不在线（10 分钟没读数算离线）要往前看。
 *     喂的第一条就带着标校位的按第一条算起——往前看的比 30 分钟长，这样算出来"挂没挂超 30 分钟"和实际一样</li>
 * <li><b>每条读数都判</b>（实时一轮 10 秒只看得到最新一条，郭家河那样整批晚传的中间读数实时看不到，补算反而看得到）；
 *     同一时刻的几条一起判；每过 10 秒把手上进行中的过一遍（读数不来了按"30 分钟没更新"收尾、矿离线收尾）</li>
 * <li>矿上的报警按回放到的那一刻的样子给判定器：还没开始的看不到，那一刻以后才结束的当时还没结束</li>
 * </ul>
 * 只在这个库的采集线程上用。
 */
final class MonitorBackfill {

    /** 每隔多久把进行中的过一遍（和实时一轮一样） */
    static final Duration SWEEP = Duration.ofSeconds(10);

    /** 喂读数从这开始（from − warmup） */
    final LocalDateTime warmFrom;
    /** 从这开始判（缺口的开始：上次判到哪；最多往回 48 小时） */
    final LocalDateTime from;
    /** 补到哪（开始补时库的时钟；回放到头还差得多就往后挪，见 DbCollector） */
    LocalDateTime to;
    /** 往后挪过几次 */
    int extended;

    private final RealtimeDetector detector;
    private final FanDualStopDetector fanDetector;
    private final FanGroups.Index fanIndex;
    private final SensorRules rules;
    private final Map<String, Sensor> meta;
    private final Set<String> mineCodes = new HashSet<>();
    /** 测点 → 回放到此刻最新的那条（拼成实时表的样子） */
    private final Map<String, Sensor> latest = new HashMap<>();
    /** 矿 → 最后一条读数的时间 */
    private final Map<String, LocalDateTime> mineSeen = new HashMap<>();
    /** 测点 → 这一段标校位从哪条读数起一直挂着 */
    private final Map<String, LocalDateTime> calRun = new HashMap<>();
    private LocalDateTime lastSweep;

    /** 统计：喂了几条读数、判了几步、判出几条（含后来对上矿上记录的） */
    long rows, steps;
    final Set<String> found = new HashSet<>();

    /**
     * @param sensors 此刻实时表的有效测点（报警值、类型、位置从这取）
     * @param warmup  比 from 早多久开始喂（DbCollector 给"标校位挂多久不再信 + 5 分钟"）
     */
    MonitorBackfill(RealtimeDetector detector, SensorRules rules, List<Mine> mines, List<Sensor> sensors, LocalDateTime from,
            LocalDateTime to, Duration warmup) {
        this(detector, null, rules, mines, sensors, from, to, warmup);
    }

    MonitorBackfill(RealtimeDetector detector, FanDualStopDetector fanDetector, SensorRules rules, List<Mine> mines, List<Sensor> sensors,
            LocalDateTime from, LocalDateTime to, Duration warmup) {
        this.detector = detector;
        this.fanDetector = fanDetector;
        this.fanIndex = fanDetector == null ? null : FanGroups.build(sensors, rules);
        this.rules = rules;
        this.from = from;
        this.to = to;
        this.warmFrom = from.minus(warmup);
        this.meta = new HashMap<>();
        for (Sensor s : sensors) meta.put(s.code(), s);
        for (Mine m : mines) mineCodes.add(m.code());
    }

    /**
     * 喂一段读数（[上一段的结尾, sliceEnd)，次序不要紧）并回放。
     *
     * @param ycbj 矿上报的（内存里全部的，去重后的）
     * @return 要写本机库的（这一段判出、变了的；写完由调用方标成已写）
     */
    List<Derived> feed(List<Monitor> slice, LocalDateTime sliceEnd, List<AlarmEvent> ycbj) {
        Map<String, List<AlarmEvent>> ycbjOf = new HashMap<>();
        for (AlarmEvent e : ycbj) if (e.fromMine()) ycbjOf.computeIfAbsent(e.sensor(), k -> new ArrayList<>(2)).add(e);
        List<Monitor> sorted = new ArrayList<>(slice);
        sorted.sort(Comparator.comparing(Monitor::time).thenComparing(Monitor::sensor));
        List<Derived> out = List.of();
        int i = 0;
        while (i < sorted.size()) {
            LocalDateTime t = sorted.get(i).time();
            List<Sensor> changed = new ArrayList<>();
            for (; i < sorted.size() && sorted.get(i).time().equals(t); i++) {
                Sensor s = apply(sorted.get(i));
                if (s != null) changed.add(s);
            }
            if (t.isBefore(from) || changed.isEmpty()) continue;
            out = step(t, changed, ycbjOf);
        }
        // 段尾：没有读数也把进行中的过一遍（读数不来了要收尾）
        if (!sliceEnd.isBefore(from) && (lastSweep == null || !sliceEnd.isBefore(lastSweep.plus(SWEEP)))) out = step(sliceEnd, List.of(), ycbjOf);
        return out;
    }

    /** 一条读数拼成"实时表里这个测点此刻的样子"；不是这几个矿的、实时表里已经没有的不要 */
    private Sensor apply(Monitor r) {
        Sensor m = meta.get(r.sensor());
        if (m == null || !mineCodes.contains(m.mine())) return null;
        rows++;
        boolean analog = "MN".equals(m.valueType());
        Double v = analog ? number(r.value()) : null;
        Sensor s = new Sensor(m.code(), m.mine(), m.station(), m.type(), m.address(), m.alarmMax(), m.unit(), v, analog ? null : r.value(),
                null, r.status(), r.time(), m.onDes(), m.offDes(), m.alarmMin(), m.disAlarmMax(), m.disAlarmMin(), m.cutoffMax(),
                m.valueType(), m.recoverMax(), m.relate());
        Sensor prev = latest.get(m.code());
        if (prev == null || !r.time().isBefore(prev.valueTime())) latest.put(m.code(), s);
        mineSeen.merge(m.mine(), r.time(), (a, b) -> b.isAfter(a) ? b : a);
        if ((r.status() & Codes.ST_CALIBRATE) == 0) calRun.remove(m.code());
        else calRun.putIfAbsent(m.code(), r.time());
        return s;
    }

    private List<Derived> step(LocalDateTime now, List<Sensor> changed, Map<String, List<AlarmEvent>> ycbjOf) {
        steps++;
        boolean sweep = lastSweep == null || !now.isBefore(lastSweep.plus(SWEEP));
        if (sweep) lastSweep = now;
        Set<String> offline = new HashSet<>();
        for (String c : mineCodes) {
            LocalDateTime seen = mineSeen.get(c);
            if (seen == null || seen.isBefore(now.minusMinutes(rules.mineOfflineMinutes()))) offline.add(c);
        }
        List<Derived> out = new ArrayList<>(detector.replay(now, changed, latest::get, offline, code -> asOf(ycbjOf.get(code), now),
                s -> calRun.get(s.code()), sweep));
        if (fanDetector != null) {
            out.addAll(fanDetector.replay(now, fanIndex, latest::get, offline, code -> asOf(ycbjOf.get(code), now)));
        }
        for (Derived d : out) if (d.backfilled) found.add(d.uid);
        return out;
    }

    /** 矿上这个测点的报警按 now 那一刻的样子：还没开始的不要；now 以后才结束的当时还没结束 */
    static List<AlarmEvent> asOf(List<AlarmEvent> es, LocalDateTime now) {
        if (es == null || es.isEmpty()) return List.of();
        List<AlarmEvent> out = new ArrayList<>(es.size());
        for (AlarmEvent e : es) {
            if (e.start().isAfter(now)) continue;
            if (!e.ended() || e.end() == null || !e.end().isAfter(now)) out.add(e);
            else out.add(e.withEnd(null, false));
        }
        return out;
    }

    private static Double number(String s) {
        if (s == null) return null;
        try {
            return Double.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
