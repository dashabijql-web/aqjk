package com.xkjt.aqjk.screen;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 一个库的采集器（A3）。三个库各一个，都跑在 A2 给这个库的采集线程上（同一时刻每库最多一条采集 SQL），
 * 所以下面的状态不加锁；对外只发不可变的 {@link DbSnapshot}。
 *
 * <ul>
 * <li>实时一轮（每 10 秒）：库的时钟、各矿最后上传、实时表、报警增量（UPDATETIME ≥ 上次的库时钟 − 30 分钟，按 ID 合并），同一个只读事务；
 *     报警增量单独限时、单独出错（第十一轮 #1）</li>
 * <li>报警全量（启动、每 30 分钟对账、增量起点落后 2 小时以上时）：近 35 天开始的 + 所有没结束的，整个换掉</li>
 * <li>5 分钟统计（每 5 分钟）：启动时一小时一段补齐 24 小时（失败了下次从断点接着补），之后每次回看 60 分钟</li>
 * </ul>
 * 哪一步出错只记那一类数据的错，别的照常；快照里保留上一次成功的数，数据时刻停在最后一次实时成功时库的时钟
 * （第十一轮 #21：库连不上不改写成"矿离线"，A5 按各类"最后成功时间"标滞后、中断）。
 */
final class DbCollector {

    private static final Logger log = LoggerFactory.getLogger(DbCollector.class);
    private static final Duration FULL_RETRY = Duration.ofMinutes(1);
    /** 增量起点落后这么多（库断了很久才连上）就不再增量、改做一次全量 */
    private static final Duration INCREMENT_MAX_GAP = Duration.ofHours(2);
    /** 状态位历史在内存里留多久（实时判定看标校位挂了多久、统计回看 60 分钟，第十四轮第 7 题定 90 分钟） */
    static final Duration STATUS_KEEP = Duration.ofMinutes(90);
    /** 矿的时钟和库差这么多就记一条日志（每矿最多一小时一条） */
    private static final Duration SKEW_WARN = Duration.ofMinutes(2);

    private final String db;
    private final String name;
    private final List<Mine> mines;
    private final Source src;
    private final SensorRules rules;
    private final CollectProperties p;
    private final SnapshotBuilder builder;
    private final Clock clock;
    private final Consumer<DbSnapshot> publish;
    /** 补统计时下一段放到哪跑（正式是这个库的采集线程，排在已经约好的实时一轮后面；测试里当场跑） */
    private final Executor next;

    // ---- 下面只在采集线程上读写 ----
    private final AlarmBook alarms = new AlarmBook();
    private final StatBook stats = new StatBook();
    private final StatusHistory statuses = new StatusHistory();
    /** 实时值判报警（没开是 null）、判出来的写本机库（null = 只在内存里） */
    private final RealtimeDetector detector;
    private final StatDetector statDetector;
    private final DetectProperties detectProps;
    private final DerivedAlarmStore store;
    /** 重启后本机库里没结束的已经接回来了 */
    private boolean restored;
    /** 本机库里近 eventHours 的平台判出的（启动、每次对账载入；内存里判定器手上的更新，并的时候以内存为准） */
    private final Map<String, Derived> recentDerived = new HashMap<>();
    /** 内存里看不出标校起点、查日表查到的：测点 → 起点（标校位掉了就扔掉） */
    private final Map<String, LocalDateTime> calSince = new HashMap<>();
    /** 日表也查不出标校起点（或查错了）的：测点 → 到这一刻前不再查（不然这种测点每 10 秒查一次日表；标校位掉了就扔掉） */
    private final Map<String, Instant> calMiss = new HashMap<>();
    /** 查不出标校起点后隔多久再查 */
    static final Duration CAL_MISS_RETRY = Duration.ofMinutes(5);
    private List<Sensor> sensors;
    private Map<String, LocalDateTime> lastUpload;
    /** 最后一次实时成功时库的时钟（快照的数据时刻）；库连不上时停在这里 */
    private LocalDateTime dataNow;
    /** 库的时钟比本机快多少（最近一次实时成功时量的）；估"库那边现在几点"用 */
    private Duration dbOffset;
    /** 每个矿：上次看到的最后上传、测点最新时间，和按库时钟最后一次看到它们往前走的时刻（#14：不拿矿的时钟和"现在"比） */
    private final Map<String, LocalDateTime> prevUpload = new HashMap<>(), prevValue = new HashMap<>(), lastSeen = new HashMap<>();
    private final Map<String, Instant> skewLogged = new HashMap<>();
    private Instant lastFullTry = Instant.EPOCH;
    private LocalDateTime alarmSince;
    private Part pReal = Part.NEVER, pAlarm = Part.NEVER, pReconcile = Part.NEVER, pStats = Part.NEVER;
    /** 补统计：下一段从哪开始（null = 没在补）；一直补到"现在 + 5 分钟" */
    private LocalDateTime backfillAt;
    private boolean backfillRunning;
    private long version;

    DbCollector(String db, String name, List<Mine> mines, Source src, SensorRules rules, CollectProperties p, Clock clock,
            Executor next, Consumer<DbSnapshot> publish) {
        this(db, name, mines, src, rules, p, null, null, clock, next, publish);
    }

    /**
     * @param detect 平台自己判报警的设置；null 或没开就不判
     * @param store  判出来的写本机库；null 时只在内存里判（测试用）
     */
    DbCollector(String db, String name, List<Mine> mines, Source src, SensorRules rules, CollectProperties p, DetectProperties detect,
            DerivedAlarmStore store, Clock clock, Executor next, Consumer<DbSnapshot> publish) {
        this.detector = detect != null && detect.enabled() ? new RealtimeDetector(db, rules, detect) : null;
        this.statDetector = detector == null ? null : new StatDetector(db, rules, detect);
        this.detectProps = detect;
        this.store = store;
        this.db = db;
        this.name = name;
        this.mines = List.copyOf(mines);
        this.src = src;
        this.rules = rules;
        this.p = p;
        this.builder = new SnapshotBuilder(rules, p);
        this.clock = clock;
        this.next = next;
        this.publish = publish;
    }

    /** 实时值判报警（没开是 null；测试、连真库测试看内存里判出了什么）。 */
    RealtimeDetector detector() {
        return detector;
    }

    /** 各测点近 90 分钟的状态位（实时判定、统计判定用；只在采集线程上用）。 */
    StatusHistory statuses() {
        return statuses;
    }

    /** 还没采到任何东西时的快照（各类都是"没载入"）。 */
    DbSnapshot empty() {
        return build();
    }

    // ================= 实时一轮 =================

    void realtimeCycle() {
        // 全量还没载入成功过，或者库断了很久、增量起点落后太多（#1：范围太大不再增量）：做一次全量。
        // 最多每分钟试一次（整表扫，库有毛病时别每 10 秒扫一遍）；还没轮到时这一轮只取实时、不取增量
        boolean canFull = Duration.between(lastFullTry, clock.instant()).compareTo(FULL_RETRY) >= 0;
        if (!alarms.loaded() && canFull) loadAlarms("首次");
        else if (incrementTooOld() && canFull) loadAlarms("增量落后");
        Instant t = clock.instant();
        boolean wantAlarms = alarms.loaded() && !incrementTooOld();
        long t0 = System.nanoTime();
        try {
            Source.Realtime r = src.realtime(wantAlarms ? alarmSince : null);
            if (log.isDebugEnabled())
                log.debug("{} 实时一轮：测点 {}，报警增量 {} 行，{} 毫秒", name, r.sensors().size(),
                        r.alarmChanges() == null ? "-" : r.alarmChanges().size(), (System.nanoTime() - t0) / 1_000_000);
            dataNow = r.now();
            dbOffset = Duration.between(localNow(), r.now());
            sensors = r.sensors();
            statuses.observe(r.sensors());
            statuses.prune(r.now().minus(STATUS_KEEP));
            lastUpload = r.lastUpload();
            track(r.now(), r.lastUpload(), r.sensors());
            pReal = pReal.ok(t);
            if (r.alarmChanges() != null) {
                alarms.merge(r.alarmChanges());
                alarms.prune(windowStart());
                alarmSince = r.now().minus(p.alarmLookback());
                pAlarm = pAlarm.ok(t);
            } else if (r.alarmError() != null) {
                pAlarm = pAlarm.fail(t, r.alarmError());
                log.warn("{} 报警增量失败（实时照常）：{}", name, r.alarmError().getMessage());
            }
            detect(r.now());
        } catch (DbException e) {
            pReal = pReal.fail(t, e);
            if (wantAlarms) pAlarm = pAlarm.fail(t, e); // 增量和实时在同一个事务里，一起没取到
            log.warn("{} 实时一轮失败：{}", name, e.getMessage());
        }
        rebuild();
    }

    // ================= 实时值判报警 =================

    /**
     * 每轮实时成功后跑一次（计划"实时值判出的报警也算"3.5）。矿上的报警还没载入过时不判（不知道矿上报没报）。
     * 出什么错都只记日志，不影响采集；没写成的下一轮接着写。
     */
    private void detect(LocalDateTime now) {
        if (detector == null || !alarms.loaded() || sensors == null) return;
        try {
            if (!restored && store != null) {
                List<Derived> back = store.loadOpen(db, rules);
                detector.restore(back);
                if (!back.isEmpty()) log.info("{} 接回本机库里没结束的平台判出报警 {} 条", name, back.size());
                loadDerived(now);
            }
            restored = true;
            Map<String, Sensor> byCode = new HashMap<>();
            for (Sensor s : sensors) byCode.put(s.code(), s);
            List<AlarmEvent> events = alarms.events(byCode::get, rules);
            List<Derived> dirty = detector.cycle(now, sensors, offlineMines(now), events, this::calibrationSince);
            calSince.keySet().removeIf(this::calibrationOff);
            calMiss.keySet().removeIf(this::calibrationOff);
            if (dirty.isEmpty()) return;
            List<Derived> fresh = dirty.stream().filter(d -> d.writtenAt == null).toList();
            if (store != null) store.save(dirty, clock.millis());
            Derived.saved(dirty, now);
            for (Derived d : fresh) log.info("{} 平台判出：{}", name, d);
        } catch (RuntimeException e) {
            log.warn("{} 实时值判报警出错（采集照常，下一轮再写）：{}", name, e.toString());
        }
    }

    /** 每次取到 5 分钟统计后跑一次统计判定（计划 3.6）；出错只记日志。 */
    private void detectStats(LocalDateTime now, List<Stat> rows) {
        if (statDetector == null || !alarms.loaded() || sensors == null) return;
        try {
            Map<String, Sensor> byCode = new HashMap<>();
            for (Sensor s : sensors) byCode.put(s.code(), s);
            List<AlarmEvent> events = alarms.events(byCode::get, rules);
            List<Derived> dirty = statDetector.cycle(now, rows, byCode, events, new StatDetector.Lookup() {
                @Override
                public List<Reading> readings(String sensor, LocalDateTime from, LocalDateTime to) {
                    return src.readings(sensor, from, to);
                }

                @Override
                public List<Derived> nearby(String sensor, LocalDateTime from, LocalDateTime to) {
                    List<Derived> out = new ArrayList<>();
                    Set<String> uids = new HashSet<>();
                    for (Derived d : detector.current())
                        if (d.sensor.equals(sensor) && d.overlaps(from, to, now) && uids.add(d.uid)) out.add(d);
                    if (store != null) for (Derived d : store.overlapping(sensor, from, to, rules)) if (uids.add(d.uid)) out.add(d);
                    return out;
                }
            });
            if (dirty.isEmpty()) return;
            List<Derived> fresh = dirty.stream().filter(d -> d.writtenAt == null && d.id == null).toList();
            if (store != null) store.save(dirty, clock.millis());
            Derived.saved(dirty, now);
            for (Derived d : fresh) log.info("{} 统计判出：{}", name, d);
        } catch (RuntimeException e) {
            log.warn("{} 统计判报警出错（采集照常）：{}", name, e.toString());
        }
    }

    /** 统计判定（测试看）。 */
    StatDetector statDetector() {
        return statDetector;
    }

    /** 离线的矿：按库的时钟 mineOfflineMinutes 内没看到它有新数据（和快照里的离线一样算） */
    private Set<String> offlineMines(LocalDateTime now) {
        Set<String> out = new HashSet<>();
        for (Mine m : mines) {
            LocalDateTime seen = lastSeen.get(m.code());
            if (seen == null || seen.isBefore(now.minusMinutes(rules.mineOfflineMinutes()))) out.add(m.code());
        }
        return out;
    }

    private boolean calibrationOff(String code) {
        Integer st = statuses.current(code);
        return st == null || (st & Codes.ST_CALIBRATE) == 0;
    }

    /**
     * 标校位从几点起一直挂着：先看内存里的状态位历史；看不出来（后端启动时它就挂着）查日表这个测点近 35 分钟，记住结果。
     * 日表也查不出来（查错了、没读数）返回 null：信这个标校位，5 分钟内不再查（12-11 Gemini 抽查提的）。
     */
    private LocalDateTime calibrationSince(Sensor s) {
        LocalDateTime since = statuses.bitSince(s.code(), Codes.ST_CALIBRATE);
        if (since != null) return since;
        LocalDateTime cached = calSince.get(s.code());
        if (cached != null) return cached;
        Instant retry = calMiss.get(s.code());
        if (retry != null && clock.instant().isBefore(retry)) return null;
        try {
            List<Reading> rd = src.readings(s.code(), s.valueTime().minus(detectProps.calibrateStuck()).minusMinutes(5), s.valueTime().plusSeconds(1));
            LocalDateTime start = null;
            for (Reading r : rd) {
                if ((r.status() & Codes.ST_CALIBRATE) == 0) start = null;
                else if (start == null) start = r.time();
            }
            if (start != null) {
                calSince.put(s.code(), start);
                calMiss.remove(s.code());
            } else calMiss.put(s.code(), clock.instant().plus(CAL_MISS_RETRY));
            return start;
        } catch (DbException e) {
            log.warn("{} 查 {} 的标校起点失败（{} 分钟后再查）：{}", name, s.code(), CAL_MISS_RETRY.toMinutes(), e.getMessage());
            calMiss.put(s.code(), clock.instant().plus(CAL_MISS_RETRY));
            return null;
        }
    }

    private boolean incrementTooOld() {
        return alarms.loaded() && alarmSince != null && alarmSince.isBefore(estimatedDbNow().minus(INCREMENT_MAX_GAP));
    }

    /**
     * 每个矿"最后一次看到它有新数据"（按库的时钟）：最后上传或测点最新时间比上一轮往前走了，就记成这一轮库的时钟（#14）。
     * 第一次看到时没得比，记成矿自己的时间（不晚于库的时钟）——矿的时钟慢时一开始可能显示落后，下一次上传就纠正过来。
     */
    private void track(LocalDateTime now, Map<String, LocalDateTime> uploads, List<Sensor> list) {
        Map<String, LocalDateTime> maxValue = new HashMap<>();
        for (Sensor s : list)
            if (s.valueTime() != null) maxValue.merge(s.mine(), s.valueTime(), (a, b) -> b.isAfter(a) ? b : a);
        for (Mine m : mines) {
            String c = m.code();
            LocalDateTime up = uploads.get(c), val = maxValue.get(c);
            LocalDateTime pu = prevUpload.get(c), pv = prevValue.get(c);
            boolean upMoved = up != null && pu != null && up.isAfter(pu);
            boolean moved = upMoved || (val != null && pv != null && val.isAfter(pv));
            if (moved) lastSeen.put(c, now);
            else if (!lastSeen.containsKey(c)) {
                LocalDateTime own = later(up, val);
                if (own != null) lastSeen.put(c, own.isAfter(now) ? now : own);
            }
            if (up != null) prevUpload.put(c, up);
            if (val != null) prevValue.put(c, val);
            logSkew(m, now, up, upMoved);
        }
    }

    /**
     * 矿的时钟比库快 2 分钟以上，或"最后上传"刚往前走过却落后 2 分钟以上：记一条（矿上时钟不准，判断离线、归天归小时都会受影响）。
     * 只看"最后上传"自己动没动：12-11 玉华"最后上传"停在 00:26、测点 00:41 整批恢复，按"矿在动"算会误报成时钟差 910 秒。
     */
    private void logSkew(Mine m, LocalDateTime now, LocalDateTime up, boolean upMoved) {
        if (up == null) return;
        Duration lag = Duration.between(up, now);
        boolean ahead = lag.isNegative() && lag.abs().compareTo(SKEW_WARN) > 0;
        boolean behind = upMoved && lag.compareTo(SKEW_WARN) > 0;
        if (!ahead && !behind) return;
        Instant t = clock.instant(), last = skewLogged.get(m.code());
        if (last != null && Duration.between(last, t).compareTo(Duration.ofHours(1)) < 0) return;
        skewLogged.put(m.code(), t);
        log.warn("{} {} 的时钟和库差 {} 秒（最后上传 {}，库 {}），请矿上校时", name, m.name(), -lag.toSeconds(), DbTime.fmt(up),
                DbTime.fmt(now));
    }

    private static LocalDateTime later(LocalDateTime a, LocalDateTime b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.isAfter(a) ? b : a;
    }

    // ================= 报警全量 =================

    /** 每 30 分钟对账：整个重新载入（补增量漏掉的、库里删掉的、旧系统把 UPDATETIME 写坏的）。 */
    void reconcile() {
        loadAlarms("对账");
        if (detector != null && restored) {
            try {
                loadDerived(estimatedDbNow());
                lateMerge(estimatedDbNow());
            } catch (RuntimeException e) {
                log.warn("{} 平台判出的报警对账出错：{}", name, e.toString());
            }
        }
        rebuild();
    }

    /** 从本机库载入近 eventHours 的平台判出的（并进计数用） */
    private void loadDerived(LocalDateTime now) {
        if (store == null) return;
        recentDerived.clear();
        for (Derived d : store.loadSince(db, now.minusHours(p.eventHours()), rules)) recentDerived.put(d.uid, d);
    }

    /**
     * 矿上后来补传了报警记录（第二天整批重传等）：本机库里"矿上没传"的（内存里判定器手上的它们自己会对），对上了改成"后来补的"。
     * 只认开始不早于平台那条 2 分钟以前的矿上记录（矿上结束后读数还超才另开的那种，不能拿之前那条来对）。
     */
    private void lateMerge(LocalDateTime now) {
        if (store == null || !alarms.loaded()) return;
        Set<String> inMemory = new HashSet<>();
        for (Derived d : detector.current()) inMemory.add(d.uid);
        for (Derived d : statDetector.recent()) inMemory.add(d.uid);
        Map<String, List<AlarmEvent>> alarmsOf = new HashMap<>();
        for (AlarmEvent e : alarms.events(code -> null, rules))
            if (e.level() == Codes.Level.ALARM) alarmsOf.computeIfAbsent(e.sensor(), k -> new ArrayList<>(2)).add(e);
        List<Derived> changed = new ArrayList<>();
        for (Derived d : recentDerived.values()) {
            if (!"UNREPORTED".equals(d.ycbj) || d.active || inMemory.contains(d.uid)) continue;
            for (AlarmEvent e : alarmsOf.getOrDefault(d.sensor, List.of())) {
                if (e.start().isBefore(d.start.minus(detectProps.matchSlack())) || e.start().isAfter(d.end.plus(detectProps.matchSlack()))) continue;
                d.ycbj = "LATE_MERGED";
                d.matchedKey = e.key();
                d.matchedAt = now;
                changed.add(d);
                break;
            }
        }
        if (changed.isEmpty()) return;
        store.save(changed, clock.millis());
        log.info("{} 矿上后来补传、对上了平台判出的 {} 条", name, changed.size());
    }

    /** 平台判出、没对上矿上报警记录的（近 eventHours 开始的和还在进行的），转成报警事件并进计数 */
    private List<AlarmEvent> derivedEvents(LocalDateTime now) {
        Map<String, Derived> all = new HashMap<>(recentDerived);
        for (Derived d : detector.current()) all.put(d.uid, d);
        for (Derived d : statDetector.recent()) all.put(d.uid, d);
        LocalDateTime from = now.minusHours(p.eventHours());
        List<AlarmEvent> out = new ArrayList<>();
        for (Derived d : all.values()) if (d.unmatched() && (d.active || !d.start.isBefore(from))) out.add(d.toEvent());
        return out;
    }

    private void loadAlarms(String why) {
        Instant t = clock.instant();
        lastFullTry = t;
        try {
            long t0 = System.nanoTime();
            Source.AlarmLoad l = src.alarmsFull(windowStart());
            alarms.replaceAll(l.rows());
            alarmSince = l.now().minus(p.alarmLookback());
            pAlarm = pAlarm.ok(t);
            pReconcile = pReconcile.ok(t);
            log.info("{} 报警全量（{}）：{} 行，{} 毫秒", name, why, l.rows().size(), (System.nanoTime() - t0) / 1_000_000);
        } catch (DbException e) {
            pAlarm = pAlarm.fail(t, e);
            pReconcile = pReconcile.fail(t, e);
            log.warn("{} 报警全量（{}）失败：{}", name, why, e.getMessage());
        }
    }

    // ================= 5 分钟统计 =================

    void statsCycle() {
        if (backfillRunning) return;
        LocalDateTime now = estimatedDbNow();
        if (!stats.loaded()) {
            // 补齐曲线要的这么多小时：从最早那个整点往前多取 10 分钟（有的矿 5 分钟段不从整点开始）；上次没补完就从断点接着补（#24）
            LocalDateTime from = now.truncatedTo(ChronoUnit.HOURS).minusHours(p.trendHours() - 1).minusMinutes(10);
            if (backfillAt == null || backfillAt.isBefore(from)) backfillAt = from;
            backfillRunning = true;
            backfill();
            return;
        }
        Instant t = clock.instant();
        try {
            List<Stat> rows = src.stats(now.minus(p.statsLookback()), now.plusMinutes(5), false);
            stats.merge(gasOnly(rows));
            stats.prune(trendStart(now).minusMinutes(10));
            pStats = pStats.ok(t);
            detectStats(now, rows);
        } catch (DbException e) {
            pStats = pStats.fail(t, e);
            log.warn("{} 5 分钟统计失败：{}", name, e.getMessage());
        }
        rebuild();
    }

    /** 补统计的一段（每段 statsChunk），段与段之间把采集线程让给实时一轮。中途出错就停在这一段，下一个 5 分钟从这里接着补。 */
    private void backfill() {
        Instant t = clock.instant();
        LocalDateTime end = estimatedDbNow().plusMinutes(5);
        LocalDateTime from = backfillAt;
        LocalDateTime to = from.plus(p.statsChunk());
        if (to.isAfter(end)) to = end;
        try {
            stats.merge(gasOnly(src.stats(from, to, true)));
        } catch (DbException e) {
            backfillRunning = false;
            pStats = pStats.fail(t, e);
            log.warn("{} 补 24 小时统计失败（{} 起，下次从这里接着补）：{}", name, DbTime.fmt(from), e.getMessage());
            rebuild();
            return;
        }
        backfillAt = to;
        if (to.isBefore(end)) {
            try {
                next.execute(() -> {
                    try {
                        backfill();
                    } catch (RuntimeException e) {
                        backfillRunning = false;
                        log.error("{} 补 24 小时统计出错", name, e);
                    }
                });
            } catch (RuntimeException e) { // 服务正在关、采集线程不收任务了：别让"正在补"一直挂着
                backfillRunning = false;
                log.warn("{} 补 24 小时统计没排上：{}", name, e.toString());
            }
            return;
        }
        stats.markLoaded();
        backfillRunning = false;
        backfillAt = null;
        pStats = pStats.ok(t);
        log.info("{} 24 小时统计已补齐：{} 段", name, stats.size());
        rebuild();
    }

    /** 统计表里只留甲烷、CO 测点（类型从测点编码取；管道的到算曲线时再按安装位置去掉）。 */
    private List<Stat> gasOnly(List<Stat> rows) {
        List<Stat> out = new ArrayList<>();
        for (Stat r : rows) if (rules.isGasType(r.mine(), Codes.typeFromCode(r.sensor()))) out.add(r);
        return out;
    }

    // ================= 快照 =================

    private void rebuild() {
        publish.accept(build());
    }

    private DbSnapshot build() {
        Instant t = clock.instant();
        LocalDateTime now = dataNow != null ? dataNow : localNow();
        Map<String, Sensor> byCode = new HashMap<>();
        if (sensors != null) for (Sensor s : sensors) byCode.put(s.code(), s);
        List<AlarmEvent> events = alarms.loaded() ? alarms.events(byCode::get, rules) : null;
        if (events != null && detector != null) {
            events = new ArrayList<>(events);
            events.addAll(derivedEvents(now));
            events.sort(java.util.Comparator.comparing(AlarmEvent::start).reversed().thenComparing(AlarmEvent::key)); // 和 AlarmBook 一样新的在前
        }
        return builder.build(new SnapshotBuilder.Input(db, name, ++version, t, now, mines, sensors, lastUpload, Map.copyOf(lastSeen),
                events, stats, pReal, pAlarm, pReconcile, pStats));
    }

    /** 估计库那边现在几点（本机时钟 + 最近一次量到的差；一次都没量到时用本机时钟）。查数用；快照的数据时刻用 dataNow。 */
    private LocalDateTime estimatedDbNow() {
        LocalDateTime local = localNow();
        return dbOffset == null ? local : local.plus(dbOffset);
    }

    private LocalDateTime localNow() {
        return LocalDateTime.now(clock.withZone(DbTime.ZONE));
    }

    private LocalDateTime windowStart() {
        return estimatedDbNow().truncatedTo(ChronoUnit.DAYS).minusDays(p.alarmWindowDays());
    }

    private LocalDateTime trendStart(LocalDateTime now) {
        return now.truncatedTo(ChronoUnit.HOURS).minusHours(p.trendHours() - 1);
    }
}
