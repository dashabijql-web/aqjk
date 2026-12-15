package com.xkjt.aqjk.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.config.DbSettings.Conn;
import com.zaxxer.hikari.HikariConfig;

class OracleDbTest {

    private final FakeJdbc jdbc = new FakeJdbc();
    private OracleDb db;

    private OracleDb open(int maxRows, Duration queueWait, Duration retry) {
        OracleProperties p = new OracleProperties(true, 2, 5, Duration.ofSeconds(5), Duration.ofSeconds(3), Duration.ofSeconds(8),
                Duration.ofSeconds(15), Duration.ofSeconds(20), 3, queueWait, 500, maxRows, Duration.ofSeconds(60), retry,
                Duration.ofSeconds(2));
        db = new OracleDb("xj", "新疆库", "XJLW", jdbc.dataSource(), p);
        return db;
    }

    private OracleDb open() {
        return open(500_000, Duration.ofSeconds(3), Duration.ofSeconds(60));
    }

    @AfterEach
    void close() {
        if (db != null) db.close();
    }

    @Test
    void queryTimingsSeparateStatementsEvenWhenErrorsAreHandledInsideTransaction() {
        open();
        jdbc.responder = sql -> { if (sql.contains("bad")) throw new SQLTimeoutException(); return List.of(); };
        db.read(QueryKind.REALTIME, "采集", session -> {
            session.named("测点").list("select x from t", rs -> 1);
            var alarms = session.named("增量").withTimeout(8);
            assertThrows(SQLTimeoutException.class, () -> alarms.list("select bad from t", rs -> 1));
            alarms.list("select x from t", rs -> 1);
            return null;
        });
        var samples = db.timings.drain();
        assertEquals(2, samples.size());
        assertEquals(1, samples.get("测点").count());
        assertEquals(2, samples.get("增量").count());
        assertEquals(1, samples.get("增量").errors());
        assertTrue(samples.get("增量").totalMicros() >= samples.get("增量").maxMicros());
        assertTrue(db.timings.drain().isEmpty());
    }

    @Test
    void readOnlyTransactionFirstThenRollback() {
        jdbc.responder = sql -> List.<Object[]>of(new Object[] { "a" }, new Object[] { "b" });
        List<String> r = open().read(QueryKind.REALTIME, "实时表", s -> s.list("select x from t where c = ?", rs -> rs.getString(1), "652201028630"));
        assertEquals(List.of("a", "b"), r);
        assertEquals(List.of("borrow", "timeout:3", "exec:SET TRANSACTION READ ONLY", "prepare:select x from t where c = ?", "timeout:3",
                "maxRows:500001", "bind:652201028630", "query", "rollback", "close"), jdbc.log);
        assertEquals(0, db.health().failsInRow());
        assertTrue(db.health().lastOk() != null);
    }

    @Test
    void timeoutPerKind() {
        open().read(QueryKind.INCREMENTAL, "报警", s -> s.list("select 1 from dual", rs -> 1));
        assertTrue(jdbc.log.contains("timeout:8"));
        jdbc.log.clear();
        db.online("测点历史", s -> s.list("select 1 from dual", rs -> 1));
        assertTrue(jdbc.log.contains("timeout:15"));
        assertFalse(jdbc.log.contains("timeout:3"));
    }

    @Test
    void dmlNeverReachesTheDatabase() {
        assertThrows(IllegalArgumentException.class,
                () -> open().read(QueryKind.REALTIME, "坏 SQL", s -> s.list("delete from sensor_info", rs -> 1)));
        assertFalse(jdbc.log.stream().anyMatch(l -> l.startsWith("prepare:")));
        assertTrue(jdbc.log.contains("rollback"));
        assertTrue(jdbc.log.contains("close"));
    }

    @Test
    void timeoutsAndDisconnectsAreClassified() {
        open();
        jdbc.responder = sql -> { throw new SQLTimeoutException("ORA-01013: user requested cancel of current operation", "72000", 1013); };
        assertEquals(DbException.Kind.TIMEOUT, assertThrows(DbException.class, () -> db.read(QueryKind.REALTIME, "实时表", s -> s.list("select 1 from dual", rs -> 1))).kind());
        jdbc.responder = sql -> { throw new SQLException("ORA-01013: user requested cancel", "72000", 1013); };
        assertEquals(DbException.Kind.TIMEOUT, assertThrows(DbException.class, () -> db.read(QueryKind.REALTIME, "实时表", s -> s.list("select 1 from dual", rs -> 1))).kind());
        jdbc.responder = sql -> { throw new SQLException("IO 错误: Socket read timed out", "08006", 17002); };
        assertEquals(DbException.Kind.UNAVAILABLE, assertThrows(DbException.class, () -> db.read(QueryKind.REALTIME, "实时表", s -> s.list("select 1 from dual", rs -> 1))).kind());
        jdbc.responder = sql -> { throw new SQLException("ORA-00904: invalid identifier", "42000", 904); };
        DbException e = assertThrows(DbException.class, () -> db.read(QueryKind.REALTIME, "实时表", s -> s.list("select 1 from dual", rs -> 1)));
        assertEquals(DbException.Kind.SQL, e.kind());
        assertTrue(e.getMessage().contains("新疆库「实时表」"));
        assertEquals(4, db.health().failsInRow());
        assertEquals(4, jdbc.log.stream().filter("rollback"::equals).count()); // 出错也 rollback
    }

    @Test
    void oracleDisconnectCodesAreUnavailable() {
        for (int code : new int[] { 17008, 17410, 12151, 3113, 3114 }) {
            assertEquals(DbException.Kind.UNAVAILABLE,
                    DbException.kindOf(new SQLException("断开", "99999", code)), "ORA-" + code);
        }
    }

    @Test
    void onlineRetriesOneTimeAfterUnavailable() {
        open();
        int[] calls = { 0 };
        jdbc.responder = sql -> {
            if (++calls[0] == 1) throw new SQLException("connection reset", "08006", 17410);
            return List.<Object[]>of(new Object[] { 7 });
        };
        assertEquals(List.of(7L), db.online("测点历史", s -> s.list("select 1 from dual", rs -> rs.getLong(1))));
        assertEquals(2, calls[0]);
    }

    @Test
    void missingTableTriggersOneRefreshWithinCooldown() throws Exception {
        open();
        jdbc.responder = sql -> {
            if (sql.contains("all_tables")) return List.<Object[]>of(new Object[] { "SENSOR_INFO" });
            throw new SQLException("ORA-00942: table or view does not exist", "42000", 942);
        };
        for (int i = 0; i < 3; i++) {
            DbException e = assertThrows(DbException.class,
                    () -> db.read(QueryKind.REALTIME, "日表", s -> s.list("select 1 from SENSOR_MONITOR_20261210", rs -> 1)));
            assertEquals(DbException.Kind.MISSING_TABLE, e.kind());
        }
        waitFor(() -> db.tables().loaded());
        Thread.sleep(200);
        assertEquals(1, jdbc.log.stream().filter(l -> l.contains("all_tables")).count());
    }

    @Test
    void onlineQueriesAreLimitedPerDatabase() throws Exception {
        open(500_000, Duration.ofMillis(200), Duration.ofSeconds(60));
        CountDownLatch inside = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        jdbc.responder = sql -> {
            inside.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return List.of();
        };
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            List<java.util.concurrent.Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 3; i++) fs.add(pool.submit(() -> db.online("历史", s -> s.list("select 1 from dual", rs -> 1))));
            assertTrue(inside.await(5, TimeUnit.SECONDS));
            long t0 = System.nanoTime();
            DbException e = assertThrows(DbException.class, () -> db.online("历史", s -> s.list("select 1 from dual", rs -> 1)));
            long waited = (System.nanoTime() - t0) / 1_000_000;
            assertEquals(DbException.Kind.BUSY, e.kind());
            assertTrue(waited >= 150 && waited < 2000, "排队等了 " + waited + " 毫秒");
            release.countDown();
            for (var f : fs) f.get(5, TimeUnit.SECONDS);
            assertEquals(0, db.health().failsInRow()); // 排队满了不算库的毛病
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void tooManyRowsIsAnError() {
        open(2, Duration.ofSeconds(3), Duration.ofSeconds(60));
        jdbc.responder = sql -> List.<Object[]>of(new Object[] { 1 }, new Object[] { 2 }, new Object[] { 3 });
        DbException e = assertThrows(DbException.class, () -> db.read(QueryKind.REALTIME, "实时表", s -> s.list("select 1 from dual", rs -> 1)));
        assertEquals(DbException.Kind.SQL, e.kind());
        assertTrue(jdbc.log.contains("rollback"));
    }

    @Test
    void tablesRetryUntilTheDatabaseIsBack() throws Exception {
        open(500_000, Duration.ofSeconds(3), Duration.ofMillis(100));
        jdbc.responder = sql -> { throw new SQLException("IO 错误: The Network Adapter could not establish the connection", "08006", 17002); };
        db.refreshTablesAsync("启动");
        Thread.sleep(350);
        assertFalse(db.tables().loaded());
        jdbc.responder = sql -> List.<Object[]>of(new Object[] { "SENSOR_INFO" }, new Object[] { "SENSOR_ALARM_2026" });
        waitFor(() -> db.tables().loaded());
        assertEquals(2, db.tables().size());
        assertTrue(jdbc.log.contains("bind:XJLW")); // 按表的主人查名单
        assertTrue(db.health().tablesMissingNow().contains("STATION_INFO")); // 看不到的表报出来
    }

    @Test
    void scheduledCollectSurvivesErrors() throws Exception {
        open();
        CountDownLatch three = new CountDownLatch(3);
        db.scheduleCollect("测试", Duration.ZERO, Duration.ofMillis(20), () -> {
            three.countDown();
            throw new IllegalStateException("采集出错");
        });
        assertTrue(three.await(3, TimeUnit.SECONDS)); // 第一轮抛了异常，后面照样跑
    }

    @Test
    void hikariDisablesJavaNetNioSoReadTimeoutSurvivesQueryCancel() {
        Conn conn = new Conn("sg", "陕甘库", "jdbc:oracle:thin:@127.0.0.1:1521:XJLW", "u", "p", "XKJT");
        HikariConfig cfg = OracleDb.hikari(conn, OracleProperties.defaults());
        assertEquals("false", cfg.getDataSourceProperties().getProperty("oracle.jdbc.javaNetNio"));
        assertEquals("true", cfg.getDataSourceProperties().getProperty("oracle.net.disableOob"));
        assertEquals("20000", cfg.getDataSourceProperties().getProperty("oracle.jdbc.ReadTimeout"));
        assertEquals("5000", cfg.getDataSourceProperties().getProperty("oracle.net.CONNECT_TIMEOUT"));
    }

    @Test
    void blackholeTcpEndpointFailsWithinReadTimeout() throws Exception {
        List<Socket> accepted = new CopyOnWriteArrayList<>();
        ExecutorService sink = Executors.newCachedThreadPool();
        try (ServerSocket server = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            sink.submit(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket s = server.accept();
                        accepted.add(s);
                        sink.submit(() -> {
                            try (var in = s.getInputStream()) {
                                byte[] buf = new byte[4096];
                                while (in.read(buf) >= 0) {}
                            } catch (IOException ignored) {}
                        });
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });
            Conn conn = new Conn("sg", "陕甘库", "jdbc:oracle:thin:@127.0.0.1:" + server.getLocalPort() + ":XJLW", "u", "p", "XKJT");
            OracleProperties p = new OracleProperties(true, 0, 4, Duration.ofSeconds(3), Duration.ofSeconds(1), Duration.ofSeconds(1),
                    Duration.ofSeconds(1), Duration.ofSeconds(2), 3, Duration.ofSeconds(3), 500, 500_000, Duration.ofSeconds(60),
                    Duration.ofSeconds(60), Duration.ofSeconds(2));
            try (OracleDb real = new OracleDb(conn, p)) {
                long t0 = System.nanoTime();
                DbException e = assertThrows(DbException.class,
                        () -> real.read(QueryKind.REALTIME, "黑洞", s -> s.list("select 1 from dual", rs -> 1)));
                long ms = (System.nanoTime() - t0) / 1_000_000;
                assertEquals(DbException.Kind.UNAVAILABLE, e.kind());
                assertTrue(ms < 6000, "黑洞连接应快速超时退出，实际用了 " + ms + " 毫秒");
            }
        } finally {
            for (Socket s : accepted) {
                try {
                    s.close();
                } catch (IOException ignored) {}
            }
            sink.shutdownNow();
        }
    }

    private static void waitFor(java.util.function.BooleanSupplier cond) throws InterruptedException {
        long end = System.currentTimeMillis() + 3000;
        while (!cond.getAsBoolean()) {
            if (System.currentTimeMillis() > end) throw new AssertionError("等了 3 秒还没好");
            Thread.sleep(20);
        }
    }
}
