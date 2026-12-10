package com.xkjt.aqjk.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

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
}
