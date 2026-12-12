package com.xkjt.aqjk.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.local.LocalDb;

/**
 * 记住我令牌表（persistent_logins）。一台电脑一条 series。
 * <b>库里只存令牌的 SHA-256</b>（第十轮 2-4）：库文件、每日备份被人拿走也拼不出能用的 Cookie。
 * 令牌是 16 字节随机数，不用加盐、不用慢哈希。
 */
public class RememberMeTokens {

    /** 一条令牌（tokenHash / prevTokenHash 是哈希，不是令牌本身）。 */
    public record Token(String series, String username, String tokenHash, long lastUsed, String prevTokenHash, Long rotatedAt) {
        @Override
        public String toString() {
            return "Token[series=" + series.substring(0, Math.min(6, series.length())) + "…, username=" + username + "]";
        }
    }

    private final JdbcTemplate jdbc;

    public RememberMeTokens(LocalDb db) {
        this.jdbc = db.jdbc();
    }

    /** 令牌的 SHA-256（Base64）。 */
    public static String hash(String token) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 浏览器给的令牌和库里的哈希对不对得上（常量时间比较）。 */
    public static boolean matches(String presented, String storedHash) {
        if (presented == null || storedHash == null) return false;
        return MessageDigest.isEqual(hash(presented).getBytes(StandardCharsets.UTF_8), storedHash.getBytes(StandardCharsets.UTF_8));
    }

    public void create(String series, String username, String token, String ip, long now) {
        jdbc.update("INSERT INTO persistent_logins (series, username, token, last_used, created_at, ip) VALUES (?, ?, ?, ?, ?, ?)",
                series, username, hash(token), now, now, ip);
    }

    public Token get(String series) {
        List<Token> t = jdbc.query("SELECT series, username, token, last_used, prev_token, rotated_at FROM persistent_logins WHERE series = ?",
                (rs, i) -> new Token(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                        UserRepo.longOrNull(rs, "rotated_at")), series);
        return t.isEmpty() ? null : t.get(0);
    }

    /**
     * 换新令牌：只有库里还是 oldTokenHash 时才换（条件更新，并发时不会两个请求各换一个、互相盖掉，第十轮 2-1）。
     * 旧的留进 prev_token（rotated_at 起 15 秒内还认），last_used 记成现在（= 再续 7 天）。返回换成没有。
     */
    public boolean rotate(String series, String newToken, String oldTokenHash, long now) {
        return jdbc.update("UPDATE persistent_logins SET token = ?, prev_token = ?, rotated_at = ?, last_used = ? WHERE series = ? AND token = ?",
                hash(newToken), oldTokenHash, now, now, series, oldTokenHash) == 1;
    }

    /** 只删这台电脑的（退出、被挤下线、令牌对不上、重新登录时）。 */
    public void delete(String series) {
        jdbc.update("DELETE FROM persistent_logins WHERE series = ?", series);
    }

    /** 名额上限下调时可能同时释放多处，SQLite 单条删除保持原子性。 */
    void deleteDevices(List<String> devices) {
        if (devices.isEmpty()) return;
        String marks = String.join(",", java.util.Collections.nCopies(devices.size(), "?"));
        jdbc.update("DELETE FROM persistent_logins WHERE series IN (" + marks + ")", devices.toArray());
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
