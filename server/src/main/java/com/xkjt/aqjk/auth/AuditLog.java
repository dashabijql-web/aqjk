package com.xkjt.aqjk.auth;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.local.LocalDb;

/**
 * 安全审计（sys_audit_log，只能追加）。记：登录成功 / 失败及原因、锁定、记住我续登录、退出、超时、被挤下线、
 * 账号和权限变更（命令行）、越权 403、导出（以后）。不记 10 秒一次的正常轮询。
 * 写审计失败不能拖垮登录：出错只记日志。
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
                    System.currentTimeMillis(), event, level.name(), username, ip, uri,
                    detail == null ? "" : cut(detail, 1000), actor == null ? "WEB" : actor);
        } catch (RuntimeException e) {
            log.error("写审计失败：{} {} {}", event, username, detail, e);
        }
        if (level != Level.INFO) log.warn("审计 {} {} 用户={} IP={} {}", level, event, username, ip, detail);
    }

    /** 网页上发生的事。 */
    public void web(String event, Level level, String username, String ip, String uri, String detail) {
        log(event, level, username, ip, uri, detail, "WEB");
    }

    public List<Entry> recent(int limit) {
        return jdbc.query("SELECT id, at, event, level, username, ip, uri, detail, actor FROM sys_audit_log ORDER BY id DESC LIMIT ?",
                (rs, i) -> new Entry(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9)), limit);
    }

    private static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n);
    }
}
