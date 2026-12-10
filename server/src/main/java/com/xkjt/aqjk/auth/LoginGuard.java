package com.xkjt.aqjk.auth;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.auth.AuditLog.Level;
import com.xkjt.aqjk.local.LocalDb;

/**
 * 输错锁定（第八轮第 5 题，第十轮第 4 题改）：
 * <ul>
 * <li>按"账号 + IP"连续输错 lockTries（5）次，锁这一组 lockMinutes（15）分钟——某人在自己电脑上输错，锁不到领导电脑。
 *     没到 5 次的零散计数，lockMinutes 分钟没再错就从头算</li>
 * <li><b>个人账号</b>（和不存在的账号）：同一账号 lockMinutes 分钟内在所有电脑上合计输错 globalLockTries（20）次，
 *     整个账号锁 15 分钟，记高危审计。<b>通用账号不加这一层</b>（用户 12-10 定：xkjt 是 14 位随机密码，靠猜猜不中，
 *     整锁只会被人拿来把领导锁在外面），只按"账号 + IP"锁</li>
 * <li>同一账号同一台电脑的请求<b>排队</b>（{@link #serialized}）：先查锁 → 比密码 → 计数一气做完，
 *     同时发 20 个请求也只能一个一个试，绕不过 5 次（第十轮 4-1）</li>
 * </ul>
 * 账号不存在也照样计数、照样锁（提示和存在的账号完全一样，猜不出哪些账号存在）。存在 SQLite 里，重启后照样锁着。
 */
public class LoginGuard {

    private static final String ALL_IPS = "*";

    private final LocalDb db;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final int tries;
    private final long lockMs;
    private final int globalTries;
    /** 按"账号|IP"取锁（256 把轮流用：数量有上限，不会被换着账号名喷撑大内存）。 */
    private final ReentrantLock[] stripes = new ReentrantLock[256];

    public LoginGuard(LocalDb db, AuditLog audit, AuthProperties p) {
        this.db = db;
        this.jdbc = db.jdbc();
        this.audit = audit;
        this.tries = p.lockTries();
        this.lockMs = p.lockMinutes() * 60_000L;
        this.globalTries = p.globalLockTries();
        for (int i = 0; i < stripes.length; i++) stripes[i] = new ReentrantLock();
    }

    public int tries() { return tries; }

    /** 同一账号同一台电脑的登录、改密请求排队做（查锁、比密码、计数都放在 body 里）。 */
    public <T> T serialized(String username, String ip, Supplier<T> body) {
        ReentrantLock l = stripes[Math.floorMod((username + "|" + ip).hashCode(), stripes.length)];
        l.lock();
        try {
            return body.get();
        } finally {
            l.unlock();
        }
    }

    /** 还锁着的话，返回还要等多少秒；没锁返回 0。 */
    public long lockedSeconds(String username, String ip, long now) {
        List<Long> until = jdbc.queryForList(
                "SELECT locked_until FROM sys_login_lock WHERE username = ? AND ip IN (?, ?)", Long.class, username, ip, ALL_IPS);
        long max = until.stream().mapToLong(Long::longValue).max().orElse(0);
        return max > now ? (max - now + 999) / 1000 : 0;
    }

    /**
     * 输错了一次（一个事务里做完）。返回这台电脑上还能再试几次（0 = 刚锁上）。
     *
     * @param wholeAccount 要不要算"整个账号"那一层：个人账号和不存在的账号 true，通用账号 false
     */
    public int onFailure(String username, String ip, long now, boolean wholeAccount) {
        Integer r = db.tx().execute(s -> {
            jdbc.update("INSERT INTO sys_login_attempt (username, ip, at, ok) VALUES (?, ?, ?, 0)", username, ip, now);
            // 上次输错已经是 lockMinutes 分钟以前：从 1 重新算
            jdbc.update("""
                    INSERT INTO sys_login_lock (username, ip, fails, locked_until, updated_at) VALUES (?, ?, 1, 0, ?)
                    ON CONFLICT (username, ip) DO UPDATE SET
                      fails = CASE WHEN updated_at < ? THEN 1 ELSE fails + 1 END, updated_at = excluded.updated_at""",
                    username, ip, now, now - lockMs);
            Integer fails = jdbc.queryForObject("SELECT fails FROM sys_login_lock WHERE username = ? AND ip = ?", Integer.class, username, ip);
            int left = tries - (fails == null ? 0 : fails);
            if (left <= 0) {
                jdbc.update("UPDATE sys_login_lock SET fails = 0, locked_until = ? WHERE username = ? AND ip = ?", now + lockMs, username, ip);
                audit.web("LOGIN_LOCKED", Level.WARN, username, ip, null, "连续输错 " + tries + " 次，这台电脑锁定 " + lockMs / 60_000 + " 分钟");
                left = 0;
            }
            if (wholeAccount) {
                Integer recent = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM sys_login_attempt WHERE username = ? AND ok = 0 AND at > ?", Integer.class, username, now - lockMs);
                if (recent != null && recent >= globalTries && !lockedAll(username, now)) {
                    jdbc.update("""
                            INSERT INTO sys_login_lock (username, ip, fails, locked_until, updated_at) VALUES (?, ?, 0, ?, ?)
                            ON CONFLICT (username, ip) DO UPDATE SET locked_until = excluded.locked_until, updated_at = excluded.updated_at""",
                            username, ALL_IPS, now + lockMs, now);
                    audit.web("ACCOUNT_LOCKED", Level.HIGH, username, ip, null,
                            lockMs / 60_000 + " 分钟内各处合计输错 " + recent + " 次，整个账号锁定 " + lockMs / 60_000 + " 分钟");
                }
            }
            return left;
        });
        return r == null ? 0 : r;
    }

    private boolean lockedAll(String username, long now) {
        List<Long> until = jdbc.queryForList("SELECT locked_until FROM sys_login_lock WHERE username = ? AND ip = ?", Long.class, username, ALL_IPS);
        return !until.isEmpty() && until.get(0) > now;
    }

    /** 密码对了：这台电脑的计数清零（整个账号的锁不动）。 */
    public void onSuccess(String username, String ip, long now) {
        db.tx().executeWithoutResult(s -> {
            jdbc.update("INSERT INTO sys_login_attempt (username, ip, at, ok) VALUES (?, ?, ?, 1)", username, ip, now);
            jdbc.update("DELETE FROM sys_login_lock WHERE username = ? AND ip = ?", username, ip);
        });
    }

    /**
     * 管理员解锁（命令行 user unlock）：这个账号所有电脑上的锁和计数清掉，最近输错的记录也清掉——
     * 不清的话"整个账号"那一层按近 15 分钟的输错条数算，解锁后再错 1 次又锁上（第十轮 4-2）。返回清了几把锁。
     */
    public int unlock(String username) {
        Integer n = db.tx().execute(s -> {
            int locks = jdbc.update("DELETE FROM sys_login_lock WHERE username = ?", username);
            jdbc.update("DELETE FROM sys_login_attempt WHERE username = ? AND ok = 0", username);
            return locks;
        });
        return n == null ? 0 : n;
    }

    /** 每天清一次：2 天前的登录尝试；过期的锁和 15 分钟没再错的零散计数。 */
    public int prune(long now) {
        int a = jdbc.update("DELETE FROM sys_login_attempt WHERE at < ?", now - 2 * 86_400_000L);
        int b = jdbc.update("DELETE FROM sys_login_lock WHERE locked_until < ? AND (fails = 0 OR updated_at < ?)", now, now - lockMs);
        return a + b;
    }
}
