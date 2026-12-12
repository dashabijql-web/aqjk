package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.DbCollectorTest.FakeSource;
import com.xkjt.aqjk.screen.DbCollectorTest.TestClock;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 平台先判出、矿上的报警记录后到：两条交接时页面上不能空一下、更不能一直空着（计划 3.10e）。 */
class HandoverTest {

    private static final String CH4 = code(GJH, "0001", "A1");

    @TempDir Path dir;
    private LocalDb local;
    private DerivedAlarmStore store;
    private final TestClock clock = new TestClock(t("2026-12-11 10:00:00")); // 库的时钟快 30 秒：10:00:30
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

    private DbCollector collector() {
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
        return new DbCollector("sg", "陕甘库", Fx.SG_MINES, src, Fx.rules(), CollectProperties.defaults(), DetectProperties.defaults(), store,
                clock, Runnable::run, snap::set);
    }

    /** 甲烷读数 v（报警值 1.0、解除值 0.8），读数时间 = 库的时钟往前 10 秒 */
    private void reading(double v, String warn, int status) {
        var at = src.dbNow().minusSeconds(10);
        src.sensors.clear();
        src.sensors.add(new Sensor(CH4, GJH, GJH + "-S1", "0001", "回风巷甲烷", 1.0, "%", v, null, warn, status, at, null, null, null, 0.8,
                null, null, "MN"));
        src.last.put(GJH, at);
        src.last.put(XINAN, at);
    }

    private List<LiveAlarm> ongoing() {
        return snap.get().mines().get(GJH).ongoing();
    }

    private MineFacts gjh() {
        return snap.get().mines().get(GJH);
    }

    private static final String KEY = CH4 + "|001|2026-12-11 10:00:40", RT = "RT|" + CH4 + "|HIGH|2026-12-11 10:00:20";

    /** 平台先判出（10:00:20 的读数），20 秒后矿上的超限记录（10:00:40 开始、没结束）到了；实时表的报警状态是 warn */
    private DbCollector handedOver(String warn, int status) {
        DbCollector c = collector();
        reading(1.5, null, 0);
        c.realtimeCycle();
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.event().key()).isEqualTo(RT));
        src.changes.add(Fx.alarm("1", CH4, "001", "2026-12-11 10:00:40", null, "2026-12-11 10:00:45"));
        clock.plus(Duration.ofSeconds(20));
        reading(1.6, warn, status);
        c.realtimeCycle();
        return c;
    }

    private void mineEnds(String end) {
        src.changes.clear();
        src.changes.add(Fx.alarm("1", CH4, "001", "2026-12-11 10:00:40", end, "2026-12-11 10:30:00"));
    }

    private void run(DbCollector c, int seconds, double v, String warn, int status) {
        for (int i = 0; i < seconds; i += 10) {
            clock.plus(Duration.ofSeconds(10));
            reading(v, warn, status);
            c.realtimeCycle();
        }
    }

    // ================= 交接 =================

    @Test
    void 等够90秒才算矿上没传_之前不加小标() {
        DbCollector c = collector();
        reading(1.5, null, 0);
        c.realtimeCycle();
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.event().unreported()).isFalse());
        run(c, 100, 1.5, null, 0);
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.event().unreported()).isTrue());
    }

    @Test
    void 对上了_换成矿上那条_带着平台那条的id_重启后也带着() {
        DbCollector c = handedOver("001", Codes.ST_OVER);
        assertThat(ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(KEY);
            assertThat(a.mergedFrom()).isEqualTo(RT);
        });
        src.full.add(Fx.alarm("1", CH4, "001", "2026-12-11 10:00:40", null, "2026-12-11 10:00:45"));
        clock.plus(Duration.ofSeconds(10));
        reading(1.6, "001", Codes.ST_OVER);
        collector().realtimeCycle();
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.mergedFrom()).isEqualTo(RT));
        // 结束了以后也带着
        mineEnds("2026-12-11 10:02:00");
        run(c, 120, 0.2, null, 0);
        assertThat(ongoing()).isEmpty();
        assertThat(gjh().events()).singleElement().satisfies(e -> {
            assertThat(e.key()).isEqualTo(KEY);
            assertThat(e.mergedFrom()).isEqualTo(RT);
        });
    }

    @Test
    void 对上的是断电_超限才是主报警_也带着平台那条的id() {
        DbCollector c = collector();
        reading(1.5, null, 0);
        c.realtimeCycle();
        src.changes.add(Fx.alarm("1", CH4, "002", "2026-12-11 10:00:40", null, "2026-12-11 10:00:45"));
        clock.plus(Duration.ofSeconds(20));
        reading(1.6, "002", Codes.ST_CUTOFF);
        c.realtimeCycle();
        src.changes.add(Fx.alarm("2", CH4, "001", "2026-12-11 10:00:40", null, "2026-12-11 10:00:55"));
        clock.plus(Duration.ofSeconds(10));
        reading(1.6, "001", Codes.ST_OVER);
        c.realtimeCycle();
        assertThat(ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().type()).isEqualTo("001");
            assertThat(a.companions()).containsExactly("002");
            assertThat(a.mergedFrom()).isEqualTo(RT);
        });
    }

    @Test
    void 矿上的记录到了_实时表报警状态没跟上_照旧在进行中() {
        DbCollector c = handedOver(null, 0);
        for (int i = 0; i < 80; i++) { // 13 分钟：开始 10 分钟以上、又不算进行中的会被当成孤儿
            assertThat(ongoing()).as("第 %s 轮：读数一直超着、矿上也报了", i).singleElement()
                    .satisfies(a -> assertThat(a.event().key()).isEqualTo(KEY));
            run(c, 10, 1.6, null, 0);
        }
        // 读数恢复、平台那条收尾：实时表没报、矿上还没传结束，不再挂着（和原来一样）
        run(c, 20, 0.2, null, 0);
        assertThat(ongoing()).isEmpty();
    }

    @Test
    void 实时表报警状态卡在超量程上_对上的超限照样是主报警() {
        src.changes.add(Fx.alarm("9", CH4, "008", "2026-12-11 08:00:00", null, "2026-12-11 08:00:05"));
        handedOver("008", 0);
        assertThat(ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(KEY);
            assertThat(a.companions()).containsExactly("008");
        });
    }

    @Test
    void 矿上的记录很快就结束了_读数还超着_平台另开一条接着报() {
        DbCollector c = handedOver("001", Codes.ST_OVER);
        mineEnds("2026-12-11 10:01:00");
        run(c, 300, 1.7, null, 0);
        assertThat(ongoing()).as("矿上 10:01 结束了，读数到 10:05 一直超着").singleElement().satisfies(a -> {
            assertThat(a.event().source()).isEqualTo(AlarmEvent.REALTIME);
            assertThat(a.event().start()).as("矿上结束 90 秒以后的第一条读数").isEqualTo(t("2026-12-11 10:02:40"));
            assertThat(a.event().unreported()).isTrue();
        });
        assertThat(local.jdbc().queryForList("SELECT * FROM derived_alarm ORDER BY id")).hasSize(2).first()
                .satisfies(r -> assertThat(r).containsEntry("state", "ENDED").containsEntry("close_reason", "YCBJ_ENDED")
                        .containsEntry("end_time", "2026-12-11 10:01:00").containsEntry("ycbj_match_state", "MERGED")
                        .containsEntry("peak_value", 1.7));
        // 今日报警还是一次（3 分钟内接着的合成一次），列表里是"反复第 2 次"、不另出一行已结束的
        assertThat(AlarmTally.day(gjh().events(), snap.get().now(), TallyProperties.defaults().merge()).alarmToday()).isEqualTo(1);
        Incidents in = new Incidents(gjh().events(), ongoing(), snap.get().now(), TallyProperties.defaults().merge());
        assertThat(in.ended()).isEmpty();
        assertThat(in.repeatOf(ongoing().get(0).event()).times()).isEqualTo(2);
    }

    @Test
    void 矿上的记录结束了_读数在报警值和解除值之间_不另开() {
        DbCollector c = handedOver("001", Codes.ST_OVER);
        mineEnds("2026-12-11 10:01:00");
        run(c, 300, 0.9, null, 0);
        assertThat(ongoing()).isEmpty();
        run(c, 10, 0.2, null, 0);
        assertThat(local.jdbc().queryForList("SELECT * FROM derived_alarm")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("state", "ENDED").containsEntry("close_reason", "VALUE_RECOVERED"));
    }

    @Test
    void 报警状态没跟上_矿上超限断电一起报的_照样合成一条() {
        DbCollector c = handedOver(null, 0);
        src.changes.add(Fx.alarm("2", CH4, "002", "2026-12-11 10:00:40", null, "2026-12-11 10:00:55"));
        run(c, 10, 1.6, null, 0);
        assertThat(ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(KEY);
            assertThat(a.companions()).containsExactly("002");
        });
    }

    // ================= 报着气体被删的测点（3.10d） =================

    private void sensorGone() {
        src.sensors.clear();
        src.last.put(GJH, src.dbNow()); // 矿还在传
    }

    @Test
    void 矿上报着甲烷超限_测点被删了_给30分钟短提示() {
        DbCollector c = handedOver("001", Codes.ST_OVER);
        assertThat(gjh().gasRemoved()).isEmpty();
        clock.plus(Duration.ofSeconds(10));
        sensorGone();
        c.realtimeCycle();
        assertThat(ongoing()).isEmpty();
        assertThat(gjh().gasRemoved()).singleElement().satisfies(r -> {
            assertThat(r.alarm().event().key()).isEqualTo(KEY);
            assertThat(r.alarm().readingLost()).isTrue();
            assertThat(r.alarm().mergedFrom()).isEqualTo(RT);
            assertThat(r.at()).isEqualTo(t("2026-12-11 10:01:00"));
        });
        assertThat(snap.get().mines().get(XINAN).gasRemoved()).isEmpty();
        clock.plus(Duration.ofMinutes(29));
        sensorGone();
        c.realtimeCycle();
        assertThat(gjh().gasRemoved()).hasSize(1);
        clock.plus(Duration.ofMinutes(1));
        sensorGone();
        c.realtimeCycle();
        assertThat(gjh().gasRemoved()).as("满 30 分钟").isEmpty();
        clock.plus(Duration.ofMinutes(1));
        c.realtimeCycle();
        assertThat(gjh().gasRemoved()).as("不会又冒出来").isEmpty();
    }

    @Test
    void 删点提示_测点又回来了_或矿上的结束到了_就撤掉() {
        DbCollector c = handedOver("001", Codes.ST_OVER);
        clock.plus(Duration.ofSeconds(10));
        sensorGone();
        c.realtimeCycle();
        assertThat(gjh().gasRemoved()).hasSize(1);
        run(c, 10, 1.6, "001", Codes.ST_OVER);
        assertThat(gjh().gasRemoved()).isEmpty();
        assertThat(ongoing()).hasSize(1);
        clock.plus(Duration.ofSeconds(10));
        sensorGone();
        c.realtimeCycle();
        assertThat(gjh().gasRemoved()).hasSize(1);
        mineEnds("2026-12-11 10:01:20");
        clock.plus(Duration.ofSeconds(10));
        sensorGone();
        c.realtimeCycle();
        assertThat(gjh().gasRemoved()).isEmpty();
    }

    @Test
    void 平台判的甲烷报警_测点被删了_收尾以后给短提示_早就删了的不给() {
        DbCollector c = collector();
        reading(1.5, null, 0);
        c.realtimeCycle();
        for (int i = 0; i < 2; i++) { // 连着两轮不见才算删了
            assertThat(gjh().gasRemoved()).isEmpty();
            clock.plus(Duration.ofSeconds(10));
            sensorGone();
            c.realtimeCycle();
        }
        assertThat(ongoing()).isEmpty();
        assertThat(gjh().gasRemoved()).singleElement().satisfies(r -> assertThat(r.alarm().event().key()).isEqualTo(RT));
        // 后端重启：本机库里有这条"测点删了"的老记录，不当成刚删的
        clock.plus(Duration.ofSeconds(10));
        sensorGone();
        collector().realtimeCycle();
        assertThat(gjh().events()).anyMatch(e -> "SENSOR_REMOVED".equals(e.closeReason()));
        assertThat(gjh().gasRemoved()).isEmpty();
    }

    @Test
    void 不在报警的测点被删_不给提示() {
        DbCollector c = collector();
        reading(0.2, null, 0);
        c.realtimeCycle();
        clock.plus(Duration.ofSeconds(10));
        sensorGone();
        c.realtimeCycle();
        assertThat(gjh().gasRemoved()).isEmpty();
    }
}
