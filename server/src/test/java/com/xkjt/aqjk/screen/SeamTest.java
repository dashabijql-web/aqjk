package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.DbCollectorTest.FakeSource;
import com.xkjt.aqjk.screen.DbCollectorTest.TestClock;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 平台判报警的接缝（计划"实时值判出的报警也算"3.12a）：写本机库失败了再写、后端重启前后那一两分钟、统计判出后矿上才补报。
 * 库的时钟比本机快 30 秒（FakeSource），下面说的时刻都是库的时钟。
 */
class SeamTest {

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
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
    }

    @AfterEach
    void close() {
        local.close();
    }

    private DbCollector collector() {
        return new DbCollector("sg", "陕甘库", Fx.SG_MINES, src, Fx.rules(), CollectProperties.defaults(), DetectProperties.defaults(), store,
                clock, Runnable::run, snap::set);
    }

    /** 拨到库的时钟 dbTime，实时表里甲烷（报警值 1.0、解除值 0.8）读数 v、读数时间 at；日表里也记一条 */
    private void reading(String dbTime, String at, double v, int status) {
        clock.now = t(dbTime).minus(src.skew).atZone(com.xkjt.aqjk.oracle.DbTime.ZONE).toInstant();
        src.sensors.clear();
        src.sensors.add(new Sensor(CH4, GJH, GJH + "-S1", "0001", "回风巷甲烷", 1.0, "%", v, null, null, status, t(at), null, null, null, 0.8,
                null, null, "MN"));
        src.last.put(GJH, t(at));
        src.last.put(Fx.XINAN, t(at));
        src.monitor.removeIf(m -> m.time().equals(t(at)));
        src.monitor.add(new Monitor(CH4, t(at), status, String.valueOf(v)));
        src.readings.removeIf(r -> r.time().equals(t(at)));
        src.readings.add(new Reading(t(at), status, String.valueOf(v)));
    }

    private void reading(String dbTime, String at, double v) {
        reading(dbTime, at, v, 0);
    }

    /** 日表：[from, to) 每分钟一条 */
    private void minutes(String from, String to, double v) {
        for (LocalDateTime x = t(from); x.isBefore(t(to)); x = x.plusMinutes(1)) src.monitor.add(new Monitor(CH4, x, 0, String.valueOf(v)));
    }

    private static Stat stat(String start, String ext, double max) {
        return new Stat(CH4, GJH, t(start), t(start).plusSeconds(299), max, t(ext), 0.2, t(start).plusSeconds(5), 0.4);
    }

    private List<Map<String, Object>> rows() {
        return local.jdbc().queryForList("SELECT * FROM derived_alarm ORDER BY start_ms, id");
    }

    /** 本机库能读、写不进去（磁盘满那样）的时候干点什么 */
    private void whileWriteFails(Runnable r) {
        local.jdbc().execute("CREATE TRIGGER no_write BEFORE INSERT ON derived_alarm BEGIN SELECT RAISE(ABORT, '写不进去'); END");
        try {
            r.run();
        } finally {
            local.jdbc().execute("DROP TRIGGER no_write");
        }
    }

    /** 本机库读写都不行（表暂时改了名）的时候干点什么 */
    private void whileStoreDown(Runnable r) {
        local.jdbc().execute("ALTER TABLE derived_alarm RENAME TO derived_alarm_x");
        try {
            r.run();
        } finally {
            local.jdbc().execute("ALTER TABLE derived_alarm_x RENAME TO derived_alarm");
        }
    }

    // ---------------- 写本机库失败 ----------------

    @Test
    void 实时判出来没写成_下一轮接着写_写不成超过2分钟也不当成停机去补() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 0.2);
        c.realtimeCycle();
        whileWriteFails(() -> {
            for (int i = 0; i < 20; i++) { // 10:00:40 起 3 分 10 秒，每 10 秒一轮
                String now = com.xkjt.aqjk.oracle.DbTime.fmt(t("2026-12-11 10:00:40").plusSeconds(10L * i));
                reading(now, now, 1.5);
                c.realtimeCycle();
            }
        });
        assertThat(src.calls).as("判定没停过，别去补算").noneMatch(x -> x.startsWith("monitor "));
        assertThat(snap.get().mines().get(GJH).ongoing()).as("写不成照样上屏").hasSize(1);
        reading("2026-12-11 10:04:00", "2026-12-11 10:04:00", 1.5);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 10:00:40")
                .containsEntry("state", "ACTIVE").containsEntry("repeat_count", 1).containsEntry("ycbj_match_state", "UNREPORTED"));
    }

    @Test
    void 统计判出来没写成_下一轮接着写() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 0.2);
        c.realtimeCycle();
        c.statsCycle(); // 启动补曲线，不判
        src.stats.add(stat("2026-12-11 09:50:00", "2026-12-11 09:52:00", 1.6));
        whileWriteFails(c::statsCycle);
        assertThat(rows()).isEmpty();
        c.statsCycle(); // 极值时刻已经判过、不重判，但没写成的要接着写
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 09:52:00")
                .containsEntry("source_kind", "STAT_EXTREME"));
    }

    @Test
    void 统计判的时候本机库查不了_下一轮再判() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 0.2);
        c.realtimeCycle();
        c.statsCycle();
        src.stats.add(stat("2026-12-11 09:50:00", "2026-12-11 09:52:00", 1.6));
        whileStoreDown(c::statsCycle);
        c.statsCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 09:52:00"));
    }

    @Test
    void 统计给本机库里的老记录补峰值没写成_下一轮接着写() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 1.2);
        c.realtimeCycle();
        reading("2026-12-11 10:02:30", "2026-12-11 10:02:20", 0.2);
        c.realtimeCycle();
        reading("2026-12-11 10:10:30", "2026-12-11 10:10:20", 0.2);
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
        DbCollector c2 = collector(); // 重启：这条早结束了，不在内存里
        c2.realtimeCycle();
        c2.statsCycle();
        src.stats.add(stat("2026-12-11 10:00:00", "2026-12-11 10:01:30", 1.9));
        whileWriteFails(c2::statsCycle);
        c2.statsCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("peak_value", 1.9)
                .containsEntry("peak_time", "2026-12-11 10:01:30"));
    }

    @Test
    void 补算写到一半没写成_从断点重新喂_次数不会多算() {
        minutes("2026-12-11 08:26:00", "2026-12-11 09:20:00", 0.2);
        minutes("2026-12-11 09:20:00", "2026-12-11 09:22:00", 1.5);
        minutes("2026-12-11 09:22:00", "2026-12-11 10:00:00", 0.2);
        store.saveWatermark("sg", t("2026-12-11 09:00:30"), 0, null, 0);
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 0.2);
        DbCollector c = collector();
        whileWriteFails(c::realtimeCycle);
        assertThat(rows()).isEmpty();
        reading("2026-12-11 10:01:40", "2026-12-11 10:01:30", 0.2);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 09:20:00")
                .containsEntry("end_time", "2026-12-11 09:22:00").containsEntry("repeat_count", 1).containsEntry("state", "ENDED"));
    }

    // ---------------- 重启的接缝 ----------------

    @Test
    void 刚判出来就重启_补算重新喂到开始前的读数_不会先结束又续上多算一次() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 0.2);
        c.realtimeCycle(); // "判到哪了"记的是 10:00:30，下一次要 60 秒后才记
        reading("2026-12-11 10:00:50", "2026-12-11 10:00:45", 0.3);
        c.realtimeCycle();
        reading("2026-12-11 10:01:10", "2026-12-11 10:01:05", 1.5);
        c.realtimeCycle(); // 判出一条，后端马上停了
        assertThat(rows()).hasSize(1);

        minutes("2026-12-11 10:02:05", "2026-12-11 10:30:00", 1.5);
        reading("2026-12-11 10:30:10", "2026-12-11 10:30:05", 1.5);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 10:01:05")
                .containsEntry("state", "ACTIVE").containsEntry("repeat_count", 1));
        assertThat(snap.get().mines().get(GJH).ongoing()).singleElement().satisfies(a -> assertThat(a.event().repeat()).isEqualTo(1));
    }

    @Test
    void 刚结束就重启_补算重新喂到结束前的读数_不另开一条() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 1.5);
        c.realtimeCycle();
        reading("2026-12-11 10:02:10", "2026-12-11 10:02:05", 1.5);
        c.realtimeCycle(); // 矿上没传；"判到哪了"记的是 10:02:10
        reading("2026-12-11 10:02:40", "2026-12-11 10:02:35", 1.4);
        c.realtimeCycle();
        reading("2026-12-11 10:03:00", "2026-12-11 10:02:55", 0.2);
        c.realtimeCycle(); // 结束，后端停了（离上次记还不到 60 秒）
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("end_time", "2026-12-11 10:02:55")
                .containsEntry("ycbj_match_state", "UNREPORTED"));

        minutes("2026-12-11 10:03:55", "2026-12-11 10:30:00", 0.2);
        reading("2026-12-11 10:30:10", "2026-12-11 10:30:05", 0.2);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 10:00:20")
                .containsEntry("end_time", "2026-12-11 10:02:55").containsEntry("repeat_count", 1));
    }

    @Test
    void 结束后重启_3分钟内又越限_还是接着原来那条() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 1.5);
        c.realtimeCycle();
        reading("2026-12-11 10:02:10", "2026-12-11 10:02:05", 0.2);
        c.realtimeCycle(); // 结束、矿上没传
        reading("2026-12-11 10:03:30", "2026-12-11 10:03:25", 1.5); // 重启用了 80 秒
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 10:00:20")
                .containsEntry("state", "ACTIVE").containsEntry("repeat_count", 2));
    }

    @Test
    void 矿上结束后读数还超才另开的那条_重启后不拿矿上那条老的来对() {
        DbCollector c = collector();
        src.full.add(Fx.alarm("9001", CH4, Codes.T_OVER, "2026-12-11 09:50:00", "2026-12-11 10:00:10", "2026-12-11 10:00:20"));
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 1.5);
        c.realtimeCycle(); // 矿上刚结束 90 秒内的旧读数：不另开
        assertThat(rows()).isEmpty();
        reading("2026-12-11 10:02:00", "2026-12-11 10:01:50", 1.5);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 10:01:50")
                .containsEntry("ycbj_match_state", "PENDING"));

        reading("2026-12-11 10:03:00", "2026-12-11 10:02:50", 1.5);
        collector().realtimeCycle(); // 重启
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "PENDING"));
        assertThat(snap.get().mines().get(GJH).ongoing()).singleElement().satisfies(a -> assertThat(a.event().fromMine()).isFalse());
    }

    @Test
    void 对上矿上记录的时刻_重启后再写还在() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 1.5);
        c.realtimeCycle();
        src.changes.add(Fx.alarm("9001", CH4, Codes.T_OVER, "2026-12-11 10:00:20", null, "2026-12-11 10:00:40"));
        src.full.add(src.changes.get(0));
        reading("2026-12-11 10:00:50", "2026-12-11 10:00:45", 1.5);
        c.realtimeCycle();
        Object at = rows().get(0).get("matched_at");
        assertThat(at).isNotNull();
        reading("2026-12-11 10:01:50", "2026-12-11 10:01:45", 1.8);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("matched_at", at).containsEntry("peak_value", 1.8));
    }

    @Test
    void 停机前那一小时晚到的统计_补算时也判() {
        // 郭家河的统计晚 10～18 分钟才到：09:45 那段 10:02 才入库，后端 10:00:30 停了，13 点才起来——平时的回看（60 分钟）已经够不着
        minutes("2026-12-11 09:00:00", "2026-12-11 13:00:00", 0.2);
        for (LocalDateTime x = t("2026-12-11 09:00:00"); x.isBefore(t("2026-12-11 13:00:00")); x = x.plusMinutes(1))
            src.readings.add(new Reading(x, 0, "0.2"));
        src.stats.add(stat("2026-12-11 09:45:00", "2026-12-11 09:47:00", 1.6));
        reading("2026-12-11 13:00:10", "2026-12-11 13:00:05", 0.2);
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", "2026-12-11 09:47:00")
                .containsEntry("source_kind", "STAT_EXTREME"));
    }

    // ---------------- 统计判出后矿上才补报 ----------------

    @Test
    void 统计判出后矿上过一阵才报_下一次统计就对上_只算矿上那条() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 0.2);
        c.realtimeCycle();
        c.statsCycle();
        src.stats.add(stat("2026-12-11 09:50:00", "2026-12-11 09:52:00", 1.6));
        c.statsCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "UNREPORTED"));

        src.changes.add(Fx.alarm("9001", CH4, Codes.T_OVER, "2026-12-11 09:51:40", "2026-12-11 09:52:20", "2026-12-11 10:04:00"));
        reading("2026-12-11 10:05:30", "2026-12-11 10:05:20", 0.2);
        c.realtimeCycle();
        c.statsCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "LATE_MERGED")
                .containsEntry("matched_ycbj_key", CH4 + "|001|2026-12-11 09:51:40"));
        assertThat(snap.get().mines().get(GJH).events()).allMatch(AlarmEvent::fromMine);
    }

    @Test
    void 统计刚判出还在等矿上记录就重启_接回来接着等() {
        DbCollector c = collector();
        reading("2026-12-11 10:00:30", "2026-12-11 10:00:20", 0.2);
        c.realtimeCycle();
        c.statsCycle();
        src.stats.add(stat("2026-12-11 09:55:00", "2026-12-11 09:59:50", 1.6)); // 极值才过去 40 秒
        c.statsCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "PENDING"));

        reading("2026-12-11 10:02:20", "2026-12-11 10:02:15", 0.2);
        DbCollector c2 = collector();
        c2.realtimeCycle();
        c2.statsCycle(); // 启动补曲线
        c2.statsCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "UNREPORTED")
                .containsEntry("repeat_count", 1));
    }
}
