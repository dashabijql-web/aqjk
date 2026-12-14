package com.xkjt.aqjk.oracle;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;

/**
 * 查 Oracle 出的错，统一成这一种（不往外抛 SQLException）。{@link #kind()} 决定页面怎么提示：
 * BUSY 是排队满了（不算库的毛病），其余都记进这个库的状态（A5 用来标"连接中断"）。
 */
public class DbException extends RuntimeException {

    public enum Kind {
        /** 在线查询排队超过 3 秒 */
        BUSY,
        /** 单条查询超时（ORA-01013 / 驱动的 SQLTimeoutException） */
        TIMEOUT,
        /** 连不上、网络断了、池里等不到连接、表名单还没载入 */
        UNAVAILABLE,
        /** ORA-00942 表不存在（会触发重新查表名单） */
        MISSING_TABLE,
        /** 其余 SQL 错误（多半是代码问题） */
        SQL
    }

    private final String db;
    private final Kind kind;

    public DbException(String db, Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.db = db;
        this.kind = kind;
    }

    public DbException(String db, Kind kind, String message) {
        this(db, kind, message, null);
    }

    /** SQLException 分成哪种（ORA-00942 往里层原因里也找）。OracleDb 和直接拿会话查的（OracleSource 的报警增量）共用这一份。 */
    public static Kind kindOf(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause())
            if (t instanceof SQLException s && s.getErrorCode() == 942) return Kind.MISSING_TABLE;
        if (e instanceof SQLTimeoutException || e.getErrorCode() == 1013) return Kind.TIMEOUT;
        String state = e.getSQLState();
        int code = e.getErrorCode();
        if (e instanceof SQLTransientConnectionException
                || (state != null && state.startsWith("08"))
                || code == 17002 || code == 17008 || code == 17410 || code == 12151 || code == 3113 || code == 3114)
            return Kind.UNAVAILABLE;
        return Kind.SQL;
    }

    /** 错误信息压成一行 */
    public static String oneLine(SQLException e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return m.replaceAll("\\s+", " ").trim();
    }

    /** 库的键：xj / sg / tg。 */
    public String db() {
        return db;
    }

    public Kind kind() {
        return kind;
    }
}
