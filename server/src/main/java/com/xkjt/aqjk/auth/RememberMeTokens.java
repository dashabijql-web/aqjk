package com.xkjt.aqjk.auth;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.local.LocalDb;

/** 记住我令牌表（persistent_logins）。一台电脑一条 series。 */
public class RememberMeTokens {

    /** 一条令牌。 */
    public record Token(String series, String username, String token, long lastUsed, String prevToken, Long rotatedAt) {
        @Override
        public String toString() {
            return "Token[series=" + series.substring(0, Math.min(6, series.length())) + "…, username=" + username + "]";
        }
    }

    private final JdbcTemplate jdbc;

    public RememberMeTokens(LocalDb db) {
        this.jdbc = db.jdbc();
    }

    public void create(String series, String username, String token, String ip, long now) {
        jdbc.update("INSERT INTO persistent_logins (series, username, token, last_used, created_at, ip) VALUES (?, ?, ?, ?, ?, ?)",
                series, username, token, now, now, ip);
    }

    public Token get(String series) {
        List<Token> t = jdbc.query("SELECT series, username, token, last_used, prev_token, rotated_at FROM persistent_logins WHERE series = ?",
                (rs, i) -> new Token(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                        UserRepo.longOrNull(rs, "rotated_at")), series);
        return t.isEmpty() ? null : t.get(0);
    }

    /** 换新令牌：旧的留进 prev_token（rotated_at 起 15 秒内还认），last_used 记成现在（= 再续 7 天）。 */
    public void rotate(String series, String newToken, String oldToken, long now) {
        jdbc.update("UPDATE persistent_logins SET token = ?, prev_token = ?, rotated_at = ?, last_used = ? WHERE series = ?",
                newToken, oldToken, now, now, series);
    }

    /** 只删这台电脑的（退出、被挤下线、令牌对不上时）。 */
    public void delete(String series) {
        jdbc.update("DELETE FROM persistent_logins WHERE series = ?", series);
    }

    /** 删这个账号所有电脑的（改密、停用、改范围、踢下线、角色不许用时）。返回删了几条。 */
    public int deleteUser(String username) {
        return jdbc.update("DELETE FROM persistent_logins WHERE username = ?", username);
    }

    public int countUser(String username) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM persistent_logins WHERE username = ?", Integer.class, username);
        return n == null ? 0 : n;
    }

    /** 每天清一次过期的。 */
    public int prune(long now, long validityMs) {
        return jdbc.update("DELETE FROM persistent_logins WHERE last_used < ?", now - validityMs);
    }
}
