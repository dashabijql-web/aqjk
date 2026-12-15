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
import java.util.Objects;
import java.util.Set;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Codes.Level;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.MineFacts.GasAt;
import com.xkjt.aqjk.screen.MineFacts.GasRemoved;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Station;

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
    /** 3.9b：重启后第一份快照（不知道上一份里哪些在进行）时，断线 / 故障开始前这么久以内开始的甲烷 / CO 报警，当它是断线前就在报的（第十四轮 Gemini 的"如 2 小时内"） */
    static final Duration GAS_BREAK_FALLBACK = Duration.ofHours(2);
    /** 3.9c：矿上报着、读数回到报警值以下满这么久，加注"此刻读数已低于报警值"（第十四轮：不到 15 分钟的多是复电滞回、门限边上抖） */
    static final Duration RECOVERED_NOTE = Duration.ofMinutes(15);
    /** 3.9c：读数正常满这么久退出进行中（矿上的报警像是卡住了；ISA-18.2 的 stale alarm，用户 12-11 18:47 同意） */
    static final Duration RECOVERED_EXIT = Duration.ofHours(24);
    /** 3.9d：没结束、又不算进行中的矿上记录，开始这么久以后才当孤儿（刚报上来、实时表报警状态还没跟上的不算） */
    static final Duration ORPHAN_GRACE = SAME_INCIDENT;
    /** 3.9b：测点断线 / 故障时实时表报警状态会是这几种 */
    static final Set<String> FAULT_TYPES = Set.of(Codes.T_BREAK, Codes.T_STATION_POWER, Codes.T_STATION_DOWN);
    /** 3.9c：读数正常满 24 小时能退出的——报警档只认超限、断电（读数说得清；馈电异常看的是馈电状态，不看读数），故障档断线、基站断电、基站不通、超量程 */
    private static final Set<String> RECOVER_ALARM = Set.of(Codes.T_OVER, Codes.T_CUTOFF);
    private static final Set<String> RECOVER_FAULT = Set.of(Codes.T_BREAK, Codes.T_STATION_POWER, Codes.T_STATION_DOWN, Codes.T_OVER_RANGE);

    /**
     * 采集器手里此刻有的东西。sensors / events 是 null 表示这类数据还一次都没载入成功过。
     *
     * @param now         数据时刻：最后一次实时成功时库的时钟
     * @param lastSeen    矿编码 → 按库的时钟最后一次看到这个矿有新数据的时刻
     * @param prevLive    上一份快照里矿上报的、在进行中的报警 key（主报警 + 伴生）；重启后还没出过快照是 null（3.9b）
     * @param normalSince 测点编码 → 读数正常从几点起（库的时钟，见 {@link #readingNormal}；采集器每轮实时记，3.9c）
     * @param confirmed   矿上报警 key：平台先判出、对上了这条、按实时值看着还没完（见 {@link RealtimeDetector#confirmedYcbj}，3.10e）
     * @param gasRemoved  报着甲烷 / CO 被删的测点（采集器记的，30 分钟内的；3.10d）
     */
    record Input(String db, String name, long version, Instant builtAt, LocalDateTime now, List<Mine> mines,
            List<Sensor> sensors, List<Station> stations, Map<String, LocalDateTime> lastUpload, Map<String, LocalDateTime> lastSeen,
            List<AlarmEvent> events, StatBook stats, Part realtime, Part alarms, Part reconcile, Part statsPart, Set<String> prevLive,
            Map<String, LocalDateTime> normalSince, Set<String> confirmed, List<GasRemoved> gasRemoved,
            List<AlarmEvent> suppressedEvents) {

        Input(String db, String name, long version, Instant builtAt, LocalDateTime now, List<Mine> mines,
                List<Sensor> sensors, List<Station> stations, Map<String, LocalDateTime> lastUpload, Map<String, LocalDateTime> lastSeen,
                List<AlarmEvent> events, StatBook stats, Part realtime, Part alarms, Part reconcile, Part statsPart, Set<String> prevLive,
                Map<String, LocalDateTime> normalSince, Set<String> confirmed, List<GasRemoved> gasRemoved) {
            this(db, name, version, builtAt, now, mines, sensors, stations, lastUpload, lastSeen, events, stats, realtime, alarms, reconcile,
                    statsPart, prevLive, normalSince, confirmed, gasRemoved, List.of());
        }

        Input(String db, String name, long version, Instant builtAt, LocalDateTime now, List<Mine> mines, List<Sensor> sensors,
                Map<String, LocalDateTime> lastUpload, Map<String, LocalDateTime> lastSeen, List<AlarmEvent> events, StatBook stats,
                Part realtime, Part alarms, Part reconcile, Part statsPart, Set<String> prevLive,
                Map<String, LocalDateTime> normalSince, Set<String> confirmed, List<GasRemoved> gasRemoved) {
            this(db, name, version, builtAt, now, mines, sensors, List.of(), lastUpload, lastSeen, events, stats, realtime, alarms, reconcile,
                    statsPart, prevLive, normalSince, confirmed, gasRemoved, List.of());
        }

        Input(String db, String name, long version, Instant builtAt, LocalDateTime now, List<Mine> mines, List<Sensor> sensors,
                Map<String, LocalDateTime> lastUpload, Map<String, LocalDateTime> lastSeen, List<AlarmEvent> events, StatBook stats,
                Part realtime, Part alarms, Part reconcile, Part statsPart) {
            this(db, name, version, builtAt, now, mines, sensors, List.of(), lastUpload, lastSeen, events, stats, realtime, alarms, reconcile,
                    statsPart, null, Map.of(), Set.of(), List.of(), List.of());
        }
    }

    /** 快照，和这份快照里矿上报的、在进行中的报警 key（下一份快照的 prevLive）；报警或实时没载入过时 liveKeys 是 null（别拿它盖掉上一份的）。 */
    record Built(DbSnapshot snapshot, Set<String> liveKeys) {}

    /**
     * 矿上报的、此刻在进行中的（测点编码 → 那一条，见 {@link #liveOf}），和它们用到的报警 key（主报警 + 伴生）。
     * 快照和平台判定（3.9d：不在这里面的老记录不算"矿上正报着"）用同一份。
     */
    record MineLive(Map<String, LiveAlarm> bySensor, Set<String> keys) {}

    /** 一段遮挡（这段时间里这个测点的统计不算进曲线）。 */
    private record Span(LocalDateTime from, LocalDateTime to) {}

    private final SensorRules rules;
    private final CollectProperties p;

    SnapshotBuilder(SensorRules rules, CollectProperties p) {
        this.rules = rules;
        this.p = p;
    }

    DbSnapshot build(Input in) {
        return buildWithKeys(in).snapshot();
    }

    Built buildWithKeys(Input in) {
        Map<String, List<Sensor>> sensorsByMine = new HashMap<>();
        if (in.sensors() != null)
            for (Sensor s : in.sensors()) sensorsByMine.computeIfAbsent(s.mine(), k -> new ArrayList<>()).add(s);
        Map<String, List<Station>> stationsByMine = new HashMap<>();
        if (in.stations() != null)
            for (Station st : in.stations()) stationsByMine.computeIfAbsent(st.mine(), k -> new ArrayList<>()).add(st);
        Map<String, List<AlarmEvent>> eventsByMine = new HashMap<>();
        if (in.events() != null)
            for (AlarmEvent e : in.events()) eventsByMine.computeIfAbsent(e.mine(), k -> new ArrayList<>()).add(e);
        Map<String, List<AlarmEvent>> suppressedByMine = new HashMap<>();
        if (in.suppressedEvents() != null)
            for (AlarmEvent e : in.suppressedEvents()) suppressedByMine.computeIfAbsent(e.mine(), k -> new ArrayList<>()).add(e);
        Map<String, Map<String, AlarmEvent>> latest = latest(in.events());
        MineLive ml = in.sensors() == null || in.events() == null ? null
                : mineLive(in.sensors(), latest, in.now(), in.prevLive(), in.normalSince(), in.confirmed());

        Map<String, MineFacts> mines = new LinkedHashMap<>();
        for (Mine m : in.mines()) {
            LocalDateTime seen = in.lastSeen() == null ? null : in.lastSeen().get(m.code());
            LocalDateTime up = in.lastUpload() == null ? null : in.lastUpload().get(m.code());
            mines.put(m.code(), mine(m, in.now(), in.sensors() != null, in.events() != null,
                    sensorsByMine.getOrDefault(m.code(), List.of()), stationsByMine.getOrDefault(m.code(), List.of()),
                    up, seen, eventsByMine.getOrDefault(m.code(), List.of()),
                    suppressedByMine.getOrDefault(m.code(), List.of()),
                    in.stats(), latest, ml == null ? Map.of() : ml.bySensor(),
                    in.gasRemoved().stream().filter(r -> r.alarm().event().mine().equals(m.code())).toList()));
        }
        DbSnapshot snap = new DbSnapshot(in.db(), in.name(), in.version(), in.builtAt(), in.now(), in.realtime(), in.alarms(), in.reconcile(),
                in.statsPart(), Collections.unmodifiableMap(mines));
        return new Built(snap, ml == null ? null : ml.keys());
    }

    /** 每个测点每种报警类型最新的一条（只看矿上报的：判进行中、遮曲线都按矿上的；平台判的另外并进计数，见 DbCollector.derivedEvents） */
    private static Map<String, Map<String, AlarmEvent>> latest(List<AlarmEvent> events) {
        Map<String, Map<String, AlarmEvent>> latest = new HashMap<>();
        if (events != null)
            for (AlarmEvent e : events)
                if (e.fromMine()) latest.computeIfAbsent(e.sensor(), k -> new HashMap<>())
                        .merge(e.type(), e, (a, b) -> b.start().isAfter(a.start()) ? b : a);
        return latest;
    }

    /** 矿上报的、此刻在进行中的（采集器给平台判定用，3.9d）。events 里平台判的不看。 */
    MineLive mineLive(List<Sensor> sensors, List<AlarmEvent> events, LocalDateTime now, Set<String> prevLive,
            Map<String, LocalDateTime> normalSince, Set<String> confirmed) {
        return mineLive(sensors, latest(events), now, prevLive, normalSince, confirmed);
    }

    private MineLive mineLive(List<Sensor> sensors, Map<String, Map<String, AlarmEvent>> latest, LocalDateTime now, Set<String> prevLive,
            Map<String, LocalDateTime> normalSince, Set<String> confirmed) {
        Map<String, LiveAlarm> by = new HashMap<>();
        Set<String> keys = new HashSet<>();
        for (Sensor s : sensors) {
            Map<String, AlarmEvent> bt = latest.get(s.code());
            LiveAlarm a = liveOf(s, bt, now, prevLive, normalSince == null ? null : normalSince.get(s.code()), confirmed);
            if (a == null) continue;
            by.put(s.code(), a);
            keys.add(a.event().key());
            for (String t : a.companions()) keys.add(bt.get(t).key());
        }
        return new MineLive(by, keys);
    }

    /**
     * 给平台判定（实时、统计、停机补算）看的矿上报警（3.9d）：没结束、又不在 liveKeys 里（不算进行中）、开始 ORPHAN_GRACE 以上的老记录
     * 当它在开始那一刻就结束了——不再当"矿上正报着"挡住平台判定，也不拿它来"对上"平台判的（原来没结束的一律当正报着：12-12 查三个库，
     * 今年没结束的孤儿超限 / 断电 / 馈电异常约 60 个测点、断线约 25 个测点，平台在这些测点上永远判不出）。
     * 没结束的标校（007）最多算 calibrateCap（和"标校位挂超 30 分钟不再信"一样），统计判定"极值时刻在标校记录里算标校"不会被一条老孤儿永远挡住。
     */
    static List<AlarmEvent> closeOrphans(List<AlarmEvent> events, Set<String> liveKeys, LocalDateTime now, Duration calibrateCap) {
        List<AlarmEvent> out = new ArrayList<>(events.size());
        LocalDateTime old = now.minus(ORPHAN_GRACE);
        for (AlarmEvent e : events) {
            if (e.ended() || !e.fromMine()) {
                out.add(e);
            } else if (Codes.T_CALIBRATE.equals(e.type())) {
                LocalDateTime cap = e.start().plus(calibrateCap);
                out.add(cap.isBefore(now) ? e.withEnd(cap, true) : e);
            } else {
                out.add(liveKeys.contains(e.key()) || !e.start().isBefore(old) ? e : e.endedAtStart());
            }
        }
        return out;
    }

    private MineFacts mine(Mine m, LocalDateTime now, boolean rtLoaded, boolean alLoaded, List<Sensor> sensors, List<Station> stationRows,
            LocalDateTime lastUpload, LocalDateTime lastSeen, List<AlarmEvent> events, List<AlarmEvent> suppressedEvents, StatBook stats,
            Map<String, Map<String, AlarmEvent>> latest, Map<String, LiveAlarm> mineLive, List<GasRemoved> removed) {
        // 离线：库连得上（now 是最后一次实时成功时库的时钟），但 mineOfflineMinutes 内没看到这个矿有新数据。
        // 实时一次都没取到时不算离线（不知道），A5 按库的状态标"连接中断"
        boolean offline = rtLoaded && (lastSeen == null || lastSeen.isBefore(now.minusMinutes(rules.mineOfflineMinutes())));
        Map<String, Sensor> byCode = new HashMap<>();
        for (Sensor s : sensors) byCode.put(s.code(), s);

        // ---- 进行中（不管矿在不在线先算出来）：矿上报的，再并进平台判的（3.9a）；局扇/主扇同停按组独立占位 ----
        Map<String, LiveAlarm> bySensor = new LinkedHashMap<>();
        for (Sensor s : sensors) {
            LiveAlarm a = mineLive.get(s.code());
            if (a != null) bySensor.put(s.code(), a);
        }
        List<LiveAlarm> pairLive = new ArrayList<>();
        for (AlarmEvent e : events) {
            if (e.fromMine() || e.ended()) continue;
            if (e.isPairFan()) {
                pairLive.add(new LiveAlarm(e, List.of(), null, "0", "同停", false, null, null));
                continue;
            }
            LiveAlarm a = platformLive(e, byCode.get(e.sensor()), bySensor.get(e.sensor()), now);
            if (a != null) bySensor.put(e.sensor(), a);
        }
        List<LiveAlarm> live = new ArrayList<>(bySensor.values());
        live.addAll(pairLive);
        Set<String> overSensors = new HashSet<>(); // 正在超限的测点（标校刚结束时也照样算最高值；平台判的也算，第十四轮补问 P0-7）
        Set<String> breakSensors = new HashSet<>(); // 正在断线的测点（曲线遮到现在）
        for (LiveAlarm a : live) {
            if (Codes.T_OVER.equals(a.event().type())) overSensors.add(a.event().sensor());
            if (Codes.T_BREAK.equals(a.event().type()) || a.companions().contains(Codes.T_BREAK)) breakSensors.add(a.event().sensor());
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
        TrendSeries ch4Trend = trend(m.code(), SensorKind.CH4, sensors, stats, masks, events, liveOver, fill ? ch4At : null, fill, now);
        TrendSeries coTrend = trend(m.code(), SensorKind.CO, sensors, stats, masks, events, liveOver, fill ? coAt : null, fill, now);

        // ---- 快照里给的报警 ----
        List<AlarmEvent> recent = null;
        List<LiveAlarm> ongoing = null, gasBefore = null;
        if (alLoaded) {
            LocalDateTime eventsFrom = now.minusHours(p.eventHours());
            Set<String> liveKeys = new HashSet<>();
            for (LiveAlarm a : live) {
                liveKeys.add(a.event().key());
                Map<String, AlarmEvent> bt = latest.get(a.event().sensor());
                for (String t : a.companions()) liveKeys.add(bt.get(t).key()); // 伴生都是矿上报的（平台判的只当主报警）
            }
            recent = new ArrayList<>();
            // eventHours 内开始的、进行中的，加上 eventHours 内结束的（持续两天多的长报警刚恢复，也要进"最近恢复"，第十二轮 #9）
            for (AlarmEvent e : events)
                if (!e.start().isBefore(eventsFrom) || liveKeys.contains(e.key())
                        || (e.ended() && e.end() != null && !e.end().isBefore(eventsFrom))) recent.add(e);
            recent = List.copyOf(recent);
            if (rtLoaded) {
                ongoing = offline ? List.of() : List.copyOf(live);
                gasBefore = !offline ? List.of() : gasBeforeOffline(live, events, byCode, lastSeen, now);
            }
        }

        List<AlarmEvent> recentSuppressed = List.of();
        if (alLoaded && suppressedEvents != null && !suppressedEvents.isEmpty()) {
            LocalDateTime eventsFrom = now.minusHours(p.eventHours());
            List<AlarmEvent> tmp = new ArrayList<>();
            for (AlarmEvent e : suppressedEvents) {
                if (!e.start().isBefore(eventsFrom) || !e.ended()
                        || (e.end() != null && !e.end().isBefore(eventsFrom))) tmp.add(e);
            }
            recentSuppressed = List.copyOf(tmp);
        }

        return new MineFacts(m.code(), m.name(), m.fullName(), m.region(), rtLoaded, alLoaded, lastUpload, lastSeen, offline,
                sensors.size(), online, stations.size(), List.copyOf(kinds), ch4At, coAt, ch4Trend.values(), coTrend.values(), recent, ongoing, gasBefore,
                rtLoaded && alLoaded ? removed : null, List.copyOf(sensors), List.copyOf(stationRows), ch4Trend.peaks(), coTrend.peaks(),
                recentSuppressed);
    }

    /**
     * 一个测点此刻进行中的、矿上报的报警（#6、#7）：先找和实时表报警状态完全对上的那条（这种类型最新的一条、没结束），
     * 同一测点开始时间相差 SAME_INCIDENT 以内、也没结束的别的类型算同一事件；主报警有超限就用超限（报警时刻、声音只认超限），
     * 没有超限时报警档的优先，其余放伴生类型。只要报警、故障、预警三档（标校 007 不算进行中；标校期间报的超限、馈电异常等照算，用户 12-11 定：
     * 类型不一样，出了 001 就是超限，不管是不是标校操作不当引起的）。
     * <ul>
     * <li><b>甲烷 / CO 报警中途断线照挂</b>（3.9b，第十四轮 #11）：测点断线 / 故障时，上一份快照里还在进行中的井下甲烷 / CO 报警档那条不掉
     *     （不受 10 分钟限制），断线 / 故障做伴生；重启后第一份快照不知道上一份，按"断线前 GAS_BREAK_FALLBACK 以内开始的"认。别的类型照旧</li>
     * <li><b>读数正常</b>（3.9c，第十四轮 #14）：超限 / 断电（模拟量）读数回到报警值以下满 15 分钟，记下从几点起（页面加注）；
     *     同一事件的类型都能按读数说清（超限、断电、断线、基站断电、基站不通、超量程）、读数正常满 24 小时的，不再算进行中</li>
     * <li><b>报警状态没跟上</b>（3.10e）：平台先判出、已经对上这条、实时值还超着的，矿上没结束就算进行中</li>
     * </ul>
     */
    private LiveAlarm liveOf(Sensor s, Map<String, AlarmEvent> byType, LocalDateTime now, Set<String> prevLive, LocalDateTime normalSince,
            Set<String> confirmed) {
        if (byType == null) return null;
        boolean broken = broken(s);
        AlarmEvent w = s.warn() != null && counts(s.warn()) ? byType.get(s.warn()) : null;
        // 实时表的报警状态没跟上，但平台按实时值看着这条还没完的，也算对上
        AlarmEvent sure = byType.values().stream().filter(e -> !e.ended() && confirmed.contains(e.key())).findFirst().orElse(null);
        AlarmEvent hit = w != null && !w.ended() ? w : sure;
        List<AlarmEvent> group = new ArrayList<>();
        if (hit != null) {
            group.add(hit);
            for (AlarmEvent o : byType.values())
                if (o != hit && !o.ended() && counts(o.type())
                        && Duration.between(o.start(), hit.start()).abs().compareTo(SAME_INCIDENT) <= 0) group.add(o);
        }
        if (sure != null && !group.contains(sure)) group.add(sure);
        if (broken) {
            LocalDateTime breakStart = hit != null && FAULT_TYPES.contains(hit.type()) ? hit.start() : now;
            for (AlarmEvent o : byType.values()) {
                if (o.ended() || o.gas() == null || o.level() != Level.ALARM || group.contains(o)) continue;
                boolean before = prevLive != null ? prevLive.contains(o.key()) : !o.start().isBefore(breakStart.minus(GAS_BREAK_FALLBACK));
                if (before) group.add(o);
            }
        }
        if (group.isEmpty()) return null;
        AlarmEvent main = group.stream().filter(e -> Codes.T_OVER.equals(e.type())).findFirst()
                .orElseGet(() -> hit != null && hit.level() == Level.ALARM ? hit
                        : group.stream().filter(e -> e.level() == Level.ALARM).findFirst().orElse(group.get(0)));
        List<String> comp = group.stream().filter(e -> e != main).map(AlarmEvent::type).sorted().toList();
        boolean lost = !online(s, now) || comp.stream().anyMatch(FAULT_TYPES::contains) || broken;

        // 读数正常从几点起（采集器按状态位、读数记的，见 readingNormal；实时表报警状态卡在断线上不算数——第十四轮 ④ 说的"WARN_STATUS 卡死"）
        LocalDateTime recovered = null;
        if (normalSince != null) {
            LocalDateTime since = normalSince;
            for (AlarmEvent e : group) if (e.start().isAfter(since)) since = e.start();
            Duration d = Duration.between(since, now);
            boolean byValue = SensorTypes.analog(s.type()) && hasLimit(s);
            if (d.compareTo(RECOVERED_EXIT) >= 0 && group.stream().allMatch(e -> recoverable(e, byValue))) return null;
            if (d.compareTo(RECOVERED_NOTE) >= 0 && !lost && byValue && main.level() == Level.ALARM && RECOVER_ALARM.contains(main.type()))
                recovered = since;
        }
        String from = main.mergedFrom() != null ? main.mergedFrom()
                : group.stream().map(AlarmEvent::mergedFrom).filter(Objects::nonNull).findFirst().orElse(null);
        return new LiveAlarm(main, comp, s.value(), s.other(), switchText(s), lost, recovered, from);
    }

    /** 读数正常满 24 小时能退出的类型：超限、断电要能按读数说清（模拟量、有报警值）；断线、基站断电、基站不通、超量程看状态位就行 */
    private static boolean recoverable(AlarmEvent e, boolean byValue) {
        return RECOVER_FAULT.contains(e.type()) || (byValue && RECOVER_ALARM.contains(e.type()));
    }

    /** 测点此刻断线 / 故障：状态位分站故障、不巡检、暂停、传感器故障，或实时表报着断线、基站断电、基站不通 */
    static boolean broken(Sensor s) {
        return (s.status() & Codes.ST_NOT_REAL) != 0 || (s.warn() != null && FAULT_TYPES.contains(s.warn()));
    }

    /** 有报警值能比（上限 &gt; 0，或启用了下限的几类） */
    private boolean hasLimit(Sensor s) {
        return RealtimeDetector.positive(s.alarmMax()) || RealtimeDetector.lowEnabled(rules, s);
    }

    /**
     * 读数正常（3.9c，采集器每轮实时拿它记"读数正常从几点起"）：近 onlineWindowMinutes 有新读数，状态位没有超限、断电、标校、故障类；
     * 模拟量有报警值的还要没到报警值（上限 ≥、下限 ≤ 算到了）。开关量、没设报警值的模拟量只看状态位（只用来让卡住的断线等故障退出；
     * 超限、断电的加注和退出另外要求有报警值）。不看实时表的报警状态（矿上的报警卡住时它也卡着，第十四轮 ④ 只看读数和状态位）。
     */
    boolean readingNormal(Sensor s, LocalDateTime now) {
        if (s.valueTime() == null || s.valueTime().isBefore(now.minusMinutes(rules.onlineWindowMinutes()))) return false;
        if ((s.status() & (Codes.ST_OVER | Codes.ST_CUTOFF | Codes.ST_CALIBRATE | Codes.ST_NOT_REAL)) != 0) return false;
        if (!SensorTypes.analog(s.type())) return true;
        Double v = s.value();
        if (v == null) return false;
        if (RealtimeDetector.positive(s.alarmMax()) && v >= s.alarmMax()) return false;
        return !(RealtimeDetector.lowEnabled(rules, s) && v <= s.alarmMin());
    }

    /**
     * 平台判的、没结束的一条（3.9a）。同一测点矿上正报着报警档的：只出矿上那条（平台这条马上会"对上"）；矿上只报着断线 / 故障 / 预警的，
     * 或只报着馈电异常、平台是读数超限判的（用户 12-12 定）：合成一条，平台这条为主、矿上的做伴生。测点断线 / 故障时读数不可信（平台判的甲烷 / CO 断线照挂，峰值是断线前的）。
     */
    private LiveAlarm platformLive(AlarmEvent e, Sensor s, LiveAlarm mine, LocalDateTime now) {
        List<String> comp = List.of();
        if (mine != null) {
            boolean byValue = e.alarmValue() != null; // 读数超限判的带着报警值，只靠状态位判的没有
            if (mine.event().standsFor(byValue) || (byValue && mine.companions().contains(Codes.T_CUTOFF))) return null; // 馈电异常为主、断电伴生的也算矿上报着
            List<String> c = new ArrayList<>(mine.companions());
            c.add(mine.event().type());
            comp = c.stream().distinct().sorted().toList();
        }
        boolean lost = s == null || broken(s) || !online(s, now) || comp.stream().anyMatch(FAULT_TYPES::contains); // 读数太久没更新的也不可信
        return new LiveAlarm(e, comp, s == null ? null : s.value(), s == null ? null : s.other(), s == null ? null : switchText(s), lost, null, null);
    }

    /**
     * 矿离线时：离线前最后看到的、还没恢复的井下甲烷 / CO 报警（第十一轮 #10）。矿上报的照进行中算出来的；平台判的离线时已经按"矿离线"
     * 收了尾（MINE_OFFLINE），离线前没恢复的照样给（3.9a，第十四轮 ④：离线前气体报警照旧进 gasBeforeOffline）——只要这次离线收的
     * （结束时刻不早于最后看到这个矿 30 分钟以前）。
     */
    private List<LiveAlarm> gasBeforeOffline(List<LiveAlarm> live, List<AlarmEvent> events, Map<String, Sensor> byCode, LocalDateTime lastSeen,
            LocalDateTime now) {
        List<LiveAlarm> out = new ArrayList<>();
        for (LiveAlarm a : live) if (a.event().gas() != null && a.event().level() == Level.ALARM) out.add(a);
        if (lastSeen != null)
            for (AlarmEvent e : events) {
                if (e.fromMine() || !e.ended() || !"MINE_OFFLINE".equals(e.closeReason()) || e.gas() == null || e.level() != Level.ALARM) continue;
                if (e.end() == null || e.end().isBefore(lastSeen.minusMinutes(30))) continue;
                // 同测点矿上也报着：顶得了的只给矿上那条；只报着馈电异常的换成平台这条（馈电异常做伴生）
                LiveAlarm same = out.stream().filter(a -> a.event().sensor().equals(e.sensor())).findFirst().orElse(null);
                LiveAlarm a = platformLive(e, byCode.get(e.sensor()), same, now);
                if (a == null) continue;
                out.remove(same);
                out.add(a);
            }
        out.sort(Comparator.comparing((LiveAlarm a) -> a.event().start()).reversed().thenComparing(a -> a.event().key()));
        return List.copyOf(out);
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
     * 或者标校刚结束不到 CALIBRATE_TAIL（读数可能还没回落）。实时表报警状态是 007 不单独算（会卡住）。
     * 此刻正在超限的一律不算标校（用户 12-11 定：标校时出了超限也是超限报警；最高值跟着算，不然全屏在报、"最高"里却没有它）。
     */
    static boolean calibrating(Sensor s, Map<String, AlarmEvent> byType, boolean overNow, LocalDateTime now) {
        if (overNow) return false;
        if ((s.status() & Codes.ST_CALIBRATE) != 0) return true;
        AlarmEvent c = byType == null ? null : byType.get(Codes.T_CALIBRATE);
        if (c == null) return false;
        if (!c.ended()) return !c.start().isBefore(now.minus(CALIBRATE_OPEN_MAX));
        return !c.until(now).isBefore(now.minus(CALIBRATE_TAIL));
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
            boolean cal = Codes.T_CALIBRATE.equals(e.type());
            if (!cal && !Codes.T_BREAK.equals(e.type())) continue;
            LocalDateTime from = cal ? e.start().minus(CALIBRATE_HEAD) : e.start();
            LocalDateTime to;
            if (e.ended()) {
                to = (e.end() == null ? e.start() : e.end()).plus(cal ? CALIBRATE_TAIL : Duration.ZERO);
            } else {
                boolean newest = latest.get(e.sensor()).get(e.type()) == e;
                Sensor s = byCode.get(e.sensor());
                boolean going = newest && (cal
                        ? (s != null && (s.status() & Codes.ST_CALIBRATE) != 0) || !e.start().isBefore(now.minus(CALIBRATE_OPEN_MAX))
                        : breakSensors.contains(e.sensor()) || (s != null && (s.status() & Codes.ST_SENSOR_FAULT) != 0));
                to = going ? now : e.start().plus(cal ? ORPHAN_CALIBRATE : ORPHAN_BREAK);
            }
            if (to.isBefore(trendFrom)) continue;
            out.computeIfAbsent(e.sensor(), k -> new ArrayList<>()).add(new Span(from, to));
        }
        return out;
    }

    private record TrendSeries(List<Double> values, List<MineFacts.TrendPeak> peaks) {}

    /**
     * 每小时最高值及其来源测点：这个矿这类气体各测点的 5 分钟最大值，去掉和遮挡时段重叠的段。当前小时（最后一个点）矿在线时再并进
     * 此刻最高值和当前小时里这类气体超限的峰值（#18：刚过整点几分钟还没有统计）。统计没补齐时整条是空的（不是 0）。
     */
    private TrendSeries trend(String mine, SensorKind kind, List<Sensor> sensors, StatBook stats, Map<String, List<Span>> masks,
            List<AlarmEvent> events, Set<String> liveOver, GasAt nowAt, boolean fill, LocalDateTime now) {
        int n = p.trendHours();
        Double[] out = new Double[n];
        MineFacts.TrendPeak[] peaks = new MineFacts.TrendPeak[n];
        if (stats == null || !stats.loaded()) {
            return new TrendSeries(Collections.unmodifiableList(Arrays.asList(out)),
                    Collections.unmodifiableList(Arrays.asList(peaks)));
        }
        LocalDateTime hourStart = now.truncatedTo(ChronoUnit.HOURS);
        LocalDateTime first = hourStart.minusHours(n - 1);
        for (Sensor s : sensors) {
            if (rules.envGas(mine, s.type(), s.address()) != kind) continue;
            List<Span> mask = masks.getOrDefault(s.code(), List.of());
            for (StatBook.Slot slot : stats.slots(s.code(), first, now.plusMinutes(5))) {
                if (masked(slot, mask)) continue;
                int i = (int) ChronoUnit.HOURS.between(first, slot.start().truncatedTo(ChronoUnit.HOURS));
                if (i < 0 || i >= n) continue;
                if (out[i] == null || slot.max() > out[i]) {
                    out[i] = slot.max();
                    peaks[i] = new MineFacts.TrendPeak(slot.max(), s.code(), s.address(), DbTime.fmt(slot.start()));
                }
            }
        }
        if (fill) {
            Double v = out[n - 1];
            MineFacts.TrendPeak pk = peaks[n - 1];
            if (nowAt != null && (v == null || nowAt.value() > v)) {
                v = nowAt.value();
                if (nowAt.sensor() != null) {
                    pk = new MineFacts.TrendPeak(nowAt.value(), nowAt.sensor(), nowAt.address(), DbTime.fmt(now));
                }
            }
            for (AlarmEvent e : events) {
                if (e.gas() != kind || !Codes.T_OVER.equals(e.type()) || e.maxValue() == null) continue;
                // 没结束的只认确实正在超限的（和实时表对上的那条）：12-11 0 点连真库看到 5 月、9 月没结束的孤儿超限
                // （标校通气触发的，峰值 500）被当成"到现在还在超"，当前小时一下变成 500
                if (!e.ended() && !liveOver.contains(e.key())) continue;
                if (!e.overlaps(hourStart, now.plusSeconds(1), now)) continue;
                // 和标校、断线遮挡时段重叠的不算：统计那几段已经遮掉了，峰值不能从这里加回来
                if (overlapsMask(e, masks.getOrDefault(e.sensor(), List.of()), now)) continue;
                if (v == null || e.maxValue() > v) {
                    v = e.maxValue();
                    pk = new MineFacts.TrendPeak(e.maxValue(), e.sensor(), e.address(), DbTime.fmt(e.start()));
                }
            }
            out[n - 1] = v;
            peaks[n - 1] = pk;
        }
        return new TrendSeries(Collections.unmodifiableList(Arrays.asList(out)),
                Collections.unmodifiableList(Arrays.asList(peaks)));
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
