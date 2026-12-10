package com.xkjt.aqjk.local;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 本机 SQLite 的表结构。用 {@code PRAGMA user_version} 记版本，启动时只往上升、不删表。
 * 时间一律存毫秒数（INTEGER），显示时再换成北京时间。
 * 设计照第八轮评审（docs/布局评审-Gemini-第八轮.md 第 1、4、5、6 题 + 末尾"用户的决定"）。
 */
final class LocalSchema {

    private LocalSchema() {}

    /** 第 1 版：账号、账号能看的矿、记住我令牌、登录记录、锁定、审计。 */
    private static final List<String> V1 = List.of(
            // 账号。username 一律存小写；role 4 种；scope_type ALL = 全部矿（以后新加的矿自动算进去）、MINES = 只看 sys_user_mine 里的矿。
            // 管理员、审计员看不到业务数据：范围只能是 MINES 且不给矿。
            // max_sessions：同时在几处登录（个人账号 2、管理员 / 审计员 1、通用账号 20），超了挤掉最早的。
            // allow_self_pwd = 0 是通用账号：不能自己改密码、不强制 90 天改密。
            // token_version：改密、改范围、停用、踢下线时 +1，已登录的会话 10 秒内失效。
            // expires_at：账号到期时间（用户定通用账号不设；留给以后临时账号）
            """
            CREATE TABLE sys_user (
              id              INTEGER PRIMARY KEY AUTOINCREMENT,
              username        TEXT    NOT NULL UNIQUE CHECK (username = lower(username) AND length(username) BETWEEN 2 AND 32),
              display_name    TEXT    NOT NULL DEFAULT '',
              department      TEXT    NOT NULL DEFAULT '',
              password_hash   TEXT    NOT NULL,
              prev_pwd_hashes TEXT    NOT NULL DEFAULT '',
              role            TEXT    NOT NULL CHECK (role IN ('VIEWER', 'OPERATOR', 'ADMIN', 'AUDITOR')),
              scope_type      TEXT    NOT NULL CHECK (scope_type IN ('ALL', 'MINES')),
              max_sessions    INTEGER NOT NULL DEFAULT 2 CHECK (max_sessions BETWEEN 1 AND 50),
              allow_self_pwd  INTEGER NOT NULL DEFAULT 1,
              enabled         INTEGER NOT NULL DEFAULT 1,
              must_change_pwd INTEGER NOT NULL DEFAULT 0,
              pwd_changed_at  INTEGER NOT NULL,
              token_version   INTEGER NOT NULL DEFAULT 0,
              expires_at      INTEGER,
              last_login_at   INTEGER,
              last_login_ip   TEXT,
              remark          TEXT    NOT NULL DEFAULT '',
              created_at      INTEGER NOT NULL,
              updated_at      INTEGER NOT NULL,
              created_by      TEXT    NOT NULL,
              CHECK (role IN ('VIEWER', 'OPERATOR') OR scope_type = 'MINES')
            )""",
            // 账号能看哪些矿：按 12 位矿井编码记，不按片区、不按库（张双楼数据在陕甘库、却归徐州片区）
            """
            CREATE TABLE sys_user_mine (
              user_id   INTEGER NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
              mine_code TEXT    NOT NULL CHECK (length(mine_code) = 12),
              PRIMARY KEY (user_id, mine_code)
            )""",
            "CREATE INDEX ix_user_mine_code ON sys_user_mine(mine_code)",
            // 记住我令牌（一台电脑一条 series）。last_used 每用一次就更新：连续 7 天没用才失效。
            // 第 2 版起 token / prev_token 存的是令牌的 SHA-256（Base64），不是令牌本身
            // prev_token / rotated_at：令牌刚换过的 15 秒内，旧令牌还认（同一浏览器几个请求同时到时不会被当成被盗）
            """
            CREATE TABLE persistent_logins (
              series     TEXT    PRIMARY KEY,
              username   TEXT    NOT NULL,
              token      TEXT    NOT NULL,
              last_used  INTEGER NOT NULL,
              prev_token TEXT,
              rotated_at INTEGER,
              created_at INTEGER NOT NULL,
              ip         TEXT
            )""",
            "CREATE INDEX ix_pl_username ON persistent_logins(username)",
            // 每次登录尝试（算"同一账号 15 分钟内输错 20 次"用），每天清掉 2 天前的
            """
            CREATE TABLE sys_login_attempt (
              id       INTEGER PRIMARY KEY AUTOINCREMENT,
              username TEXT    NOT NULL,
              ip       TEXT    NOT NULL,
              at       INTEGER NOT NULL,
              ok       INTEGER NOT NULL
            )""",
            "CREATE INDEX ix_attempt_user_at ON sys_login_attempt(username, at)",
            // 锁定：按"账号 + IP"连续输错 5 次锁 15 分钟；ip = '*' 是整个账号的锁（15 分钟内输错 20 次）。存库里，重启后照样锁着
            """
            CREATE TABLE sys_login_lock (
              username     TEXT    NOT NULL,
              ip           TEXT    NOT NULL,
              fails        INTEGER NOT NULL DEFAULT 0,
              locked_until INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY (username, ip)
            )""",
            // 审计：只能追加（触发器挡住改和删）；满 180 天的先归档成文件再清（DailyJobs），所以删除只放行 180 天前的
            """
            CREATE TABLE sys_audit_log (
              id       INTEGER PRIMARY KEY AUTOINCREMENT,
              at       INTEGER NOT NULL,
              event    TEXT    NOT NULL,
              level    TEXT    NOT NULL DEFAULT 'INFO' CHECK (level IN ('INFO', 'WARN', 'HIGH')),
              username TEXT,
              ip       TEXT,
              uri      TEXT,
              detail   TEXT    NOT NULL DEFAULT '',
              actor    TEXT    NOT NULL DEFAULT 'WEB'
            )""",
            "CREATE INDEX ix_audit_at ON sys_audit_log(at)",
            """
            CREATE TRIGGER audit_no_update BEFORE UPDATE ON sys_audit_log
            BEGIN SELECT RAISE(ABORT, 'sys_audit_log is append-only'); END""",
            """
            CREATE TRIGGER audit_no_early_delete BEFORE DELETE ON sys_audit_log
            WHEN OLD.at > (CAST(strftime('%s', 'now') AS INTEGER) - 180 * 86400) * 1000
            BEGIN SELECT RAISE(ABORT, 'audit rows younger than 180 days cannot be deleted'); END""");

    /**
     * 第 2 版（第十轮）：
     * <ul>
     * <li>sys_login_lock 加 updated_at（最近一次输错的时间）：没到 5 次的零散计数，15 分钟没再错就从头算，每天清理时也清掉</li>
     * <li>记住我令牌改存 SHA-256：以前存的明文令牌全部作废（只有本机测试数据；128.4 上还没建过库）</li>
     * </ul>
     */
    private static final List<String> V2 = List.of(
            "ALTER TABLE sys_login_lock ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0",
            "DELETE FROM persistent_logins");

    /** 每一版在一个事务里建完（SQLite 的建表也能回滚），半途出错不会留下半套表。 */
    static void apply(JdbcTemplate jdbc, TransactionTemplate tx) {
        tx.executeWithoutResult(s -> {
            Integer v = jdbc.queryForObject("PRAGMA user_version", Integer.class);
            int version = v == null ? 0 : v;
            if (version < 1) {
                for (String sql : V1) jdbc.execute(sql);
                jdbc.execute("PRAGMA user_version = 1");
            }
            if (version < 2) {
                for (String sql : V2) jdbc.execute(sql);
                jdbc.execute("PRAGMA user_version = 2");
            }
        });
    }
}
