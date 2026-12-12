package com.xkjt.aqjk.oracle;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/**
 * 借到的一个只读连接（{@link OracleDb#read} 里传给回调）。每条查询都设好限时、每次取多少行、最多多少行；
 * 参数只收字符串和整数——时间列是 CHAR(19)，一律传同格式字符串（{@link DbTime#fmt}）。
 */
public final class ReadSession {

    @FunctionalInterface
    public interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    @FunctionalInterface
    public interface RowCallback {
        void row(ResultSet rs) throws SQLException;
    }

    private final String db;
    private final Connection conn;
    private final int timeoutSeconds;
    private final int fetchSize;
    private final int maxRows;
    private final QueryTimings timings;
    private final String label;

    ReadSession(String db, Connection conn, int timeoutSeconds, int fetchSize, int maxRows, QueryTimings timings, String label) {
        this.db = db;
        this.conn = conn;
        this.timeoutSeconds = timeoutSeconds;
        this.fetchSize = fetchSize;
        this.maxRows = maxRows;
        this.timings = timings;
        this.label = label;
    }

    /**
     * 同一个连接、同一个只读事务，换一个单条查询限时（秒）。实时一轮里报警增量用增量那一档的限时（第十一轮 #1：
     * 增量偶尔取得多时不至于撞上实时表的 3 秒限时、把整轮拖垮）。
     */
    public ReadSession withTimeout(int seconds) {
        return new ReadSession(db, conn, Math.max(1, seconds), fetchSize, maxRows, timings, label);
    }

    /** 区分同一事务内不同查询，传固定业务名，不能传查询参数。 */
    public ReadSession named(String name) {
        return new ReadSession(db, conn, timeoutSeconds, fetchSize, maxRows, timings, name);
    }

    /** 查出所有行，每行用 mapper 转成一个对象。 */
    public <T> List<T> list(String sql, RowMapper<T> mapper, Object... params) throws SQLException {
        List<T> out = new ArrayList<>();
        each(sql, rs -> out.add(mapper.map(rs)), params);
        return out;
    }

    /** 逐行回调（行很多时不用先攒成列表）。 */
    public void each(String sql, RowCallback cb, Object... params) throws SQLException {
        SqlGuard.check(sql);
        long start = System.nanoTime();
        boolean failed = true;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setQueryTimeout(timeoutSeconds);
            ps.setFetchSize(fetchSize);
            ps.setMaxRows(maxRows + 1); // 多取一行，好知道是不是超了
            bind(ps, params);
            int n = 0;
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (++n > maxRows)
                        throw new DbException(db, DbException.Kind.SQL, "查询结果超过 " + maxRows + " 行，多半是漏了条件");
                    cb.row(rs);
                }
            }
            failed = false;
        } catch (SQLException e) {
            failed = true;
            throw e;
        } finally {
            timings.record(label, (System.nanoTime() - start) / 1000, failed);
        }
    }

    private static void bind(PreparedStatement ps, Object[] params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            Object p = params[i];
            if (p == null) ps.setNull(i + 1, Types.VARCHAR);
            else if (p instanceof String s) ps.setString(i + 1, s);
            else if (p instanceof Integer || p instanceof Long) ps.setLong(i + 1, ((Number) p).longValue());
            else throw new IllegalArgumentException("参数只收字符串和整数（时间用 DbTime.fmt 转成字符串）：第 " + (i + 1) + " 个是 "
                    + p.getClass().getSimpleName());
        }
    }
}
