import java.io.PrintWriter;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** A7 / 实时值判报警用（12-11）。只读：每 15 秒看一次三个库报警年表的新行，记"库里第一次看到"的库时钟，和报警开始 / 结束时间比，量 YCBJ 入库延迟。用法: NO_PROXY="*" java -cp <ojdbc8> tools/YcbjLatency.java 分钟数 输出.tsv（用解析程序的账号，同 Q.java；第一轮看到的记 already，之后新出现的记 new_open / new_closed，结束了的记 closed；seen_db 是库时钟） */
public class YcbjLatency {
    static final String MD = "/Users/jiangqianli/Documents/xjlw/项目交接-服务器及源码信息.md";
    static final Map<String, String> KEYS = Map.of("xj", "新疆联网（新疆库）", "sg", "新疆联网（陕甘库，主库）", "tg", "托管矿井");
    static final Map<String, String> MINES = Map.of(
        "xj", "'652201028630','652923021494','652923021507','654226009814','654226019550'",
        "sg", "'610301006605','620823009201','620823009202','620823009203'",
        "tg", "'110201801000','141026014453'");

    public static void main(String[] a) throws Exception {
        int minutes = Integer.parseInt(a[0]);
        PrintWriter out = new PrintWriter(Files.newBufferedWriter(Path.of(a[1])), true);
        out.println("db\tseen_db\tevent\tsensor\ttype\tstart\tend\tupdatetime");
        Map<String, Connection> cs = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(Path.of(MD));
        for (String db : List.of("xj", "sg", "tg")) {
            for (String line : lines) if (line.startsWith("| " + KEYS.get(db) + " |")) {
                String[] c = line.trim().replaceAll("^\\||\\|$", "").split("\\|");
                for (int i = 0; i < c.length; i++) c[i] = c[i].trim().replace("`", "");
                DriverManager.setLoginTimeout(15);
                Connection conn = DriverManager.getConnection(c[1], c[3], c[4]);
                conn.setReadOnly(true); conn.setAutoCommit(false);
                cs.put(db, conn);
            }
        }
        Map<String, Map<String, String>> seen = new HashMap<>(); // db -> key -> endtime(或空)
        long stop = System.currentTimeMillis() + minutes * 60_000L;
        boolean first = true;
        while (System.currentTimeMillis() < stop) {
            for (var e : cs.entrySet()) {
                String db = e.getKey();
                Map<String, String> s = seen.computeIfAbsent(db, k -> new HashMap<>());
                try (Statement st = e.getValue().createStatement()) {
                    st.setQueryTimeout(30); st.setFetchSize(500);
                    st.execute("SET TRANSACTION READ ONLY");
                    ResultSet r0 = st.executeQuery("select to_char(sysdate,'yyyy-mm-dd hh24:mi:ss') from dual"); r0.next();
                    String now = r0.getString(1);
                    // 近 30 分钟写过的行（报警表 UPDATETIME 有索引）
                    ResultSet rs = st.executeQuery("select /*+ index(a) */ sensor_code, exception_type, starttime, endtime, updatetime from sensor_alarm_2026 a where updatetime >= to_char(sysdate - 30/1440,'yyyy-mm-dd hh24:mi:ss') and mine_code in (" + MINES.get(db) + ")");
                    while (rs.next()) {
                        String key = rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getString(3);
                        String end = rs.getString(4) == null ? "" : rs.getString(4).trim();
                        String old = s.get(key);
                        String ev = null;
                        if (old == null) ev = first ? "already" : (end.isEmpty() ? "new_open" : "new_closed");
                        else if (old.isEmpty() && !end.isEmpty()) ev = "closed";
                        if (ev != null) out.println(String.join("\t", db, now, ev, rs.getString(1), rs.getString(2), rs.getString(3).trim(), end, rs.getString(5).trim()));
                        s.put(key, end);
                    }
                    e.getValue().rollback();
                } catch (SQLException ex) { out.println(db + "\tERR\t" + ex.getMessage().trim().replace('\n', ' ')); try { e.getValue().rollback(); } catch (SQLException ignore) {} }
            }
            first = false;
            Thread.sleep(15_000);
        }
        for (Connection c : cs.values()) c.close();
        out.close();
    }
}
