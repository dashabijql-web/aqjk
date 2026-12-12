package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.DbCollectorTest.FakeSource;
import com.xkjt.aqjk.screen.DbCollectorTest.TestClock;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;
import java.util.concurrent.Executor;

/** 采集器 + 本机库 + 假数据源的造数办法（SeamTest、Round15Test 用）。库的时钟比本机快 30 秒（FakeSource），测试里写的时刻都是库的时钟。 */
abstract class CollectorTestBase {

    static final String CH4 = code(GJH, "0001", "A1");

    @TempDir Path dir;
    LocalDb local;
    DerivedAlarmStore store;
    final TestClock clock = new TestClock(t("2026-12-11 10:00:00")); // 库 10:00:30
    final FakeSource src = new FakeSource(clock);
    final AtomicReference<DbSnapshot> snap = new AtomicReference<>();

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

    DbCollector collector() {
        return collector(Runnable::run);
    }

    DbCollector collector(Executor next) {
        return new DbCollector("sg", "陕甘库", Fx.SG_MINES, src, Fx.rules(), CollectProperties.defaults(), DetectProperties.defaults(), store,
                clock, next, snap::set);
    }

    /** 拨到库的时钟 dbTime，实时表里甲烷（报警值 1.0、解除值 0.8）读数 v、读数时间 at；日表里也记一条 */
    void reading(String dbTime, String at, double v, int status) {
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

    void reading(String dbTime, String at, double v) {
        reading(dbTime, at, v, 0);
    }

    /** 日表：[from, to) 每分钟一条 */
    void minutes(String from, String to, double v) {
        for (LocalDateTime x = t(from); x.isBefore(t(to)); x = x.plusMinutes(1)) src.monitor.add(new Monitor(CH4, x, 0, String.valueOf(v)));
    }

    static Stat stat(String start, String ext, double max) {
        return new Stat(CH4, GJH, t(start), t(start).plusSeconds(299), max, t(ext), 0.2, t(start).plusSeconds(5), 0.4);
    }

    List<Map<String, Object>> rows() {
        return local.jdbc().queryForList("SELECT * FROM derived_alarm ORDER BY start_ms, id");
    }

    /** 本机库能读、写不进去（磁盘满那样；只有一个连接，所以 PRAGMA 一直管用）的时候干点什么 */
    void whileWriteFails(Runnable r) {
        local.jdbc().execute("PRAGMA query_only = ON");
        try {
            r.run();
        } finally {
            local.jdbc().execute("PRAGMA query_only = OFF");
        }
    }

    /** 本机库读写都不行（表暂时改了名）的时候干点什么 */
    void whileStoreDown(Runnable r) {
        local.jdbc().execute("ALTER TABLE derived_alarm RENAME TO derived_alarm_x");
        try {
            r.run();
        } finally {
            local.jdbc().execute("ALTER TABLE derived_alarm_x RENAME TO derived_alarm");
        }
    }
}
