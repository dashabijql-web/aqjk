package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.DbCollectorTest.FakeSource;
import com.xkjt.aqjk.screen.DbCollectorTest.TestClock;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 停机补算（计划"实时值判出的报警也算"3.8）：后端停了、库断了，判定停了 2 分钟以上的，按日表把那段补上；"判到哪了"每 60 秒记进本机库。
 * 库的时钟比本机快 30 秒（FakeSource），下面说的时刻都是库的时钟。
 */
class MonitorBackfillTest {

    private static final String CH4 = code(GJH, "0001", "A1");

    @TempDir Path dir;
    private LocalDb local;
    private DerivedAlarmStore store;
    private final TestClock clock = new TestClock(t("2026-12-11 10:00:00")); // 库 10:00:30
    private final FakeSource src = new FakeSource(clock);
    private final AtomicReference<DbSnapshot> snap = new AtomicReference<>();

    @BeforeEach
    void open() {
        local = LocalDb.open(dir.resolve("aqjk.db"));
        store = new DerivedAlarmStore(local, "R1");
    }

    @AfterEach
    void close() {
        local.close();
    }

    private DbCollector collector(Executor next) {
        return new DbCollector("sg", "陕甘库", Fx.SG_MINES, src, Fx.rules(), CollectProperties.defaults(), DetectProperties.defaults(), store,
                clock, next, snap::set);
    }

    private DbCollector collector() {
        return collector(Runnable::run);
    }

    /** 实时表此刻：甲烷读数 v（报警值 1.0、解除值 0.8），读数时间 = 库的时钟往前 10 秒 */
    private void current(double v, int status) {
        var at = src.dbNow().minusSeconds(10);
        src.sensors.clear();
        src.sensors.add(new Sensor(CH4, GJH, GJH + "-S1", "0001", "回风巷甲烷", 1.0, "%", v, null, null, status, at, null, null, null, 0.8,
                null, null, "MN"));
        src.last.put(GJH, at);
        src.last.put(Fx.XINAN, at);
    }

    /** 日表：[from, to) 每分钟一条，读数按时刻给 */
    private void minutes(String from, String to, Function<LocalDateTime, Double> v, Function<LocalDateTime, Integer> status) {
        for (LocalDateTime x = t(from); x.isBefore(t(to)); x = x.plusMinutes(1))
            src.monitor.add(new Monitor(CH4, x, status.apply(x), String.valueOf(v.apply(x))));
    }

    private void minutes(String from, String to, Function<LocalDateTime, Double> v) {
        minutes(from, to, v, x -> 0);
    }

    private static boolean in(LocalDateTime x, String from, String to) {
        return !x.isBefore(t(from)) && x.isBefore(t(to));
    }

    private List<Map<String, Object>> rows() {
        return local.jdbc().queryForList("SELECT * FROM derived_alarm ORDER BY start_ms");
    }

    private String watermark() {
        return local.jdbc().queryForObject("SELECT last_rt_db_time FROM collect_watermark WHERE db_key = 'sg'", String.class);
    }

    private long monitorCalls() {
        return src.calls.stream().filter(c -> c.startsWith("monitor ")).count();
    }

    @Test
    void 停了一小时_那段超限又恢复的补出来_起止是读数时间_记补算出的_补完接着判此刻的() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> in(x, "2026-12-11 09:20:00", "2026-12-11 09:23:00") ? 1.5 : 0.2);
        current(1.2, 0); // 此刻又超了：补完这一轮接着按实时判
        collector().realtimeCycle();

        List<Map<String, Object>> r = rows();
        assertThat(r).hasSize(2);
        assertThat(r.get(0)).containsEntry("start_time", "2026-12-11 09:20:00").containsEntry("end_time", "2026-12-11 09:23:00")
                .containsEntry("state", "ENDED").containsEntry("close_reason", "VALUE_RECOVERED").containsEntry("peak_value", 1.5)
                .containsEntry("backfilled", 1).containsEntry("ycbj_match_state", "UNREPORTED").containsEntry("source_kind", "REALTIME_VALUE");
        assertThat(r.get(1)).containsEntry("start_time", "2026-12-11 10:00:20").containsEntry("state", "ACTIVE").containsEntry("backfilled", 0);
        // 日表 5 分钟一段，从 09:00:30 往前 35 分钟开始取（标校位挂了多久、矿在不在线要往前看）
        assertThat(src.calls).contains("monitor 2026-12-11 08:25:30 ~ 2026-12-11 08:30:30", "monitor 2026-12-11 09:55:30 ~ 2026-12-11 10:00:30");
        assertThat(monitorCalls()).isEqualTo(19);
        assertThat(watermark()).isEqualTo("2026-12-11 10:00:30");
        assertThat(local.jdbc().queryForObject("SELECT last_backfill_to FROM collect_watermark", String.class)).isEqualTo("2026-12-11 10:00:30");
        // 补出来的并进今日报警
        assertThat(snap.get().mines().get(GJH).events()).anyMatch(e -> e.start().equals(t("2026-12-11 09:20:00")) && !e.fromMine());
    }

    @Test
    void 重启前没结束的_按日表读数收尾_还是同一行() {
        // 先正常跑：09:00:30 判出一条进行中的
        clock.plus(Duration.ofMinutes(-60)); // 库 09:00:30
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
        current(1.5, 0);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("state", "ACTIVE"));
        long id = ((Number) rows().get(0).get("id")).longValue();

        // 后端停了一小时；那段日表里 09:11 读数恢复
        clock.plus(Duration.ofMinutes(60)); // 库 10:00:30
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> x.isBefore(t("2026-12-11 09:11:00")) ? 1.5 : 0.2);
        current(0.2, 0);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("id", (int) id).containsEntry("state", "ENDED")
                .containsEntry("close_reason", "VALUE_RECOVERED").containsEntry("end_time", "2026-12-11 09:11:00").containsEntry("backfilled", 0));
    }

    @Test
    void 每条读数都判_10秒里的尖峰也补得出() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> 0.2);
        src.monitor.add(new Monitor(CH4, t("2026-12-11 09:20:01"), 0, "1.5"));
        src.monitor.add(new Monitor(CH4, t("2026-12-11 09:20:05"), 0, "0.3"));
        current(0.2, 0);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 09:20:01")
                .containsEntry("end_time", "2026-12-11 09:20:05"));
    }

    @Test
    void 矿上报了的不另算() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> in(x, "2026-12-11 09:20:00", "2026-12-11 09:23:00") ? 1.5 : 0.2);
        src.full.add(Fx.alarm("9001", CH4, Codes.T_OVER, "2026-12-11 09:20:10", "2026-12-11 09:23:05", "2026-12-11 09:23:06"));
        current(0.2, 0);
        collector().realtimeCycle();
        // 09:20:00 那一刻矿上的还没开始（和实时一样先判出、等矿上记录）；09:21 看到了，对上
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "MERGED"));
        assertThat(snap.get().mines().get(GJH).events()).allMatch(AlarmEvent::fromMine);
    }

    @Test
    void 标校位挂超30分钟的不再信_往前看的那段里就挂着也算得出来() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        // 08:26 起一直带标校位、读数 2.0（标气）
        minutes("2026-12-11 08:26:00", "2026-12-11 09:10:00", x -> 2.0, x -> Codes.ST_CALIBRATE);
        minutes("2026-12-11 09:10:00", "2026-12-11 10:00:00", x -> 0.2);
        current(0.2, 0);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 09:01:00")
                .containsEntry("end_time", "2026-12-11 09:10:00"));
    }

    @Test
    void 标校不到30分钟的照旧不算() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> in(x, "2026-12-11 09:10:00", "2026-12-11 09:15:00") ? 2.0 : 0.2,
                x -> in(x, "2026-12-11 09:10:00", "2026-12-11 09:15:00") ? Codes.ST_CALIBRATE : 0);
        current(0.2, 0);
        collector().realtimeCycle();
        assertThat(rows()).isEmpty();
    }

    @Test
    void 那段里矿不传了_进行中的按离线收尾() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 09:31:00", x -> x.isBefore(t("2026-12-11 09:20:00")) ? 0.2 : 1.5); // 09:30 以后没读数
        current(0.2, 0);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("close_reason", "MINE_OFFLINE")
                .containsEntry("end_time", "2026-12-11 09:30:00"));
    }

    @Test
    void 缺口不到2分钟不补() {
        store.saveWatermark("sg", t("2026-12-11 08:59:00"), 0, null, 0);
        clock.plus(Duration.ofMinutes(-60)); // 库 09:00:30，缺口 90 秒
        current(0.2, 0);
        collector().realtimeCycle();
        assertThat(monitorCalls()).isZero();
        assertThat(watermark()).isEqualTo("2026-12-11 09:00:30");
    }

    @Test
    void 第一次上线没记过_从今天0点补() {
        minutes("2026-12-11 03:00:00", "2026-12-11 03:05:00", x -> 1.5);
        current(0.2, 0);
        collector().realtimeCycle();
        assertThat(src.calls).contains("monitor 2026-12-10 23:25:00 ~ 2026-12-10 23:30:00");
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 03:00:00"));
    }

    @Test
    void 停了三天_只补最近48小时() {
        store.saveWatermark("sg", t("2026-12-08 10:00:00"), 0, null, 0);
        current(0.2, 0);
        ArrayDeque<Runnable> queue = new ArrayDeque<>(); // 段多，排队跑（当场跑会一层套一层）
        DbCollector c = collector(queue::add);
        c.realtimeCycle();
        while (!queue.isEmpty()) queue.poll().run();
        assertThat(c.gapRunning()).isFalse();
        assertThat(src.calls.stream().filter(x -> x.startsWith("monitor ")).findFirst()).hasValue("monitor 2026-12-09 09:25:30 ~ 2026-12-09 09:30:30");
        assertThat(watermark()).isEqualTo("2026-12-11 10:00:30");
    }

    @Test
    void 补的时候实时一轮照常取数但不判_补完下一轮接着判() {
        ArrayDeque<Runnable> queue = new ArrayDeque<>();
        DbCollector c = collector(queue::add);
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> 0.2);
        current(0.2, 0);
        c.realtimeCycle(); // 开始补：这一轮取第一段，后面的排队
        assertThat(c.gapRunning()).isTrue();
        assertThat(monitorCalls()).isEqualTo(1);

        clock.plus(Duration.ofSeconds(10));
        current(1.5, 0);
        c.realtimeCycle(); // 实时照取，不判
        assertThat(rows()).isEmpty();
        assertThat(snap.get().realtime().loaded()).isTrue();

        while (!queue.isEmpty()) queue.poll().run();
        assertThat(c.gapRunning()).isFalse();
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("state", "ACTIVE").containsEntry("backfilled", 0));
    }

    @Test
    void 补到一半出错_停在断点_1分钟后接着补_实时判定一直停着() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> in(x, "2026-12-11 09:40:00", "2026-12-11 09:42:00") ? 1.5 : 0.2);
        src.failMonitorFrom = t("2026-12-11 09:30:00");
        current(1.5, 0);
        DbCollector c = collector();
        c.realtimeCycle();
        assertThat(rows()).as("出错这一轮不判此刻的").isEmpty();
        assertThat(watermark()).isEqualTo("2026-12-11 09:05:30"); // 每 60 秒才记一次：记的是第一次推过 09:00:30 的那段

        clock.plus(Duration.ofSeconds(30));
        c.realtimeCycle();
        assertThat(src.calls.stream().filter(x -> x.equals("monitor 2026-12-11 09:25:30 ~ 2026-12-11 09:30:30")).count()).as("1 分钟内不再试")
                .isEqualTo(1);

        src.failMonitorFrom = null;
        clock.plus(Duration.ofSeconds(40));
        current(0.2, 0);
        c.realtimeCycle(); // 从断点 09:25:30 接着补（往前 35 分钟重新看状态）
        assertThat(src.calls).contains("monitor 2026-12-11 08:50:30 ~ 2026-12-11 08:55:30");
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 09:40:00")
                .containsEntry("backfilled", 1));
        assertThat(c.gapRunning()).isFalse();
    }

    @Test
    void 连着3次补不成_放弃这段_实时接着判() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> 0.2);
        src.failMonitorFrom = t("2026-12-11 09:30:00");
        current(1.5, 0);
        DbCollector c = collector();
        for (int i = 0; i < 3; i++) {
            c.realtimeCycle();
            clock.plus(Duration.ofSeconds(61));
            current(1.5, 0);
        }
        assertThat(rows()).as("第 3 次放弃后同一轮就判此刻的").singleElement()
                .satisfies(x -> assertThat(x).containsEntry("state", "ACTIVE").containsEntry("backfilled", 0));
        long before = monitorCalls();
        c.realtimeCycle();
        assertThat(monitorCalls()).as("放弃了就不再补").isEqualTo(before);
    }

    @Test
    void 平时每60秒记一次判到哪了() {
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
        current(0.2, 0);
        DbCollector c = collector();
        c.realtimeCycle();
        assertThat(watermark()).isEqualTo("2026-12-11 10:00:30");
        clock.plus(Duration.ofSeconds(30));
        current(0.2, 0);
        c.realtimeCycle();
        assertThat(watermark()).isEqualTo("2026-12-11 10:00:30");
        clock.plus(Duration.ofSeconds(30));
        current(0.2, 0);
        c.realtimeCycle();
        assertThat(watermark()).isEqualTo("2026-12-11 10:01:30");
    }

    @Test
    void 那段的5分钟统计也补判() {
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        minutes("2026-12-11 08:26:00", "2026-12-11 10:00:00", x -> 0.2);
        src.stats.add(new Rows.Stat(CH4, GJH, t("2026-12-11 09:40:00"), t("2026-12-11 09:44:59"), 1.6, t("2026-12-11 09:41:30"), 0.2,
                t("2026-12-11 09:40:10"), 0.4)); // 两次读数之间的尖峰
        current(0.2, 0);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("source_kind", "STAT_EXTREME")
                .containsEntry("start_time", "2026-12-11 09:41:30").containsEntry("ycbj_match_state", "UNREPORTED"));
    }

    @Test
    void 矿上的报警按回放到的那一刻的样子给() {
        AlarmEvent e = new AlarmEvent("k", GJH, CH4, "0001", SensorKind.CH4, "001", t("2026-12-11 09:20:00"), t("2026-12-11 09:25:00"), true,
                "x", "%", 1.5, 1.0);
        assertThat(MonitorBackfill.asOf(List.of(e), t("2026-12-11 09:19:59"))).isEmpty();
        assertThat(MonitorBackfill.asOf(List.of(e), t("2026-12-11 09:22:00"))).singleElement()
                .satisfies(x -> assertThat(x.ended()).isFalse()).satisfies(x -> assertThat(x.end()).isNull());
        assertThat(MonitorBackfill.asOf(List.of(e), t("2026-12-11 09:25:00"))).singleElement().isSameAs(e);
    }
}
