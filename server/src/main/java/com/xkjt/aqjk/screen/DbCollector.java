package com.xkjt.aqjk.screen;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 一个库的采集器（A3）。三个库各一个，都跑在 A2 给这个库的采集线程上（同一时刻每库最多一条采集 SQL），
 * 所以下面的状态不加锁；对外只发不可变的 {@link DbSnapshot}。
 *
 * <ul>
 * <li>实时一轮（每 10 秒）：库的时钟、各矿最后上传、实时表、报警增量（UPDATETIME ≥ 上次的库时钟 − 30 分钟，按 ID 合并），同一个只读事务</li>
 * <li>报警全量（启动、每 30 分钟对账、增量连不上之后）：近 35 天开始的 + 所有没结束的，整个换掉</li>
 * <li>5 分钟统计（每 5 分钟）：启动时一段一段补齐 24 小时，之后每次回看 60 分钟</li>
 * </ul>
 * 哪一步出错只记那一类数据的错，别的照常；快照里保留上一次成功的数（A5 按各类"最后成功时间"标滞后，不当成 0）。
 */
final class DbCollector {

    private static final Logger log = LoggerFactory.getLogger(DbCollector.class);
    private static final Duration FULL_RETRY = Duration.ofMinutes(1);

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
    private List<Sensor> sensors;
    private Map<String, LocalDateTime> lastUpload;
    /** 库的时钟比本机快多少（最近一次实时一轮量的）；库连不上时"现在"照样往前走 */
    private Duration dbOffset;
    private Instant lastFullTry = Instant.EPOCH;
    private LocalDateTime alarmSince;
    private Part pReal = Part.NEVER, pAlarm = Part.NEVER, pStats = Part.NEVER;
    private boolean backfilling;
    private long version;

    DbCollector(String db, String name, List<Mine> mines, Source src, SensorRules rules, CollectProperties p, Clock clock,
            Executor next, Consumer<DbSnapshot> publish) {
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

    /** 还没采到任何东西时的快照（各类都是"没载入"）。 */
    DbSnapshot empty() {
        return build();
    }

    // ================= 实时一轮 =================

    void realtimeCycle() {
        // 全量还没载入成功过：最多每分钟试一次（整表扫，库有毛病时别每 10 秒扫一遍）
        if (!alarms.loaded() && Duration.between(lastFullTry, clock.instant()).compareTo(FULL_RETRY) >= 0) loadAlarms("首次");
        Instant t = clock.instant();
        boolean wantAlarms = alarms.loaded();
        long t0 = System.nanoTime();
        try {
            Source.Realtime r = src.realtime(wantAlarms ? alarmSince : null);
            if (log.isDebugEnabled())
                log.debug("{} 实时一轮：测点 {}，报警增量 {} 行，{} 毫秒", name, r.sensors().size(),
                        r.alarmChanges() == null ? "-" : r.alarmChanges().size(), (System.nanoTime() - t0) / 1_000_000);
            dbOffset = Duration.between(localNow(), r.now());
            sensors = r.sensors();
            lastUpload = r.lastUpload();
            pReal = pReal.ok(t);
            if (r.alarmChanges() != null) {
                alarms.merge(r.alarmChanges());
                alarms.prune(windowStart());
                alarmSince = r.now().minus(p.alarmLookback());
                pAlarm = pAlarm.ok(t);
            } else if (r.alarmError() != null) {
                pAlarm = pAlarm.fail(t, r.alarmError());
                log.warn("{} 报警增量：{}", name, r.alarmError());
            }
        } catch (DbException e) {
            pReal = pReal.fail(t, e.getMessage());
            if (wantAlarms) pAlarm = pAlarm.fail(t, e.getMessage()); // 增量和实时在同一个事务里，一起没取到
            log.warn("{} 实时一轮失败：{}", name, e.getMessage());
        }
        rebuild();
    }

    // ================= 报警全量 =================

    /** 每 30 分钟对账：整个重新载入（补增量漏掉的、库里删掉的、旧系统把 UPDATETIME 写坏的）。 */
    void reconcile() {
        loadAlarms("对账");
        rebuild();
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
            log.info("{} 报警全量（{}）：{} 行，{} 毫秒", name, why, l.rows().size(), (System.nanoTime() - t0) / 1_000_000);
        } catch (DbException e) {
            pAlarm = pAlarm.fail(t, e.getMessage());
            log.warn("{} 报警全量（{}）失败：{}", name, why, e.getMessage());
        }
    }

    // ================= 5 分钟统计 =================

    void statsCycle() {
        if (backfilling) return;
        LocalDateTime now = now();
        if (!stats.loaded()) {
            // 补齐曲线要的这么多小时：从最早那个整点往前多取 10 分钟（有的矿 5 分钟段不从整点开始）
            LocalDateTime from = now.truncatedTo(ChronoUnit.HOURS).minusHours(p.trendHours() - 1).minusMinutes(10);
            backfilling = true;
            backfill(from, now.plusMinutes(5));
            return;
        }
        Instant t = clock.instant();
        try {
            List<Stat> rows = src.stats(now.minus(p.statsLookback()), now.plusMinutes(5));
            stats.merge(gasOnly(rows));
            stats.prune(trendStart(now).minusMinutes(10));
            pStats = pStats.ok(t);
        } catch (DbException e) {
            pStats = pStats.fail(t, e.getMessage());
            log.warn("{} 5 分钟统计失败：{}", name, e.getMessage());
        }
        rebuild();
    }

    /** 启动时补统计：一段一段查（每段 statsChunk），段与段之间把采集线程让给实时一轮。中途出错就停，下一个 5 分钟从头再补。 */
    private void backfill(LocalDateTime from, LocalDateTime end) {
        Instant t = clock.instant();
        LocalDateTime to = from.plus(p.statsChunk());
        if (to.isAfter(end)) to = end;
        try {
            stats.merge(gasOnly(src.stats(from, to)));
        } catch (DbException e) {
            backfilling = false;
            pStats = pStats.fail(t, e.getMessage());
            log.warn("{} 补 24 小时统计失败（{} 起）：{}", name, DbTime.fmt(from), e.getMessage());
            rebuild();
            return;
        }
        if (to.isBefore(end)) {
            LocalDateTime f = to;
            try {
                next.execute(() -> {
                    try {
                        backfill(f, end);
                    } catch (RuntimeException e) {
                        backfilling = false;
                        log.error("{} 补 24 小时统计出错", name, e);
                    }
                });
            } catch (RuntimeException e) { // 服务正在关、采集线程不收任务了：别让"正在补"一直挂着
                backfilling = false;
                log.warn("{} 补 24 小时统计没排上：{}", name, e.toString());
            }
            return;
        }
        stats.markLoaded();
        backfilling = false;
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
        LocalDateTime now = now();
        Map<String, Sensor> byCode = new HashMap<>();
        if (sensors != null) for (Sensor s : sensors) byCode.put(s.code(), s);
        List<AlarmEvent> events = alarms.loaded() ? alarms.events(byCode::get, rules) : null;
        return builder.build(new SnapshotBuilder.Input(db, name, ++version, t, now, mines, sensors, lastUpload, events, stats, pReal,
                pAlarm, pStats));
    }

    /** 按库的时钟算的"现在"（本机时钟 + 最近一次量到的差）；一次都没量到时用本机时钟。 */
    private LocalDateTime now() {
        LocalDateTime local = localNow();
        return dbOffset == null ? local : local.plus(dbOffset);
    }

    private LocalDateTime localNow() {
        return LocalDateTime.now(clock.withZone(DbTime.ZONE));
    }

    private LocalDateTime windowStart() {
        return now().truncatedTo(ChronoUnit.DAYS).minusDays(p.alarmWindowDays());
    }

    private LocalDateTime trendStart(LocalDateTime now) {
        return now.truncatedTo(ChronoUnit.HOURS).minusHours(p.trendHours() - 1);
    }
}
