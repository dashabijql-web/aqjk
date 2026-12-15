package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.DbCollectorTest.FakeSource;
import com.xkjt.aqjk.screen.DbCollectorTest.TestClock;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 实时值判报警接进采集器、写本机库（计划"实时值判出的报警也算"3.5b）：开、更新、等矿上记录、重启接回、标校起点查日表。 */
class DerivedAlarmFlowTest {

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

    /** 一直在跑的样子：本机库里记着"判到了现在"（不触发停机补算；补算另见 MonitorBackfillTest） */
    private DbCollector collector() {
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
        return new DbCollector("sg", "陕甘库", Fx.SG_MINES, src, Fx.rules(), CollectProperties.defaults(), DetectProperties.defaults(), store,
                clock, Runnable::run, snap::set);
    }

    /** 甲烷读数 v（报警值 1.0、解除值 0.8），读数时间 = 库的时钟往前 10 秒；两个矿都在传 */
    private void reading(double v, int status) {
        var at = src.dbNow().minusSeconds(10);
        src.sensors.clear();
        src.sensors.add(new Sensor(CH4, GJH, GJH + "-S1", "0001", "回风巷甲烷", 1.0, "%", v, null, null, status, at, null, null, null, 0.8,
                null, null, "MN"));
        src.last.put(GJH, at);
        src.last.put(XINAN, at);
    }

    private Map<String, Object> row() {
        List<Map<String, Object>> rows = local.jdbc().queryForList("SELECT * FROM derived_alarm");
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    @Test
    void 判出来写本机库_等够90秒记矿上没传_重启接回来接着判() {
        DbCollector c = collector();
        reading(1.5, 0);
        c.realtimeCycle(); // 第一轮：报警全量 + 实时 + 判
        Map<String, Object> r = row();
        assertThat(r).containsEntry("event_uid", "RT|" + CH4 + "|HIGH|2026-12-11 10:00:20").containsEntry("state", "ACTIVE")
                .containsEntry("ycbj_match_state", "PENDING").containsEntry("source_kind", "REALTIME_VALUE").containsEntry("db_key", "sg")
                .containsEntry("start_time", "2026-12-11 10:00:20").containsEntry("peak_value", 1.5).containsEntry("rule_version", "R1")
                .containsEntry("threshold_val", 1.0).containsEntry("dis_threshold", 0.8);
        long id = ((Number) r.get("id")).longValue();
        assertThat(c.detector().current().get(0).id).isEqualTo(id);

        clock.plus(Duration.ofSeconds(100));
        reading(1.8, 0);
        c.realtimeCycle();
        assertThat(row()).containsEntry("ycbj_match_state", "UNREPORTED").containsEntry("peak_value", 1.8)
                .containsEntry("peak_time", "2026-12-11 10:02:00");

        // 后端重启：新的采集器从本机库接回这一条，读数恢复了就结束它（还是同一行）
        DbCollector c2 = collector();
        clock.plus(Duration.ofSeconds(60));
        reading(0.5, 0);
        c2.realtimeCycle();
        assertThat(row()).containsEntry("id", (int) id).containsEntry("state", "ENDED").containsEntry("close_reason", "VALUE_RECOVERED")
                .containsEntry("end_time", "2026-12-11 10:03:00").containsEntry("peak_value", 1.8);
    }

    @Test
    void 启动时就挂着标校位_查日表看挂了多久_超30分钟照判() {
        DbCollector c = collector();
        reading(2.0, Codes.ST_CALIBRATE);
        src.readings.add(new Reading(t("2026-12-11 09:25:00"), Codes.ST_CALIBRATE, "2.0")); // 日表：近 35 分钟一直带着标校位
        src.readings.add(new Reading(t("2026-12-11 10:00:00"), Codes.ST_CALIBRATE, "2.0"));
        c.realtimeCycle();
        assertThat(src.calls).anyMatch(x -> x.startsWith("readings " + CH4));
        assertThat(row()).containsEntry("state", "ACTIVE");

        // 只挂了 10 分钟的：信它，不判
        local.jdbc().update("DELETE FROM derived_alarm");
        FakeSource src2 = new FakeSource(clock);
        src2.sensors.addAll(src.sensors);
        src2.last.putAll(src.last);
        src2.readings.add(new Reading(t("2026-12-11 09:50:00"), 0, "0.1"));
        src2.readings.add(new Reading(t("2026-12-11 09:51:00"), Codes.ST_CALIBRATE, "2.0"));
        DbCollector c2 = new DbCollector("sg", "陕甘库", Fx.SG_MINES, src2, Fx.rules(), CollectProperties.defaults(),
                DetectProperties.defaults(), store, clock, Runnable::run, snap::set);
        c2.realtimeCycle();
        assertThat(local.jdbc().queryForObject("SELECT COUNT(*) FROM derived_alarm", Integer.class)).isZero();
    }

    @Test
    void 启动时就挂着标校位_日表查不出起点_信标校位_5分钟内不再查日表() {
        // 12-11 Gemini 抽查提的：查不出来的没记下，原来每 10 秒查一次日表
        DbCollector c = collector();
        for (int i = 0; i < 6; i++) {
            reading(2.0, Codes.ST_CALIBRATE);
            c.realtimeCycle();
            clock.plus(Duration.ofSeconds(10));
        }
        assertThat(src.calls.stream().filter(x -> x.startsWith("readings " + CH4)).count()).isEqualTo(1);
        assertThat(local.jdbc().queryForObject("SELECT COUNT(*) FROM derived_alarm", Integer.class)).as("查不出起点照旧信标校位").isZero();
        clock.plus(DbCollector.CAL_MISS_RETRY);
        reading(2.0, Codes.ST_CALIBRATE);
        c.realtimeCycle();
        assertThat(src.calls.stream().filter(x -> x.startsWith("readings " + CH4)).count()).as("过了 5 分钟再查一次").isEqualTo(2);
    }

    @Test
    void 统计判出的写本机库_开始结束都是极值时刻_矿上标的时段留着() {
        clock.plus(Duration.ofMinutes(10)); // 库的时钟 10:10:30（先拨钟再建：先建的话中间 10 分钟算停机，那段统计在补算时就判了）
        DbCollector c = collector();
        reading(0.2, 0);
        src.stats.add(new Rows.Stat(CH4, GJH, t("2026-12-11 10:05:00"), t("2026-12-11 10:09:59"), 1.6, t("2026-12-11 10:02:30"), 0.2,
                t("2026-12-11 10:00:10"), 0.5)); // 玉华那样标晚一个 5 分钟
        c.realtimeCycle();
        c.statsCycle(); // 启动：先补 24 小时曲线（只取甲烷 CO），不判
        assertThat(local.jdbc().queryForObject("SELECT COUNT(*) FROM derived_alarm", Integer.class)).isZero();
        c.statsCycle(); // 之后每 5 分钟回看：判
        assertThat(row()).containsEntry("source_kind", "STAT_EXTREME").containsEntry("state", "ENDED").containsEntry("close_reason", "STAT_POINT")
                .containsEntry("start_time", "2026-12-11 10:02:30").containsEntry("end_time", "2026-12-11 10:02:30")
                .containsEntry("duration_estimated", 1).containsEntry("slot_start", "2026-12-11 10:05:00").containsEntry("peak_value", 1.6)
                .containsEntry("ycbj_match_state", "UNREPORTED");
        c.statsCycle(); // 再回看一次：不重复写
        assertThat(local.jdbc().queryForObject("SELECT COUNT(*) FROM derived_alarm", Integer.class)).isEqualTo(1);
    }

    @Test
    void 平台判的并进今日报警_矿上后来报了就只算矿上那条() {
        DbCollector c = collector();
        reading(1.5, 0);
        c.realtimeCycle();
        DbSnapshot s1 = snap.get();
        assertThat(s1.mines().get(GJH).events()).anyMatch(e -> e.source().equals(AlarmEvent.REALTIME) && e.sensor().equals(CH4) && !e.ended());
        assertThat(AlarmTally.day(s1.mines().get(GJH).events(), s1.now(), Merge.NONE).alarmToday()).isEqualTo(1);

        // 矿上的报警记录 40 秒后到了：对上（MERGED），计数只剩矿上那条
        src.changes.add(Fx.alarm("9001", CH4, Codes.T_OVER, "2026-12-11 10:00:40", null, "2026-12-11 10:00:45"));
        clock.plus(Duration.ofSeconds(20));
        c.realtimeCycle();
        DbSnapshot s2 = snap.get();
        assertThat(row()).containsEntry("ycbj_match_state", "MERGED");
        assertThat(s2.mines().get(GJH).events()).noneMatch(e -> !e.fromMine());
        assertThat(AlarmTally.day(s2.mines().get(GJH).events(), s2.now(), Merge.NONE).alarmToday()).isEqualTo(1);
    }

    @Test
    void 结束后出了内存_对账之前也照样算在今日报警里() {
        DbCollector c = collector();
        reading(1.5, 0);
        c.realtimeCycle();
        clock.plus(Duration.ofSeconds(100));
        reading(0.2, 0);
        c.realtimeCycle();
        clock.plus(Duration.ofMinutes(10));
        reading(0.2, 0);
        c.realtimeCycle(); // 结束 3 分钟后判定器手上就没了（还没到 30 分钟对账）
        assertThat(c.detector().current()).isEmpty();
        DbSnapshot s = snap.get();
        assertThat(s.mines().get(GJH).events()).anyMatch(e -> !e.fromMine() && e.sensor().equals(CH4));
        assertThat(AlarmTally.day(s.mines().get(GJH).events(), s.now(), Merge.NONE).alarmToday()).isEqualTo(1);
    }

    @Test
    void 矿上第二天补传的_对账时改成后来补的() {
        DbCollector c = collector();
        reading(1.5, 0);
        c.realtimeCycle();
        clock.plus(Duration.ofSeconds(100));
        reading(0.2, 0);
        c.realtimeCycle(); // 等够 90 秒没有：矿上没传；读数也恢复了
        clock.plus(Duration.ofMinutes(10));
        c.realtimeCycle(); // 结束 3 分钟后不再放内存
        assertThat(row()).containsEntry("ycbj_match_state", "UNREPORTED").containsEntry("state", "ENDED");
        assertThat(c.detector().current()).isEmpty();
        src.full.add(Fx.alarm("9002", CH4, Codes.T_OVER, "2026-12-11 10:00:25", "2026-12-11 10:01:30", "2026-12-12 09:00:00"));
        c.reconcile();
        assertThat(row()).containsEntry("ycbj_match_state", "LATE_MERGED").containsEntry("matched_ycbj_key", CH4 + "|001|2026-12-11 10:00:25");
        assertThat(snap.get().mines().get(GJH).events()).noneMatch(e -> !e.fromMine());
    }

    @Test
    void 没开就不判() {
        DetectProperties off = new DetectProperties(false, Duration.ofSeconds(90), Duration.ofMinutes(3), Duration.ofMinutes(30),
                Duration.ofMinutes(6), Duration.ofMinutes(2), Duration.ofSeconds(90), Duration.ofSeconds(60), "R1", Duration.ofMinutes(2),
                Duration.ofHours(48), Duration.ofMinutes(5), Duration.ofSeconds(60), Map.of(), true, Duration.ofSeconds(15));
        DbCollector c = new DbCollector("sg", "陕甘库", Fx.SG_MINES, src, Fx.rules(), CollectProperties.defaults(), off, store, clock,
                Runnable::run, snap::set);
        reading(1.5, 0);
        c.realtimeCycle();
        assertThat(c.detector()).isNull();
        assertThat(local.jdbc().queryForObject("SELECT COUNT(*) FROM derived_alarm", Integer.class)).isZero();
    }
}
