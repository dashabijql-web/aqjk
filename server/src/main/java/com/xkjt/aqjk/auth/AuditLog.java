package com.xkjt.aqjk.auth;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.local.LocalDb;

/**
 * 安全审计（sys_audit_log，只能追加）。记：登录成功 / 失败及原因、锁定、记住我续登录、退出、超时、被挤下线、
 * 账号和权限变更（命令行）、越权 403、导出（以后）。不记 10 秒一次的正常轮询。
 * 写审计失败不能拖垮登录：出错只记日志。账号名、地址这些从请求来的字段按长度截断（第十轮 4-3、P1-9：超长请求不能撑大审计表）。
 */
public class AuditLog {

    private static final Logger log = LoggerFactory.getLogger(AuditLog.class);

    public enum Level { INFO, WARN, HIGH }

    /** 一条审计（命令行 audit 用）。 */
    public record Entry(long id, long at, String event, String level, String username, String ip, String uri,
                        String detail, String actor) {}

    private final JdbcTemplate jdbc;

    public AuditLog(LocalDb db) {
        this.jdbc = db.jdbc();
    }

    public void log(String event, Level level, String username, String ip, String uri, String detail, String actor) {
        try {
            jdbc.update("INSERT INTO sys_audit_log (at, event, level, username, ip, uri, detail, actor) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    System.currentTimeMillis(), event, level.name(), cut(username, 64), cut(ip, 64), cut(uri, 500),
                    detail == null ? "" : cut(detail, 1000), actor == null ? "WEB" : cut(actor, 120));
        } catch (RuntimeException e) {
            log.error("写审计失败：{} {} {}", event, username, detail, e);
        }
        if (level != Level.INFO) log.warn("审计 {} {} 用户={} IP={} {}", level, event, cut(username, 64), ip, cut(detail, 1000));
    }

    /** 网页上发生的事。 */
    public void web(String event, Level level, String username, String ip, String uri, String detail) {
        log(event, level, username, ip, uri, detail, "WEB");
    }

    public List<Entry> recent(int limit) {
        return query(limit, null, null, null);
    }

    /**
     * 最近的若干条，可按事件、级别、账号筛（命令行 audit 用：大屏挂机每 30 分钟记两条超时 / 续登录，不筛会把要看的淹掉）。
     * 参数为 null 表示不筛；level 给 WARN 时含 WARN 和 HIGH。
     */
    public List<Entry> query(int limit, String event, Level level, String username) {
        StringBuilder sql = new StringBuilder("SELECT id, at, event, level, username, ip, uri, detail, actor FROM sys_audit_log WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (event != null) {
            sql.append(" AND event = ?");
            args.add(event);
        }
        if (level == Level.WARN) sql.append(" AND level IN ('WARN', 'HIGH')");
        else if (level == Level.HIGH) sql.append(" AND level = 'HIGH'");
        if (username != null) {
            sql.append(" AND username = ?");
            args.add(username);
        }
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, i) -> new Entry(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9)), args.toArray());
    }

    private static String cut(String s, int n) {
        return s == null || s.length() <= n ? s : s.substring(0, n);
    }
}
