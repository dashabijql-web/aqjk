package com.xkjt.aqjk.screen;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Comparator;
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
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.DerivedAlarmStore.Recovery;
import com.xkjt.aqjk.screen.MineFacts.GasRemoved;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;
import com.xkjt.aqjk.screen.Rows.Monitor;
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
 * <li>平台判报警（3.5～3.8）：每轮实时后判一次；"判到哪了"每 60 秒记进本机库。后端停了、库断了，判定停了 2 分钟以上的，
 *     下次能判时先按日表把那段补上（{@link MonitorBackfill}，5 分钟一段，段与段之间让实时一轮先走），再判那段的 5 分钟统计，补完接着判此刻的</li>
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
    private final FanMonitor fanMonitor;
    /** 重启后本机库里没结束的已经接回来了 */
    private boolean restored;
    /**
     * 平台判定做到了哪（库的时钟）：实时判定每轮推到那一轮的 now，停机补算每段推到段尾，每 60 秒记一次本机库。
     * null = 不用补（没有本机库；补不成放弃了），下一轮从此刻接着判
     */
    private LocalDateTime covered;
    /** 正在补的停机缺口（null = 没在补；补的时候实时判定停着，补完接着判此刻的） */
    private MonitorBackfill gap;
    /** 判定落在了哪之后（开始补时的 covered，中途出错重试不变）；null = 没落下。落下的时候回放出来的、没结束的先不上屏（第十五轮 #16） */
    private LocalDateTime gapFrom;
    /**
     * 停机那段的 5 分钟统计补到哪了（null = 没有要补的）、补到哪为止（null = 日表还没补完，先不补）。和日表分开：
     * 日表补完实时马上接着判，统计在后面一段段补；中途出错重试也从最早那里补（第十五轮 #19、#20）
     */
    private LocalDateTime gapStatsAt, gapStatsTo;
    private boolean gapStatsRunning;
    private int gapStatsFails;
    /** 矿上的报警最后一次取成功时库的时钟 */
    private LocalDateTime alarmsAt;
    /** 报警落后这么久以上时，统计先不判（矿上报没报、是不是在标校都不知道；下次回看还在）（第十五轮 #14） */
    static final Duration ALARMS_STALE = Duration.ofMinutes(2);
    /** 一轮统计判定查日表最多用这么久，没判完的下一轮接着判（别把实时一轮堵住，第十五轮 #28） */
    static final Duration STAT_LOOKUP_BUDGET = Duration.ofSeconds(6);
    /** 补算：日表下一段从哪取、开始补的本机时刻 */
    private LocalDateTime gapAt;
    private Instant gapStarted;
    /** 补算连着失败几次、到这一刻前不再试 */
    private int gapFails;
    private Instant gapRetryAt = Instant.EPOCH;
    /** 上次记"判到哪了"的本机时刻 */
    private Instant watermarkAt = Instant.EPOCH;
    /** 补算连着失败这么多次就放弃这段（实时判定不能一直停着） */
    static final int GAP_MAX_FAILS = 3;
    /** 补算出错后隔多久从断点再补 */
    static final Duration GAP_RETRY = Duration.ofMinutes(1);
    /** 回放到头时离库的"现在"还差这么多以上，就再往后补一段（最多 3 次）；差得少了交给实时 */
    static final Duration GAP_CATCH_UP = Duration.ofSeconds(30);
    /** 本机库里近 eventHours 的平台判出的（启动、每次对账载入；内存里判定器手上的更新，并的时候以内存为准） */
    private final Map<String, Derived> recentDerived = new HashMap<>();
    /** 内存里看不出标校起点、查日表查到的：测点 → 起点（标校位掉了就扔掉） */
    private final Map<String, LocalDateTime> calSince = new HashMap<>();
    /** 日表也查不出标校起点（或查错了）的：测点 → 到这一刻前不再查（不然这种测点每 10 秒查一次日表；标校位掉了就扔掉） */
    private final Map<String, Instant> calMiss = new HashMap<>();
    /** 查不出标校起点后隔多久再查 */
    static final Duration CAL_MISS_RETRY = Duration.ofMinutes(5);
    /**
     * 上一份快照里矿上报的、在进行中的报警 key（3.9b：甲烷 / CO 报着警断了线不掉；3.9d：不在这里面的老记录不当"矿上正报着"）。
     * 实时和报警都载入以后才有；null = 还没出过这样的快照（刚启动）
     */
    private Set<String> prevLive;
    /** 测点 → 读数正常从几点起（库的时钟，3.9c）；实时一轮成功就更新，断了 NORMAL_GAP 以上全部从头记（那段读数正不正常不知道，往严里） */
    private final Map<String, LocalDateTime> normalSince = new HashMap<>();
    private LocalDateTime normalAt;
    static final Duration NORMAL_GAP = Duration.ofMinutes(10);
    /** 上一份快照里平台判的、在进行中的井下甲烷 / CO 报警 key（3.10d：它们的测点没了也要给短提示） */
    private Set<String> prevPlatformGas = Set.of();
    /** 报着井下甲烷 / CO 报警、测点却从有效测点里没了的：测点 → 那条报警和几点发现的（3.10d，页面给 REMOVED_KEEP 的短提示；重启就没了） */
    private final Map<String, GasRemoved> removed = new HashMap<>();
    static final Duration REMOVED_KEEP = Duration.ofMinutes(30);
    private List<Sensor> sensors;
    private List<Rows.Station> stationRows;
    private Map<String, LocalDateTime> lastUpload;
    /** 最后一次实时成功时库的时钟（快照的数据时刻）；库连不上时停在这里 */
    private LocalDateTime dataNow;
    /** 库的时钟比本机快多少（最近一次实时成功时量的）；估"库那边现在几点"用 */
    private Duration dbOffset;
    /** 每个矿：上次看到的最后上传、测点最新时间，和按库时钟最后一次看到它们往前走的时刻（#14：不拿矿的时钟和"现在"比） */
    private final Map<String, LocalDateTime> prevUpload = new HashMap<>(), prevValue = new HashMap<>(), lastSeen = new HashMap<>();
    private final Set<Recovery> pendingRecovery = new LinkedHashSet<>(), unsavedRecovery = new LinkedHashSet<>();
    private final Set<String> observedOffline = new HashSet<>();
    private boolean recoveryLoaded, recoveryQueued;
    private MineRecovery recovering;
    private Instant recoveryQueueRetry = Instant.EPOCH;
    private final Map<Recovery, Instant> recoveryRetries = new HashMap<>();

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
        this(db, name, mines, src, rules, p, detect, store, null, clock, next, publish);
    }

    DbCollector(String db, String name, List<Mine> mines, Source src, SensorRules rules, CollectProperties p, DetectProperties detect,
            DerivedAlarmStore store, LocalDb localDb, Clock clock, Executor next, Consumer<DbSnapshot> publish) {
        this.detector = detect != null && detect.enabled() ? new RealtimeDetector(db, rules, detect) : null;
        this.statDetector = detector == null ? null : new StatDetector(db, rules, detect);
        this.detectProps = detect;
        this.store = store;
        this.fanMonitor = localDb == null || detect == null ? null : new FanMonitor(db, localDb, detect.ruleVersion());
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

    /** 给平台判定看的矿上报警（孤儿已当它在开始那一刻结束，3.9d；连真库测试看收了多少）。只在采集线程上用。 */
    List<AlarmEvent> eventsForDetectors() {
        if (!alarms.loaded() || sensors == null) return List.of();
        Map<String, Sensor> byCode = new HashMap<>();
        for (Sensor s : sensors) byCode.put(s.code(), s);
        return forDetectors(alarms.events(byCode::get, rules), dataNow);
    }

    /** 矿上报的报警（内存里全部的；连真库测试看）。 */
    List<AlarmEvent> mineEvents() {
        if (!alarms.loaded()) return List.of();
        Map<String, Sensor> byCode = new HashMap<>();
        if (sensors != null) for (Sensor s : sensors) byCode.put(s.code(), s);
        return alarms.events(byCode::get, rules);
    }

    List<FanMonitor.Group> fanGroups() {
        return fanMonitor == null ? List.of() : fanMonitor.latest();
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
            stationRows = r.stations();
            statuses.observe(r.sensors());
            statuses.prune(r.now().minus(STATUS_KEEP));
            trackNormal(r.now(), r.sensors());
            lastUpload = r.lastUpload();
            track(r.now(), r.lastUpload(), r.sensors());
            pReal = pReal.ok(t);
            if (r.alarmChanges() != null) {
                alarms.merge(r.alarmChanges());
                alarms.prune(windowStart());
                alarmSince = r.now().minus(p.alarmLookback());
                alarmsAt = r.now();
                pAlarm = pAlarm.ok(t);
            } else if (r.alarmError() != null) {
                pAlarm = pAlarm.fail(t, r.alarmError());
                log.warn("{} 报警增量失败（实时照常）：{}", name, r.alarmError().getMessage());
            }
            detect(r.now());
            scheduleRecovery();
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
                LocalDateTime mark = store.watermark(db);
                if (mark == null) {
                    mark = now.truncatedTo(ChronoUnit.DAYS);
                    log.info("{} 本机库里没记过平台判定做到了哪（第一次上线）：从今天 0 点补", name);
                }
                // 没结束的、还在等矿上记录的，和停之前刚结束的（3 分钟内又越限接着它；矿上的钟可能慢几分钟，多接回来的马上就清掉）
                List<Derived> back = store.loadOpen(db, mark.minus(detectProps.mergeGap()).minusMinutes(5), rules);
                detector.restore(back);
                if (!back.isEmpty()) log.info("{} 接回本机库里平台判出的报警 {} 条，其中没结束的 {} 条", name, back.size(),
                        back.stream().filter(d -> d.active).count());
                loadDerived(now);
                statDetector.restore(recentDerived.values(), now);
                covered = mark;
            }
            restored = true;
            if (gap != null) return; // 正在补停机那段：实时判定停着
            if (covered != null && Duration.between(covered, now).compareTo(detectProps.gapMin()) >= 0) {
                if (clock.instant().isBefore(gapRetryAt)) return; // 上次补出错了：过一会儿从断点再补（实时判定也停着，不然那段就丢了）
                startGap(now);
                // 还在补、或补出错了等着再补：这一轮不判；当场补完了（测试里）、或放弃了这段：接着判此刻的
                if (gap != null || (covered != null && Duration.between(covered, now).compareTo(detectProps.gapMin()) >= 0)) return;
            }
            Map<String, Sensor> byCode = new HashMap<>();
            for (Sensor s : sensors) byCode.put(s.code(), s);
            List<AlarmEvent> events = forDetectors(alarms.events(byCode::get, rules), now);
            // 报警增量取不到的时候实时照判（读数超着就要看得见），只是先不说"矿上没传"
            detector.alarmsAsOf(alarmsAt);
            List<Derived> dirty = detector.cycle(now, sensors, offlineMines(now), events, this::calibrationSince);
            if (fanMonitor != null) fanMonitor.cycle(now, sensors, offlineMines(now), rules);
            covered = now; // 判过了；写不写得成另说（没写成的下一轮接着写），别因为本机库写不进去就当判定停了、去补算（3.12a）
            calSince.keySet().removeIf(this::calibrationOff);
            calMiss.keySet().removeIf(this::calibrationOff);
            if (!dirty.isEmpty()) {
                List<Derived> fresh = dirty.stream().filter(d -> d.writtenAt == null).toList();
                if (store != null) store.save(dirty, clock.millis());
                Derived.saved(dirty, now);
                remember(dirty);
                for (Derived d : fresh) log.info("{} 平台判出：{}", name, d);
            }
            watermark(null, false); // 上面没写成就走不到这：记的"判到哪了"不能跑到没写成的前面
        } catch (RuntimeException e) {
            log.warn("{} 实时值判报警出错（采集照常，下一轮再写）：{}", name, e.toString());
        }
    }

    // 单矿恢复补传。和实时采集共用串行队列，每次只取一段。失败留在队列里，约一分钟后重试。
    private void scheduleRecovery() {
        if (detector == null) return;
        // 新恢复的矿立即登记。即便另一矿正在退避，重启也不能丢掉这次恢复。
        try {
            if (store != null) for (var task : unsavedRecovery) store.enqueue(db,task);
            unsavedRecovery.clear();
        } catch (RuntimeException e) {
            log.warn("{} 单矿补算登记失败，下轮重试 {}",name,e.toString());
            return;
        }
        Instant now = clock.instant();
        if (recoveryQueued || now.isBefore(recoveryQueueRetry)) return;
        try {
            if (!recoveryLoaded) {
                if (store != null) for (var task : store.pending(db))
                    if (mines.stream().anyMatch(m -> m.code().equals(task.mine()))) pendingRecovery.add(task);
                recoveryLoaded = true;
            }
            if (pendingRecovery.isEmpty() || !restored || gapFrom != null || gapStatsRunning || alarmsStale()
                    || pReal.failsInRow() > 0 || pAlarm.failsInRow() > 0) return;
            var task = recovering != null ? recovering.task : pendingRecovery.stream()
                    .filter(t -> !now.isBefore(recoveryRetries.getOrDefault(t, Instant.EPOCH)))
                    .filter(t -> !dataNow.isBefore(t.to().plus(MineRecovery.WAIT))).findFirst().orElse(null);
            if (task == null) return;
            recoveryRetries.remove(task);
            recoveryQueued = true;
            next.execute(() -> recoveryStep(task));
        } catch (RuntimeException e) {
            recoveryQueued = false;
            recoveryQueueRetry = clock.instant().plus(GAP_RETRY);
            log.warn("{} 单矿补算读取或排队失败，下轮重试 {}",name,e.toString());
        }
    }

    private void recoveryStep(Recovery task) {
        recoveryQueued = false;
        if (gapFrom != null || gapStatsRunning || alarmsStale() || pReal.failsInRow()>0 || pAlarm.failsInRow()>0) return;
        try {
            if (recovering == null) {
                if (task.from().minus(p.statsLookback()).isBefore(windowStart())) {
                    // 太久之前的任务超出矿报范围，保留本机记录供核查，不拿残缺矿报判报警。
                    log.error("{} {} 单矿补算超出矿报窗口，保留任务待核查 {} 至 {}",name,task.mine(),task.from(),task.to());
                    pendingRecovery.remove(task);
                    scheduleRecovery();
                    return;
                }
                // 补传的矿报可能早于增量起点。刷新成功前不判，也不推进补算游标。
                loadAlarms("单矿补传");
                if (pAlarm.failsInRow()>0) throw new IllegalStateException("报警全量未载入");
                var mine = mines.stream().filter(m -> m.code().equals(task.mine())).findFirst().orElseThrow();
                recovering = new MineRecovery(task,mine,sensors,rules,detectProps);
            } else if (recovering.statsFrom == null) {
                var events = eventsForDetectors().stream().filter(e -> task.mine().equals(e.mine())).toList();
                if (recovering.cursor.isBefore(recovering.replay.to)) recovering.slice(src,events);
                if (!recovering.cursor.isBefore(recovering.replay.to)) {
                    var current = new ArrayList<>(recentDerived.values());
                    current.addAll(detector.current());
                    current.addAll(statDetector.recent());
                    if (store!=null) current.addAll(store.dailyHistory(db,task.mine(),task.from(),recovering.replay.to,rules));
                    var rows = recovering.finished(current,events,dataNow);
                    if (store != null && !rows.isEmpty()) {
                        store.save(rows,clock.millis());
                        if (rows.stream().anyMatch(d -> d.id == null)) throw new IllegalStateException("补传事件未全部入库");
                    }
                    Derived.saved(rows,dataNow);
                    remember(rows);
                    recovering.statsFrom = task.from().minus(p.statsLookback());
                }
            } else {
                var from = recovering.statsFrom;
                var to = from.plus(p.statsChunk());
                if (to.isAfter(recovering.replay.to)) to = recovering.replay.to;
                var rows = src.stats(task.mine(),from,to);
                stats.merge(gasOnly(rows));
                stats.prune(trendStart(dataNow).minusMinutes(10));
                var result = detectStats(dataNow, rows, task);
                if (result == StatRun.FAILED) throw new IllegalStateException("补传统计未完成");
                if (result == StatRun.DONE) recovering.statsFrom = to;
                if (!recovering.statsFrom.isBefore(recovering.replay.to)) {
                    if (store!=null) store.complete(db,task);
                    pendingRecovery.remove(task);
                    log.info("{} {} 单矿补传回放完成 {} 至 {}，日表 {} 行",name,task.mine(),task.from(),task.to(),recovering.replay.rows);
                    recovering = null;
                    rebuild();
                }
            }
        } catch (RuntimeException e) {
            // 当前段可能已经回放过一部分，重新预热，避免沿用半段状态。已入库事件在写入前核重。
            recovering = null;
            pendingRecovery.remove(task);
            pendingRecovery.add(task);
            recoveryRetries.put(task, clock.instant().plus(GAP_RETRY));
            log.warn("{} {} 单矿补算失败，保留任务稍后重试 {}",name,task.mine(),e.toString());
        }
        scheduleRecovery();
    }

    // ================= 停机补算（3.8） =================

    /** 开始补 [covered, now)（最多往回 gapMax）：这一轮先取第一段，之后每段排到采集线程上，实时一轮先走。 */
    private void startGap(LocalDateTime now) {
        LocalDateTime from = covered;
        if (from.isBefore(now.minus(detectProps.gapMax()))) {
            log.warn("{} 平台判定从 {} 就停了，超过 {} 小时，只补最近 {} 小时", name, DbTime.fmt(from), detectProps.gapMax().toHours(),
                    detectProps.gapMax().toHours());
            from = now.minus(detectProps.gapMax());
        }
        gap = new MonitorBackfill(detector, rules, mines, sensors, from, now, detectProps.calibrateStuck().plusMinutes(5));
        if (gapFrom == null) gapFrom = from;
        // 统计从缺口前一个回看（60 分钟）开始：停机前那会儿的可能停机以后才到（郭家河晚 10～18 分钟），停得久了平时的回看够不着（3.12a）
        LocalDateTime statsFrom = from.minus(p.statsLookback());
        if (gapStatsAt == null || statsFrom.isBefore(gapStatsAt)) gapStatsAt = statsFrom;
        gapStatsTo = null;
        gapAt = gap.warmFrom;
        gapStarted = clock.instant();
        log.info("{} 平台判定从 {} 停到 {}（{} 分钟），按日表补算（{} 分钟一段，补的时候实时判定先停着）", name, DbTime.fmt(from), DbTime.fmt(now),
                Duration.between(from, now).toMinutes(), detectProps.gapSlice().toMinutes());
        gapSlice();
    }

    /** 补一段日表并回放。出错停在这一段，过 1 分钟从断点再补；连着 3 次不成就放弃这段。 */
    private void gapSlice() {
        MonitorBackfill g = gap;
        LocalDateTime a = gapAt, b = a.plus(detectProps.gapSlice());
        if (b.isAfter(g.to)) b = g.to;
        try {
            List<Monitor> rows = src.monitor(a, b);
            Map<String, Sensor> byCode = new HashMap<>();
            for (Sensor s : sensors) byCode.put(s.code(), s);
            List<Derived> dirty = g.feed(rows, b, forDetectors(alarms.events(byCode::get, rules), dataNow));
            if (!dirty.isEmpty()) {
                if (store != null) store.save(dirty, clock.millis());
                Derived.saved(dirty, b);
                remember(dirty);
            }
        } catch (RuntimeException e) { // 取日表出错（DbException）、写本机库出错
            gapFailed(e);
            return;
        }
        gapAt = b;
        if (b.isAfter(g.from)) {
            covered = b;
            watermark(null, false);
        }
        if (b.isBefore(g.to)) {
            gapNext(this::gapSlice);
            return;
        }
        // 回放到头：补的这会儿库那边又过去了一阵，差得多就再往后补（最多 3 次），差得少了交给实时
        LocalDateTime nowDb = estimatedDbNow();
        if (Duration.between(g.to, nowDb).compareTo(GAP_CATCH_UP) > 0 && g.extended < 3) {
            g.to = nowDb;
            g.extended++;
            gapNext(this::gapSlice);
            return;
        }
        gapDone();
    }

    /** 日表补完：实时接着判此刻的；再把这段的 5 分钟统计判一遍（两次读数之间的尖峰；统计判定自己按极值时刻去重，本机库里有了的不另算）。 */
    private void gapDone() {
        MonitorBackfill g = gap;
        gap = null;
        gapFrom = null;
        gapFails = 0;
        covered = g.to;
        watermark(g.to, true);
        log.info("{} 停机补算完：{}～{}，读数 {} 条、回放 {} 步、补判出 {} 条（含后来对上矿上记录的），用时 {} 秒；那段的 5 分钟统计接着补", name, DbTime.fmt(g.from),
                DbTime.fmt(g.to), g.rows, g.steps, g.found.size(), Duration.between(gapStarted, clock.instant()).toSeconds());
        rebuild();
        gapStatsTo = g.to;
        startGapStats();
    }

    private void startGapStats() {
        if (gapStatsRunning || gap != null || gapStatsAt == null || gapStatsTo == null) return;
        gapStatsRunning = true;
        gapStatsNext();
    }

    private void gapStatsNext() {
        try {
            next.execute(() -> {
                try {
                    gapStats();
                } catch (RuntimeException e) {
                    gapStatsRunning = false;
                    log.error("{} 补判停机那段的 5 分钟统计出错", name, e);
                }
            });
        } catch (RuntimeException e) { // 服务正在关、采集线程不收任务了
            gapStatsRunning = false;
            log.warn("{} 补判停机那段的 5 分钟统计没排上：{}", name, e.toString());
        }
    }

    /** 补判停机那段的 5 分钟统计，一小时一段，段与段之间实时一轮先走。出错、报警没取到就停下，下一次取统计（5 分钟）从这里接着补；连着 3 次出错不补了。 */
    private void gapStats() {
        if (gap != null || gapStatsAt == null || gapStatsTo == null || statDetector == null || alarmsStale()) { // 又开始补日表了：补完再接着
            gapStatsRunning = false;
            return;
        }
        if (!gapStatsAt.isBefore(gapStatsTo)) {
            log.info("{} 停机那段的 5 分钟统计补判完（到 {}）", name, DbTime.fmt(gapStatsTo));
            gapStatsAt = gapStatsTo = null;
            gapStatsRunning = false;
            gapStatsFails = 0;
            rebuild();
            return;
        }
        LocalDateTime a = gapStatsAt, b = a.plus(p.statsChunk());
        if (b.isAfter(gapStatsTo)) b = gapStatsTo;
        StatRun r;
        try {
            r = detectStats(estimatedDbNow(), src.stats(a, b, false), null);
        } catch (DbException e) {
            log.warn("{} 取停机那段的 5 分钟统计出错（{} 起）：{}", name, DbTime.fmt(a), e.getMessage());
            r = StatRun.FAILED;
        }
        if (r == StatRun.FAILED) {
            gapStatsRunning = false;
            if (++gapStatsFails >= GAP_MAX_FAILS) {
                log.error("{} 停机那段的 5 分钟统计连着 {} 次出错，{} 起的不补了（实时那段已补完）", name, gapStatsFails, DbTime.fmt(a));
                gapStatsAt = gapStatsTo = null;
                gapStatsFails = 0;
            }
            return;
        }
        gapStatsFails = 0;
        if (r == StatRun.DONE) gapStatsAt = b; // 没判完（查日表超时限）的这一段再来一遍，判过的不重判
        gapStatsNext();
    }

    private void gapFailed(Exception e) {
        MonitorBackfill g = gap;
        gap = null;
        if (++gapFails >= GAP_MAX_FAILS) {
            log.error("{} 停机补算连着 {} 次出错，放弃 {}～{} 这段（实时判定接着判此刻的，那段的 5 分钟统计照补）：{}", name, gapFails, DbTime.fmt(covered),
                    DbTime.fmt(g.to), e.toString());
            gapFails = 0;
            covered = null;
            gapFrom = null;
            gapStatsTo = g.to;
            startGapStats();
        } else {
            gapRetryAt = clock.instant().plus(GAP_RETRY);
            log.warn("{} 停机补算出错（{} 分钟后从 {} 接着补）：{}", name, GAP_RETRY.toMinutes(), DbTime.fmt(covered), e.toString());
        }
    }

    /** 补算的下一段排到采集线程上（排在已经约好的实时一轮后面） */
    private void gapNext(Runnable step) {
        try {
            next.execute(() -> {
                if (gap == null) return;
                try {
                    step.run();
                } catch (RuntimeException e) {
                    gapFailed(e);
                }
            });
        } catch (RuntimeException e) { // 服务正在关、采集线程不收任务了
            gap = null;
            log.warn("{} 停机补算没排上：{}", name, e.toString());
        }
    }

    /** 记下"判到哪了"（本机库；不强制时隔 watermarkEvery 记一次）。出错只记日志。 */
    private void watermark(LocalDateTime backfillTo, boolean force) {
        if (store == null || covered == null) return;
        Instant t = clock.instant();
        if (!force && Duration.between(watermarkAt, t).compareTo(detectProps.watermarkEvery()) < 0) return;
        try {
            store.saveWatermark(db, covered, t.toEpochMilli(), backfillTo, t.toEpochMilli());
            watermarkAt = t;
        } catch (RuntimeException e) {
            log.warn("{} 记平台判定做到哪了失败（下次再记）：{}", name, e.toString());
        }
    }

    /** 正在补停机那段（测试看）。 */
    boolean gapRunning() {
        return gap != null;
    }

    /** 一次统计判定怎么样：判完了 / 查日表超了时限、剩下的下一轮再判 / 查不了、写不成 */
    private enum StatRun { DONE, PARTLY, FAILED }

    /** 报警好一阵没取成功了（增量连着出错、实时停着）：矿上报没报、是不是在标校都不知道 */
    private boolean alarmsStale() {
        return alarmsAt == null || alarmsAt.isBefore(estimatedDbNow().minus(ALARMS_STALE));
    }

    /** 每次取到 5 分钟统计后跑一次统计判定（计划 3.6）；出错只记日志。本机库里的还没接回来、报警没取到的时候不判（下次回看还在）。 */
    private StatRun detectStats(LocalDateTime now, List<Stat> rows, Recovery replayed) {
        if (statDetector == null || !restored || !alarms.loaded() || sensors == null || alarmsStale()) return StatRun.FAILED;
        Instant deadline = clock.instant().plus(STAT_LOOKUP_BUDGET);
        StatRun[] run = { StatRun.DONE };
        try {
            Map<String, Sensor> byCode = new HashMap<>();
            for (Sensor s : sensors) byCode.put(s.code(), s);
            List<AlarmEvent> events = forDetectors(alarms.events(byCode::get, rules), dataNow != null ? dataNow : now);
            if (!pendingRecovery.isEmpty() || !observedOffline.isEmpty())
                rows = rows.stream().filter(r -> !waitingForReplay(r, replayed)).toList();
            List<Derived> dirty = statDetector.cycle(now, rows, byCode, events, new StatDetector.Lookup() {
                @Override
                public List<Reading> readings(String sensor, LocalDateTime from, LocalDateTime to) {
                    if (clock.instant().isAfter(deadline)) {
                        if (run[0] == StatRun.DONE) run[0] = StatRun.PARTLY;
                        throw new DbException(db, DbException.Kind.TIMEOUT, name + "统计判报警查日表超过 " + STAT_LOOKUP_BUDGET.toSeconds() + " 秒，剩下的下一轮再判");
                    }
                    try {
                        return src.readings(sensor, from, to);
                    } catch (DbException e) {
                        run[0] = StatRun.FAILED;
                        throw e;
                    }
                }

                @Override
                public boolean faultSeen(String sensor, LocalDateTime from, LocalDateTime to) {
                    Integer bits = statuses.bitsIn(sensor, from, to);
                    return bits != null && (bits & Codes.ST_NOT_REAL) != 0;
                }

                @Override
                public List<Derived> nearby(String sensor, LocalDateTime from, LocalDateTime to) {
                    List<Derived> out = new ArrayList<>();
                    Set<String> uids = new HashSet<>();
                    for (Derived d : detector.current())
                        if (d.sensor.equals(sensor) && d.overlaps(from, to, now) && uids.add(d.uid)) out.add(d);
                    try {
                        if (store != null) for (Derived d : store.overlapping(db, sensor, from, to, rules)) if (uids.add(d.uid)) out.add(d);
                    } catch (RuntimeException e) {
                        run[0] = StatRun.FAILED;
                        log.warn("{} 统计判报警查本机库出错（{} 下一轮再判）：{}", name, sensor, e.toString());
                        throw e;
                    }
                    return out;
                }
            });
            if (dirty.isEmpty()) return run[0];
            List<Derived> fresh = dirty.stream().filter(d -> d.writtenAt == null && d.id == null).toList();
            if (store != null) store.save(dirty, clock.millis());
            Derived.saved(dirty, now);
            remember(dirty);
            for (Derived d : fresh) log.info("{} 统计判出：{}", name, d);
        } catch (RuntimeException e) {
            log.warn("{} 统计判报警出错（采集照常）：{}", name, e.toString());
            return StatRun.FAILED;
        }
        return run[0];
    }

    /** 统计判定（测试看）。 */
    StatDetector statDetector() {
        return statDetector;
    }

    /**
     * 给平台判定看的矿上报警（3.9d）：没结束、此刻又不算进行中的老记录（孤儿）当它在开始那一刻结束；没结束的标校最多算 calibrateStuck。
     * "进行中"和快照用同一套（{@link SnapshotBuilder#mineLive}），按 now 那一刻的实时表算。
     */
    private List<AlarmEvent> forDetectors(List<AlarmEvent> events, LocalDateTime now) {
        Set<String> live = builder.mineLive(sensors, events, now, prevLive, normalSince, confirmed()).keys();
        return SnapshotBuilder.closeOrphans(events, live, now, detectProps.calibrateStuck());
    }

    private Set<String> confirmed() {
        return detector == null ? Set.of() : detector.confirmedYcbj(d -> true);
    }

    /** 每轮实时记"读数正常从几点起"（3.9c）。上一轮成功隔了 NORMAL_GAP 以上：中间不知道，全部从这一轮重新记 */
    private void trackNormal(LocalDateTime now, List<Sensor> list) {
        if (normalAt != null && Duration.between(normalAt, now).compareTo(NORMAL_GAP) > 0) normalSince.clear();
        normalAt = now;
        Set<String> codes = new HashSet<>();
        for (Sensor s : list) {
            codes.add(s.code());
            if (builder.readingNormal(s, now)) normalSince.putIfAbsent(s.code(), now);
            else normalSince.remove(s.code());
        }
        normalSince.keySet().retainAll(codes);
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
            if (moved) {
                var last = lastSeen.get(c);
                if (detector != null && observedOffline.remove(c) && last != null && last.isBefore(now)) {
                    var earliest = now.minus(detectProps.gapMax());
                    if (last.isBefore(earliest)) log.warn("{} {} 单矿补算只回看最近 {} 小时",name,c,detectProps.gapMax().toHours());
                    var task = new Recovery(c,last.isBefore(earliest) ? earliest : last,now);
                    pendingRecovery.add(task);
                    unsavedRecovery.add(task);
                }
                lastSeen.put(c, now);
            }
            else if (!lastSeen.containsKey(c)) {
                LocalDateTime own = later(up, val);
                if (own != null) lastSeen.put(c, own.isAfter(now) ? now : own);
            }
            if (detector != null && lastSeen.containsKey(c) && lastSeen.get(c).isBefore(now.minusMinutes(rules.mineOfflineMinutes())))
                observedOffline.add(c);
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

    /**
     * 刚写进本机库的也放进 recentDerived：判定器手上的结束 3 分钟后就从内存里拿掉了，本机库要等对账（30 分钟）才重新载入，
     * 不放的话这中间今日报警会少算它（3.8 补算时查出，3.7a 起就有）。
     */
    private void remember(List<Derived> saved) {
        for (Derived d : saved) recentDerived.put(d.uid, d);
    }

    /** 从本机库载入近 eventHours 的平台判出的（并进计数用） */
    private void loadDerived(LocalDateTime now) {
        if (store == null) return;
        recentDerived.clear();
        for (Derived d : store.loadSince(db, now.minusHours(p.eventHours()), rules)) recentDerived.put(d.uid, d);
    }

    /**
     * 矿上后来补传了报警记录（第二天整批重传等）：本机库里"矿上没传"的（内存里判定器手上的它们自己会对），对上了改成"后来补的"。
     * 和实时判定一样看时间有没有重叠（前后放宽 2 分钟）、读数超限判的不拿馈电异常来对；矿上结束后读数还超才另开的那种，不拿之前结束了的那条来对；没结束的老孤儿当它在开始那一刻结束
     * （第十五轮 #10、#11：原来只看开始时间，10 秒就结束的短报警会把后面另开的并掉，漏传的长报警补传了又对不上）。
     */
    private void lateMerge(LocalDateTime now) {
        if (store == null || !alarms.loaded()) return;
        Set<String> inMemory = new HashSet<>();
        for (Derived d : detector.current()) inMemory.add(d.uid);
        for (Derived d : statDetector.recent()) inMemory.add(d.uid);
        Map<String, List<AlarmEvent>> alarmsOf = new HashMap<>();
        for (AlarmEvent e : eventsForDetectors())
            if (e.level() == Codes.Level.ALARM) alarmsOf.computeIfAbsent(e.sensor(), k -> new ArrayList<>(2)).add(e);
        List<Derived> changed = new ArrayList<>();
        for (Derived d : recentDerived.values()) {
            if (d.ycbj != Ycbj.UNREPORTED || d.active || inMemory.contains(d.uid)) continue;
            for (AlarmEvent e : alarmsOf.getOrDefault(d.sensor, List.of())) {
                if (!e.standsFor(d.byValue()) || e.start().isAfter(d.end.plus(detectProps.matchSlack())) || e.until(now).isBefore(d.start.minus(detectProps.matchSlack()))
                        || detector.endedBefore(d, e, now)) continue;
                d.ycbj = Ycbj.LATE_MERGED;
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

    /**
     * 矿上报的和平台判的并到一起（和 AlarmBook 一样新的在前）：平台判出、没对上矿上报警记录的（近 eventHours 开始的和还在进行的）转成报警事件加进来；
     * 对上了的以矿上那条为准，矿上那条记下是从平台哪条接过来的（几条都对上它时取开始最晚的——页面上刚才显示的那条）。
     */
    private List<AlarmEvent> withDerived(List<AlarmEvent> mine, LocalDateTime now) {
        Map<String, Derived> all = new HashMap<>(recentDerived);
        for (Derived d : detector.current()) all.put(d.uid, d);
        for (Derived d : statDetector.recent()) all.put(d.uid, d);
        LocalDateTime from = now.minusHours(p.eventHours());
        Map<String, Derived> matched = new HashMap<>();
        List<AlarmEvent> out = new ArrayList<>();
        for (Derived d : all.values()) {
            if (!d.unmatched()) matched.merge(d.matchedKey, d, (a, b) -> b.start.isAfter(a.start) ? b : a);
            else if (replayed(d) && d.active) continue; // 停机补算回放到一半的样子，不是此刻的：补完再上屏（不然几小时前的报警会红一下、响一声）
            else if (d.active || !d.start.isBefore(from) || !d.end.isBefore(from)) out.add(d.toEvent());
        }
        for (AlarmEvent e : mine) out.add(matched.containsKey(e.key()) ? e.withMergedFrom(matched.get(e.key()).uid) : e);
        out.sort(Comparator.comparing(AlarmEvent::start).reversed().thenComparing(AlarmEvent::key));
        return out;
    }

    /** 判定落后、正在补停机那段（或出错等着再补）的时候，从那段日表里回放出来的 */
    private boolean replayed(Derived d) {
        return gapFrom != null && d.backfilled && !d.start.isBefore(gapFrom);
    }

    private void loadAlarms(String why) {
        Instant t = clock.instant();
        lastFullTry = t;
        try {
            long t0 = System.nanoTime();
            Source.AlarmLoad l = src.alarmsFull(windowStart());
            alarms.replaceAll(l.rows());
            alarmSince = l.now().minus(p.alarmLookback());
            alarmsAt = l.now();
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

    // 矿的补传文件可能先到统计，日表稍后才到。曲线随到随补，判尖峰留到该矿日表回放后。
    private boolean waitingForReplay(Stat row, Recovery replayed) {
        if (replayed == null && observedOffline.contains(row.mine()) && !row.start().isBefore(lastSeen.get(row.mine()).minus(p.statsLookback())))
            return true;
        for (var task : pendingRecovery) {
            // 同矿前后两次恢复可能回看同一段统计。前一段日表失败时，后续任务不能先把它判成尖峰。
            // 当前任务已回放完日表，不等自己，也不让后一次恢复的回看区间反过来挡住它。
            if (replayed != null && !task.to().isBefore(replayed.to())) continue;
            if (task.mine().equals(row.mine()) && !row.start().isBefore(task.from().minus(p.statsLookback()))
                    && row.start().isBefore(task.to().plus(MineRecovery.WAIT))) return true;
        }
        return false;
    }

    void statsCycle() {
        startGapStats(); // 停机那段的上次没补完（出错、报警没取到）：接着补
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
            if (gap == null) detectStats(now, rows, null); // 补停机那段的时候不判（补完那段统计一起判，这几行下次回看还在）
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
        if (events != null && fanMonitor != null) events = fanMonitor.filterVisible(events);
        if (events != null && detector != null) events = withDerived(events, now);
        if (events != null && fanMonitor != null && !fanMonitor.events(now).isEmpty()) {
            events = new ArrayList<>(events);
            events.addAll(fanMonitor.events(now));
        }
        if (events != null && sensors != null) trackRemoved(events, byCode.keySet(), now);
        SnapshotBuilder.Built b = builder.buildWithKeys(new SnapshotBuilder.Input(db, name, ++version, t, now, mines, sensors, lastUpload,
                Map.copyOf(lastSeen), events, stats, pReal, pAlarm, pReconcile, pStats, prevLive, Map.copyOf(normalSince),
                detector == null ? Set.of() : detector.confirmedYcbj(d -> !replayed(d)), List.copyOf(removed.values())), stationRows);
        if (b.liveKeys() != null) prevLive = b.liveKeys();
        return b.snapshot();
    }

    /**
     * 报着井下甲烷 / CO 报警时测点从有效测点里没了（删了 / 失效）：记日志、给页面 30 分钟短提示（第十四轮 ②）。上一份快照里在进行中、
     * 这一份测点没了的才算（早就删了的不算）；测点又回来了、或矿上的结束记录到了，提示就撤掉。平台判的要等判定器收了尾（连着两轮不见）。
     */
    private void trackRemoved(List<AlarmEvent> events, Set<String> present, LocalDateTime now) {
        Map<String, List<AlarmEvent>> gone = new HashMap<>();
        Set<String> ended = new HashSet<>(), platformGas = new HashSet<>();
        for (AlarmEvent e : events) {
            if (e.gas() == null || e.level() != Codes.Level.ALARM) continue;
            if (e.fromMine() && e.ended()) ended.add(e.key());
            if (!e.fromMine() && !e.ended()) platformGas.add(e.key());
            boolean was = e.fromMine() ? prevLive != null && prevLive.contains(e.key()) && !e.ended()
                    : prevPlatformGas.contains(e.key()) && "SENSOR_REMOVED".equals(e.closeReason());
            if (was && !present.contains(e.sensor())) gone.computeIfAbsent(e.sensor(), k -> new ArrayList<>(1)).add(e);
        }
        prevPlatformGas = platformGas;
        removed.values().removeIf(r -> present.contains(r.alarm().event().sensor()) || ended.contains(r.alarm().event().key())
                || !now.isBefore(r.at().plus(REMOVED_KEEP)));
        gone.forEach((sensor, es) -> {
            es.sort(Comparator.comparing(AlarmEvent::type)); // 超限为主，断电、馈电异常做伴生
            AlarmEvent e = es.get(0);
            List<String> companions = es.stream().map(AlarmEvent::type).filter(x -> !x.equals(e.type())).distinct().toList();
            if (removed.putIfAbsent(sensor, new GasRemoved(new LiveAlarm(e, companions, null, null, null, true, null, e.mergedFrom()), now)) == null)
                log.warn("{} 测点在报{}时从有效测点里没了（删了 / 失效）：{} {} {} 开始 {}，没收到结束", name, e.gas() == SensorKind.CH4 ? "甲烷" : "CO",
                        sensor, e.address(), Codes.typeName(e.type()), DbTime.fmt(e.start()));
        });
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
