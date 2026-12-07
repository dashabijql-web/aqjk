import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.regex.*;

/** 只读查询三个库。用法: java -cp ojdbc8.jar Q.java <xj|sg|tg> "SQL" ... ；账号从项目交接 md 读，连接设为只读。 */
public class Q {
    static final String MD = "/Users/jiangqianli/Documents/xjlw/项目交接-服务器及源码信息.md";
    static final Map<String, String> KEYS = Map.of("xj", "新疆联网（新疆库）", "sg", "新疆联网（陕甘库，主库）", "tg", "托管矿井");

    public static void main(String[] a) throws Exception {
        String[] c = null;
        for (String line : Files.readAllLines(Path.of(MD))) {
            if (line.startsWith("| " + KEYS.get(a[0]) + " |")) {
                String[] cells = line.trim().replaceAll("^\\||\\|$", "").split("\\|");
                c = new String[cells.length];
                for (int i = 0; i < cells.length; i++) c[i] = cells[i].trim().replace("`", "");
            }
        }
        DriverManager.setLoginTimeout(15);
        try (Connection conn = DriverManager.getConnection(c[1], c[3], c[4])) {
            conn.setReadOnly(true);
            conn.setAutoCommit(false);
            try (Statement s = conn.createStatement()) { s.execute("SET TRANSACTION READ ONLY"); }
            for (int i = 1; i < a.length; i++) {
                String sql = a[i];
                System.out.println("--- " + sql.substring(0, Math.min(160, sql.length())));
                try (Statement st = conn.createStatement()) {
                    st.setQueryTimeout(60);
                    st.setMaxRows(400);
                    ResultSet rs = st.executeQuery(sql);
                    ResultSetMetaData md = rs.getMetaData();
                    StringBuilder h = new StringBuilder();
                    for (int j = 1; j <= md.getColumnCount(); j++) h.append(j > 1 ? "\t" : "").append(md.getColumnLabel(j));
                    System.out.println(h);
                    while (rs.next()) {
                        StringBuilder r = new StringBuilder();
                        for (int j = 1; j <= md.getColumnCount(); j++) { String v = rs.getString(j); r.append(j > 1 ? "\t" : "").append(v == null ? "" : v); }
                        System.out.println(r);
                    }
                } catch (SQLException e) { System.out.println("ERR " + e.getMessage().trim()); }
            }
            conn.rollback();
        }
    }
}
