package com.xkjt.aqjk.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.config.DbSettings.Conn;
import com.xkjt.aqjk.oracle.TableCatalog.Family;

/**
 * 连三个真库的测试（只读），平时不跑；Mac 上手动跑：
 * {@code cd server && mvn -q test -Dtest=OracleLiveTest -Daqjk.live=true}（库的连接从项目根目录的交接 md 读）。
 * 会在每个库上跑一条约 1 秒就被取消的空转查询（不读表，只占 1 个 CPU 核 1 秒左右），用来确认到点真的能取消。
 */
@EnabledIfSystemProperty(named = "aqjk.live", matches = "true")
class OracleLiveTest {

    private static Map<String, Conn> conns() {
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj", new Db("新疆库", null, null, null, System.getProperty("aqjk.live.xj", "新疆联网（新疆库）"), "XJLW"),
                "sg", new Db("陕甘库", null, null, null, System.getProperty("aqjk.live.sg", "新疆联网（陕甘库，主库）"), "XKJT"),
                "tg", new Db("托管库", null, null, null, System.getProperty("aqjk.live.tg", "托管矿井"), "MKTG")), List.of(), null, List.of());
        return new DbSettings(props).all();
    }

    @Test
    void allThreeDatabases() {
        // 限时故意设短：实时 1 秒（测取消）、历史 3 秒、网络读兜底 5 秒
        OracleProperties p = new OracleProperties(true, 1, 5, Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(8),
                Duration.ofSeconds(3), Duration.ofSeconds(10), 3, Duration.ofSeconds(3), 500, 500_000, Duration.ofSeconds(60),
                Duration.ofSeconds(60), Duration.ofSeconds(2));
        for (Conn c : conns().values()) {
            try (OracleDb db = new OracleDb(c, p)) {
                long t0 = System.nanoTime();
                db.refreshTables("测试");
                System.out.printf("%s 表名单 %d 张，%d 毫秒%n", db.name(), db.tables().size(), (System.nanoTime() - t0) / 1_000_000);
                assertTrue(db.tables().size() > 1000, db.name() + " 表名单太少");
                assertTrue(db.tables().at(Family.SENSOR_MONITOR, LocalDateTime.now()).isPresent());
                assertTrue(db.tables().at(Family.SENSOR_ALARM, LocalDateTime.now()).isPresent());

                assertTrue(db.tables().missingNow().isEmpty(), db.name() + " 看不到：" + db.tables().missingNow());

                // 连接上标了程序名；只读事务开得起来（驱动没有自己先开事务，不会报 ORA-01453）。只读账号看不了 v$session，跳过
                t0 = System.nanoTime();
                try {
                    List<String> who = db.read(QueryKind.REALTIME, "程序名", s -> s.list(
                            "select program from v$session where sid = sys_context('userenv', 'sid')", rs -> rs.getString(1)));
                    System.out.printf("%s v$session.program = %s，%d 毫秒%n", db.name(), who, (System.nanoTime() - t0) / 1_000_000);
                    assertEquals(List.of("aqjk-api"), who);
                } catch (DbException e) {
                    assertEquals(DbException.Kind.MISSING_TABLE, e.kind());
                    System.out.printf("%s 看不了 v$session（只读账号），跳过程序名检查%n", db.name());
                }
                String me = db.read(QueryKind.REALTIME, "账号", s -> s.list("select user from dual", rs -> rs.getString(1)).get(0));
                System.out.printf("%s 登录账号 %s%n", db.name(), me);

                // 实时表：按矿编码过滤
                Table info = db.tables().fixed(TableCatalog.SENSOR_INFO);
                t0 = System.nanoTime();
                long n = db.read(QueryKind.REALTIME, "实时表行数", s -> s.list(
                        "select count(*) from " + info.name() + " where is_valid = 'Y' and is_new = 'Y'", rs -> rs.getLong(1)).get(0));
                System.out.printf("%s 有效测点 %d，%d 毫秒%n", db.name(), n, (System.nanoTime() - t0) / 1_000_000);
                assertTrue(n > 0);

                // 表不存在：归成 MISSING_TABLE
                DbException missing = assertThrows(DbException.class, () -> db.read(QueryKind.REALTIME, "不存在的表",
                        s -> s.list("select 1 from aqjk_no_such_table", rs -> 1)));
                assertEquals(DbException.Kind.MISSING_TABLE, missing.kind());

                // 到点取消：1 秒限时，查询本身要跑好几秒（两个 1 万行的数列做笛卡尔积计数，不读任何表）
                t0 = System.nanoTime();
                DbException timeout = assertThrows(DbException.class, () -> db.read(QueryKind.REALTIME, "取消测试", s -> s.list(
                        "select count(*) from (select level a from dual connect by level <= 10000), (select level b from dual connect by level <= 10000)",
                        rs -> rs.getLong(1))));
                long ms = (System.nanoTime() - t0) / 1_000_000;
                System.out.printf("%s 取消：%s，%d 毫秒，%s%n", db.name(), timeout.kind(), ms, timeout.getMessage());
                assertEquals(DbException.Kind.TIMEOUT, timeout.kind());
                assertTrue(ms < 4000, "取消用了 " + ms + " 毫秒");

                // 取消之后这个连接还能接着用
                assertEquals(1L, (long) db.read(QueryKind.REALTIME, "取消后", s -> s.list("select 1 from dual", rs -> rs.getLong(1)).get(0)));
                assertFalse(db.health().lastError() == null);
            }
        }
    }

    /**
     * 回归测试（2026-12-14 陕甘库卡死 11 分 39 秒）：连接中途变成半开黑洞（不回包也不发 FIN/RST）时，
     * 即使 setQueryTimeout(1) 先触发了 cancel/sendInterrupt，驱动层 ReadTimeout(3s) 也必须兜底把读操作踢出来，
     * 坏连接被踢掉后网络恢复能立刻用新连接继续查。
     */
    @Test
    void blackholedConnectionStillTimesOutAfterQueryCancel() throws Exception {
        Conn sg = conns().get("sg");
        Matcher m = Pattern.compile("jdbc:oracle:thin:@([^:/]+):(\\d+)([:/].+)").matcher(sg.url());
        assertTrue(m.matches(), "解析不了连接串：" + sg.url());
        String host = m.group(1);
        int port = Integer.parseInt(m.group(2));
        String suffix = m.group(3);

        try (BlackholeProxy proxy = new BlackholeProxy(host, port)) {
            Conn proxied = new Conn(sg.key(), sg.name(),
                    "jdbc:oracle:thin:@127.0.0.1:" + proxy.localPort() + suffix, sg.username(), sg.password(), sg.schema());
            OracleProperties p = new OracleProperties(true, 1, 5, Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(2),
                    Duration.ofSeconds(2), Duration.ofSeconds(3), 3, Duration.ofSeconds(3), 500, 500_000, Duration.ofSeconds(60),
                    Duration.ofSeconds(60), Duration.ofSeconds(2));
            ExecutorService exec = Executors.newSingleThreadExecutor();
            try (OracleDb db = new OracleDb(proxied, p)) {
                assertEquals(1L, (long) db.read(QueryKind.REALTIME, "探通",
                        s -> s.list("select 1 from dual", rs -> rs.getLong(1)).get(0)));

                proxy.freeze();
                long t0 = System.nanoTime();
                Future<DbException> f = exec.submit(() -> assertThrows(DbException.class,
                        () -> db.read(QueryKind.REALTIME, "死连接兜底",
                                s -> s.list("select 1 from dual", rs -> rs.getLong(1)))));
                DbException e = f.get(10, TimeUnit.SECONDS);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                System.out.printf("黑洞死连接兜底：%s，%d 毫秒，%s%n", e.kind(), ms, e.getMessage());
                assertEquals(DbException.Kind.UNAVAILABLE, e.kind());
                assertTrue(ms >= 2000 && ms < 8000, "ReadTimeout 应约 3 秒生效，实际 " + ms + " 毫秒");

                proxy.resumeAndDropFrozen();
                assertEquals(1L, (long) db.read(QueryKind.REALTIME, "恢复",
                        s -> s.list("select 1 from dual", rs -> rs.getLong(1)).get(0)));
            } finally {
                exec.shutdownNow();
            }
        }
    }

    /** 最小本地 TCP 代理：freeze() 后停止转发数据但不关 TCP，用来复现防火墙静默丢包或网卡切换后的半开死连接。 */
    private static final class BlackholeProxy implements AutoCloseable {
        private final ServerSocket server;
        private final AtomicBoolean frozen = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();
        private final ExecutorService threads = Executors.newCachedThreadPool();

        BlackholeProxy(String targetHost, int targetPort) throws IOException {
            this.server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
            threads.submit(() -> {
                while (!closed.get()) {
                    try {
                        Socket client = server.accept();
                        Socket upstream = new Socket(targetHost, targetPort);
                        sockets.add(client);
                        sockets.add(upstream);
                        threads.submit(() -> pipe(client, upstream));
                        threads.submit(() -> pipe(upstream, client));
                    } catch (IOException ignored) {
                        if (closed.get()) break;
                    }
                }
            });
        }

        int localPort() {
            return server.getLocalPort();
        }

        void freeze() {
            frozen.set(true);
        }

        void resumeAndDropFrozen() {
            frozen.set(false);
            for (Socket s : sockets) closeQuietly(s);
            sockets.clear();
        }

        private void pipe(Socket inSock, Socket outSock) {
            byte[] buf = new byte[8192];
            try (InputStream in = inSock.getInputStream(); OutputStream out = outSock.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (frozen.get()) {
                        // 静默吃掉后续字节、保持连接不断开（模拟对端失联）
                        continue;
                    }
                    out.write(buf, 0, n);
                    out.flush();
                }
            } catch (IOException ignored) {
            } finally {
                closeQuietly(inSock);
                closeQuietly(outSock);
            }
        }

        private static void closeQuietly(Socket s) {
            try {
                s.close();
            } catch (IOException ignored) {}
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            server.close();
            for (Socket s : sockets) closeQuietly(s);
            threads.shutdownNow();
        }
    }
}
