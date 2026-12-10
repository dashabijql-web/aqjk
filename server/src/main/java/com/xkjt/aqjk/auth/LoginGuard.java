package com.xkjt.aqjk.auth;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.auth.AuditLog.Level;
import com.xkjt.aqjk.local.LocalDb;

/**
 * 输错锁定（第八轮第 5 题）：
 * <ul>
 * <li>按"账号 + IP"连续输错 lockTries（5）次，锁这一组 lockMinutes（15）分钟——某人在自己电脑上输错，锁不到领导电脑</li>
 * <li>同一账号 lockMinutes 分钟内在所有电脑上合计输错 globalLockTries（20）次，整个账号锁 15 分钟，记高危审计</li>
 * </ul>
 * 账号不存在也照样计数、照样锁（提示和存在的账号完全一样，猜不出哪些账号存在）。存在 SQLite 里，重启后照样锁着。
 */
public class LoginGuard {

    private static final String ALL_IPS = "*";

    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final int tries;
    private final long lockMs;
    private final int globalTries;

    public LoginGuard(LocalDb db, AuditLog audit, AuthProperties p) {
        this.jdbc = db.jdbc();
        this.audit = audit;
        this.tries = p.lockTries();
        this.lockMs = p.lockMinutes() * 60_000L;
        this.globalTries = p.globalLockTries();
    }

    public int tries() { return tries; }

    /** 还锁着的话，返回还要等多少秒；没锁返回 0。 */
    public long lockedSeconds(String username, String ip, long now) {
        List<Long> until = jdbc.queryForList(
                "SELECT locked_until FROM sys_login_lock WHERE username = ? AND ip IN (?, ?)", Long.class, username, ip, ALL_IPS);
        long max = until.stream().mapToLong(Long::longValue).max().orElse(0);
        return max > now ? (max - now + 999) / 1000 : 0;
    }

    /** 输错了一次。返回这台电脑上还能再试几次（0 = 刚锁上）。 */
    public int onFailure(String username, String ip, long now) {
        jdbc.update("INSERT INTO sys_login_attempt (username, ip, at, ok) VALUES (?, ?, ?, 0)", username, ip, now);
        jdbc.update("""
                INSERT INTO sys_login_lock (username, ip, fails, locked_until) VALUES (?, ?, 1, 0)
                ON CONFLICT (username, ip) DO UPDATE SET fails = fails + 1""", username, ip);
        Integer fails = jdbc.queryForObject("SELECT fails FROM sys_login_lock WHERE username = ? AND ip = ?", Integer.class, username, ip);
        int left = tries - (fails == null ? 0 : fails);
        if (left <= 0) {
            jdbc.update("UPDATE sys_login_lock SET fails = 0, locked_until = ? WHERE username = ? AND ip = ?", now + lockMs, username, ip);
            audit.web("LOGIN_LOCKED", Level.WARN, username, ip, null, "连续输错 " + tries + " 次，这台电脑锁定 " + lockMs / 60_000 + " 分钟");
            left = 0;
        }
        Integer recent = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_login_attempt WHERE username = ? AND ok = 0 AND at > ?", Integer.class, username, now - lockMs);
        if (recent != null && recent >= globalTries && lockedSecondsAll(username, now) == 0) {
            jdbc.update("""
                    INSERT INTO sys_login_lock (username, ip, fails, locked_until) VALUES (?, ?, 0, ?)
                    ON CONFLICT (username, ip) DO UPDATE SET locked_until = excluded.locked_until""", username, ALL_IPS, now + lockMs);
            audit.web("ACCOUNT_LOCKED", Level.HIGH, username, ip, null,
                    lockMs / 60_000 + " 分钟内各处合计输错 " + recent + " 次，整个账号锁定 " + lockMs / 60_000 + " 分钟");
        }
        return left;
    }

    private long lockedSecondsAll(String username, long now) {
        List<Long> until = jdbc.queryForList("SELECT locked_until FROM sys_login_lock WHERE username = ? AND ip = ?", Long.class, username, ALL_IPS);
        return until.isEmpty() || until.get(0) <= now ? 0 : 1;
    }

    /** 登录成功：这台电脑的计数清零（整个账号的锁不动）。 */
    public void onSuccess(String username, String ip, long now) {
        jdbc.update("INSERT INTO sys_login_attempt (username, ip, at, ok) VALUES (?, ?, ?, 1)", username, ip, now);
        jdbc.update("DELETE FROM sys_login_lock WHERE username = ? AND ip = ?", username, ip);
    }

    /** 管理员解锁（命令行 user unlock）：这个账号所有电脑上的锁和计数都清掉。返回清了几条。 */
    public int unlock(String username) {
        return jdbc.update("DELETE FROM sys_login_lock WHERE username = ?", username);
    }

    /** 每天清一次：2 天前的登录尝试、早就过期的锁。 */
    public int prune(long now) {
        int a = jdbc.update("DELETE FROM sys_login_attempt WHERE at < ?", now - 2 * 86_400_000L);
        int b = jdbc.update("DELETE FROM sys_login_lock WHERE locked_until < ? AND fails = 0", now);
        return a + b;
    }
}
