import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.regex.*;

/**
 * 看 SQL 的执行计划（A2 起：每条上线的 SQL 先在三个库各看一遍，确认走索引、没有百万行的全表扫）。
 * 用法：java -cp ojdbc8.jar tools/Plan.java <xj|sg|tg|all> "select ..." ...
 *
 * <p>只做 EXPLAIN PLAN，不执行 SQL 本身。EXPLAIN PLAN 要往 PLAN_TABLE 写几行（Oracle 自带的会话级临时表，别的会话看不到），
 * 所以这里不能开只读事务；看完 rollback，什么也不留下。SQL 只许 SELECT / WITH 开头（和后端 SqlGuard 一样）。
 * 绑定变量写成 :b1、:b2（不用给值）；想看具体某个值的计划就直接写字面量。
 * 会标出来的（退出码 2）：大分表（SENSOR_MONITOR_、STATION_MONITOR_、SENSOR_STATISTIC_）的 TABLE ACCESS FULL；
 * 任何估计 100 万行以上的 FULL 操作（INDEX FAST FULL SCAN 一样要把整个索引读一遍，12-10 试 count(*) 时就是它）。
 */
public class Plan {
    static final String MD = "/Users/jiangqianli/Documents/xjlw/项目交接-服务器及源码信息.md";
    static final Map<String, String> KEYS = new LinkedHashMap<>();
    static {
        KEYS.put("xj", "新疆联网（新疆库）");
        KEYS.put("sg", "新疆联网（陕甘库，主库）");
        KEYS.put("tg", "托管矿井");
    }
    static final Pattern BIG_FULL = Pattern.compile("TABLE ACCESS FULL\\s*\\|\\s*(SENSOR_MONITOR_|STATION_MONITOR_|SENSOR_STATISTIC_)\\w*");
    /** 计划表格的一行：| Id | Operation | Name | Rows | */
    static final Pattern ROW = Pattern.compile("^\\|[^|]*\\|([^|]*)\\|[^|]*\\|\\s*([0-9]+)([KMG]?)\\s*\\|");

    static boolean flagged(String line) {
        if (BIG_FULL.matcher(line).find()) return true;
        Matcher m = ROW.matcher(line);
        if (!m.find() || !m.group(1).contains("FULL")) return false;
        long n = Long.parseLong(m.group(2)) * switch (m.group(3)) { case "K" -> 1_000L; case "M" -> 1_000_000L; case "G" -> 1_000_000_000L; default -> 1L; };
        return n >= 1_000_000;
    }

    public static void main(String[] a) throws Exception {
        List<String> dbs = a[0].equals("all") ? new ArrayList<>(KEYS.keySet()) : List.of(a[0]);
        int warn = 0;
        for (String db : dbs) {
            String[] c = creds(db);
            DriverManager.setLoginTimeout(15);
            try (Connection conn = DriverManager.getConnection(c[1], c[3], c[4])) {
                conn.setAutoCommit(false);
                for (int i = 1; i < a.length; i++) {
                    String sql = a[i].trim();
                    String low = sql.replaceAll("^(\\s|/\\*.*?\\*/|--[^\\n]*\\n)+", "").toLowerCase(Locale.ROOT);
                    if (!(low.startsWith("select") || low.startsWith("with")) || sql.contains(";"))
                        throw new IllegalArgumentException("只看 SELECT / WITH：" + sql);
                    System.out.println("=== " + db + " --- " + sql.replaceAll("\\s+", " ").substring(0, Math.min(160, sql.replaceAll("\\s+", " ").length())));
                    try (Statement st = conn.createStatement()) {
                        st.setQueryTimeout(30);
                        st.execute("EXPLAIN PLAN SET STATEMENT_ID = 'aqjk' FOR " + sql);
                        try (ResultSet rs = st.executeQuery(
                                "select plan_table_output from table(dbms_xplan.display('PLAN_TABLE', 'aqjk', 'BASIC +ROWS +PREDICATE'))")) {
                            while (rs.next()) {
                                String line = rs.getString(1);
                                System.out.println(line);
                                if (flagged(line)) {
                                    System.out.println("    ^^^^ 注意：大分表全表扫，或估计 100 万行以上的整表 / 整索引扫描");
                                    warn++;
                                }
                            }
                        }
                    } catch (SQLException e) {
                        System.out.println("ERR " + e.getMessage().trim());
                        warn++;
                    } finally {
                        conn.rollback();
                    }
                }
            }
        }
        if (warn > 0) {
            System.out.println("\n共 " + warn + " 处要看（大分表全表扫、百万行以上整扫，或出错）");
            System.exit(2);
        }
    }

    static String[] creds(String db) throws Exception {
        String key = KEYS.get(db);
        if (key == null) throw new IllegalArgumentException("库只有 xj / sg / tg / all：" + db);
        for (String line : Files.readAllLines(Path.of(MD))) {
            if (line.startsWith("| " + key + " |")) {
                String[] cells = line.trim().replaceAll("^\\||\\|$", "").split("\\|");
                String[] c = new String[cells.length];
                for (int i = 0; i < cells.length; i++) c[i] = cells[i].trim().replace("`", "");
                return c;
            }
        }
        throw new IllegalStateException("交接 md 里找不到" + key);
    }
}
