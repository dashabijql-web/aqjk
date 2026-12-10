package com.xkjt.aqjk.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.local.LocalDb;

/**
 * 账号表（sys_user、sys_user_mine）的读写。服务和命令行共用。
 * 本机 SQLite 只有一个连接：先查账号、再查矿，分两步，不在回调里嵌套查。
 * 凡是改了密码、范围、启停的，token_version 都 +1（已登录的会话 10 秒内失效）。
 */
public class UserRepo {

    private final LocalDb db;
    private final JdbcTemplate jdbc;

    public UserRepo(LocalDb db) {
        this.db = db;
        this.jdbc = db.jdbc();
    }

    /** 账号名统一：去空格、转小写。 */
    public static String normalize(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    private static final String COLS = """
            id, username, display_name, department, password_hash, prev_pwd_hashes, role, scope_type, max_sessions,
            allow_self_pwd, enabled, must_change_pwd, pwd_changed_at, token_version, expires_at, last_login_at,
            last_login_ip, remark, created_at""";

    private record Row(UserAccount a) {}

    private static Row map(ResultSet rs, int i) throws SQLException {
        return new Row(new UserAccount(
                rs.getLong("id"), rs.getString("username"), rs.getString("display_name"), rs.getString("department"),
                rs.getString("password_hash"), rs.getString("prev_pwd_hashes"), Role.valueOf(rs.getString("role")),
                "ALL".equals(rs.getString("scope_type")), Set.of(), rs.getInt("max_sessions"),
                rs.getInt("allow_self_pwd") == 1, rs.getInt("enabled") == 1, rs.getInt("must_change_pwd") == 1,
                rs.getLong("pwd_changed_at"), rs.getLong("token_version"), longOrNull(rs, "expires_at"),
                longOrNull(rs, "last_login_at"), rs.getString("last_login_ip"), rs.getString("remark"),
                rs.getLong("created_at")));
    }

    private UserAccount withMines(UserAccount a) {
        if (a == null) return null;
        Set<String> mines = new TreeSet<>(jdbc.queryForList(
                "SELECT mine_code FROM sys_user_mine WHERE user_id = ?", String.class, a.id()));
        return new UserAccount(a.id(), a.username(), a.displayName(), a.department(), a.passwordHash(), a.prevPwdHashes(),
                a.role(), a.allMines(), Set.copyOf(mines), a.maxSessions(), a.allowSelfPwd(), a.enabled(),
                a.mustChangePwd(), a.pwdChangedAt(), a.tokenVersion(), a.expiresAt(), a.lastLoginAt(), a.lastLoginIp(),
                a.remark(), a.createdAt());
    }

    /** 按账号名找（不分大小写）；没有返回 null。 */
    public UserAccount find(String username) {
        List<Row> rows = jdbc.query("SELECT " + COLS + " FROM sys_user WHERE username = ?", UserRepo::map, normalize(username));
        return rows.isEmpty() ? null : withMines(rows.get(0).a());
    }

    public UserAccount findById(long id) {
        List<Row> rows = jdbc.query("SELECT " + COLS + " FROM sys_user WHERE id = ?", UserRepo::map, id);
        return rows.isEmpty() ? null : withMines(rows.get(0).a());
    }

    public List<UserAccount> list() {
        List<Row> rows = jdbc.query("SELECT " + COLS + " FROM sys_user ORDER BY id", UserRepo::map);
        Map<Long, Set<String>> mines = jdbc.query("SELECT user_id, mine_code FROM sys_user_mine ORDER BY mine_code",
                (rs, i) -> Map.entry(rs.getLong(1), rs.getString(2))).stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toCollection(TreeSet::new))));
        List<UserAccount> out = new ArrayList<>();
        for (Row r : rows) {
            UserAccount a = r.a();
            out.add(new UserAccount(a.id(), a.username(), a.displayName(), a.department(), a.passwordHash(),
                    a.prevPwdHashes(), a.role(), a.allMines(), Set.copyOf(mines.getOrDefault(a.id(), new TreeSet<>())),
                    a.maxSessions(), a.allowSelfPwd(), a.enabled(), a.mustChangePwd(), a.pwdChangedAt(),
                    a.tokenVersion(), a.expiresAt(), a.lastLoginAt(), a.lastLoginIp(), a.remark(), a.createdAt()));
        }
        return out;
    }

    public int count() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user", Integer.class);
        return n == null ? 0 : n;
    }

    /** 账号状态检查用（每个账号 10 秒查一次）：启用没有、token_version 变没变、到期没有。账号没了返回 null。 */
    public record Status(boolean enabled, long tokenVersion, Long expiresAt) {}

    public Status status(long id) {
        List<Status> s = jdbc.query("SELECT enabled, token_version, expires_at FROM sys_user WHERE id = ?",
                (rs, i) -> new Status(rs.getInt(1) == 1, rs.getLong(2), longOrNull(rs, "expires_at")), id);
        return s.isEmpty() ? null : s.get(0);
    }

    /** 新建账号的参数。mines 只在 allMines = false 时有用。 */
    public record NewUser(String username, String displayName, String department, String passwordHash, Role role,
                          boolean allMines, Collection<String> mines, int maxSessions, boolean allowSelfPwd,
                          boolean mustChangePwd, String remark) {}

    /** 建账号（连同能看的矿，一个事务）。返回新 id。 */
    public long create(NewUser u, String createdBy, long now) {
        return db.tx().execute(s -> {
            jdbc.update("""
                    INSERT INTO sys_user (username, display_name, department, password_hash, role, scope_type, max_sessions,
                      allow_self_pwd, enabled, must_change_pwd, pwd_changed_at, remark, created_at, updated_at, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?)""",
                    normalize(u.username()), nz(u.displayName()), nz(u.department()), u.passwordHash(), u.role().name(),
                    u.allMines() ? "ALL" : "MINES", u.maxSessions(), u.allowSelfPwd() ? 1 : 0, u.mustChangePwd() ? 1 : 0,
                    now, nz(u.remark()), now, now, createdBy);
            Long id = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
            if (!u.allMines()) insertMines(id, u.mines());
            return id;
        });
    }

    private void insertMines(long userId, Collection<String> mines) {
        for (String m : new LinkedHashSet<>(mines == null ? List.of() : mines))
            jdbc.update("INSERT INTO sys_user_mine (user_id, mine_code) VALUES (?, ?)", userId, m);
    }

    /** 改能看的矿。 */
    public void setScope(long id, boolean allMines, Collection<String> mines, long now) {
        db.tx().executeWithoutResult(s -> {
            jdbc.update("UPDATE sys_user SET scope_type = ?, token_version = token_version + 1, updated_at = ? WHERE id = ?",
                    allMines ? "ALL" : "MINES", now, id);
            jdbc.update("DELETE FROM sys_user_mine WHERE user_id = ?", id);
            if (!allMines) insertMines(id, mines);
        });
    }

    /**
     * 换密码：旧哈希挪进历史（只留最近 keep 个），pwd_changed_at 记成现在。
     * mustChange = true 是管理员重置（个人账号下次登录要自己改）；本人改密时传 false。
     */
    public void setPassword(long id, String newHash, boolean mustChange, int keep, long now) {
        UserAccount a = findById(id);
        if (a == null) throw new IllegalArgumentException("账号不存在：" + id);
        List<String> hist = new ArrayList<>();
        hist.add(a.passwordHash());
        hist.addAll(history(a));
        String prev = hist.stream().limit(Math.max(0, keep)).collect(Collectors.joining("\n"));
        jdbc.update("""
                UPDATE sys_user SET password_hash = ?, prev_pwd_hashes = ?, must_change_pwd = ?, pwd_changed_at = ?,
                  token_version = token_version + 1, updated_at = ? WHERE id = ?""",
                newHash, prev, mustChange ? 1 : 0, now, now, id);
    }

    /** 最近用过的密码哈希（不含当前的）。 */
    public static List<String> history(UserAccount a) {
        if (a.prevPwdHashes() == null || a.prevPwdHashes().isBlank()) return List.of();
        return Arrays.stream(a.prevPwdHashes().split("\n")).filter(h -> !h.isBlank()).toList();
    }

    public void setEnabled(long id, boolean enabled, long now) {
        jdbc.update("UPDATE sys_user SET enabled = ?, token_version = token_version + 1, updated_at = ? WHERE id = ?",
                enabled ? 1 : 0, now, id);
    }

    /** 踢下线：已登录的会话 10 秒内失效。 */
    public void bumpTokenVersion(long id, long now) {
        jdbc.update("UPDATE sys_user SET token_version = token_version + 1, updated_at = ? WHERE id = ?", now, id);
    }

    public void recordLogin(long id, String ip, long now) {
        jdbc.update("UPDATE sys_user SET last_login_at = ?, last_login_ip = ? WHERE id = ?", now, ip, id);
    }

    /** 可空的整数列（sqlite-jdbc 的 getObject(列, Long.class) 遇到 NULL 会报错）。 */
    static Long longOrNull(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
