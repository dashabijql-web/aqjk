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

    /**
     * 第 3 版（第十四轮第 7 题 + 补问 P0-2；计划"实时值判出的报警也算"3.2）：平台自己判出的报警、采集水位。
     * 只写本机库、不改 Oracle（用户 12-11 定）。一条记录 = 一次报警：开始写一次，进行中峰值变了或每 60 秒更新，结束写一次。
     * 时间双存：{@code *_time} 是库时钟的 19 位字符串（和 Oracle 里的对得上、对账用），{@code *_ms} 是同一时刻按北京时间换的毫秒数（按范围查用）。
     * 判定当时的报警值、规则版本跟着存下，以后改规则不回头改旧记录。
     */
    private static final List<String> V3 = List.of(
            // event_uid：同一次报警只存一条（重启补算、统计 60 分钟回看反复跑到同一条时靠它去重），如 RT|测点|HIGH|开始时间、STAT|测点|HIGH|极值时刻
            // source_kind：REALTIME_VALUE 实时读数超报警值 / REALTIME_STATUS 实时状态位报超限、断电 / STAT_EXTREME 5 分钟统计的极值超报警值；
            //   后三种留给同停（P1）：PAIR_LOCAL_FAN 局扇主备同停、PAIR_MAIN_FAN 主扇同停、SINGLE_LOCAL_FAN 单台局扇停超 30 分钟（故障档）
            // target_kind：SENSOR 单个测点（sensor_code 必填）/ GROUP 成对的一组（group_id 必填，member_codes 是成员和读数的 JSON）
            // alarm_type：照接入标准 B.3 的编码（001 超限、002 断电…）；level：ALARM 算报警、FAULT 算故障（橙色、不响）
            // limit_dir：HIGH 超上限 / LOW 低于下限（氧气、风速这类）/ STATUS 状态位 / PAIR 同停
            // threshold_val、dis_threshold：判定当时的报警值、解除值
            // slot_start、slot_end：STAT_EXTREME 的统计原时段（矿上标的，原样存）；duration_estimated = 1：起止都取极值时刻、时长显示"<1分"
            // repeat_count：平台判的、3 分钟内再越限算同一次，记第几次
            // close_reason：VALUE_RECOVERED 读数恢复 / STAT_POINT 统计判的（一个时刻）/ SENSOR_FAULT / ENTERED_CALIBRATION / SENSOR_REMOVED 测点删了 /
            //   YCBJ_ENDED 对上的矿上那条结束了、读数还超着（另开一条）/ MINE_OFFLINE / COLLECT_GAP 采集断了 / GROUP_RECOVERED / RULE_CHANGED
            // ycbj_match_state：PENDING 还在等矿上的报警记录 / UNREPORTED 等过了也没有（矿上没传）/ MERGED 对上了 / LATE_MERGED 后来补到了 / NOT_APPLICABLE
            // backfilled = 1：重启后从日表补算出来的
            """
            CREATE TABLE derived_alarm (
              id                 INTEGER PRIMARY KEY AUTOINCREMENT,
              event_uid          TEXT    NOT NULL UNIQUE,
              db_key             TEXT    NOT NULL,
              mine_code          TEXT    NOT NULL CHECK (length(mine_code) = 12),
              source_kind        TEXT    NOT NULL CHECK (source_kind IN ('REALTIME_VALUE', 'REALTIME_STATUS', 'STAT_EXTREME',
                                                                       'PAIR_LOCAL_FAN', 'PAIR_MAIN_FAN', 'SINGLE_LOCAL_FAN')),
              target_kind        TEXT    NOT NULL CHECK (target_kind IN ('SENSOR', 'GROUP')),
              sensor_code        TEXT,
              group_id           TEXT,
              member_codes       TEXT,
              sensor_type        TEXT,
              address            TEXT    NOT NULL DEFAULT '',
              unit               TEXT    NOT NULL DEFAULT '',
              alarm_type         TEXT    NOT NULL,
              level              TEXT    NOT NULL CHECK (level IN ('ALARM', 'FAULT')),
              limit_dir          TEXT    NOT NULL CHECK (limit_dir IN ('HIGH', 'LOW', 'STATUS', 'PAIR')),
              threshold_val      REAL,
              dis_threshold      REAL,
              peak_value         REAL,
              peak_time          TEXT,
              last_value         REAL,
              start_time         TEXT    NOT NULL CHECK (length(start_time) = 19),
              end_time           TEXT    CHECK (end_time IS NULL OR length(end_time) = 19),
              last_seen_time     TEXT,
              start_ms           INTEGER NOT NULL,
              end_ms             INTEGER,
              slot_start         TEXT,
              slot_end           TEXT,
              duration_estimated INTEGER NOT NULL DEFAULT 0 CHECK (duration_estimated IN (0, 1)),
              repeat_count       INTEGER NOT NULL DEFAULT 1 CHECK (repeat_count >= 1),
              state              TEXT    NOT NULL CHECK (state IN ('ACTIVE', 'ENDED')),
              close_reason       TEXT,
              ycbj_match_state   TEXT    NOT NULL CHECK (ycbj_match_state IN ('PENDING', 'UNREPORTED', 'MERGED', 'LATE_MERGED', 'NOT_APPLICABLE')),
              matched_ycbj_key   TEXT,
              matched_at         INTEGER,
              rule_version       TEXT    NOT NULL,
              backfilled         INTEGER NOT NULL DEFAULT 0 CHECK (backfilled IN (0, 1)),
              meta_json          TEXT,
              created_at         INTEGER NOT NULL,
              updated_at         INTEGER NOT NULL,
              CHECK ((target_kind = 'SENSOR' AND sensor_code IS NOT NULL) OR (target_kind = 'GROUP' AND group_id IS NOT NULL)),
              CHECK ((state = 'ACTIVE' AND end_time IS NULL AND end_ms IS NULL)
                     OR (state = 'ENDED' AND end_time IS NOT NULL AND end_ms IS NOT NULL AND close_reason IS NOT NULL)),
              CHECK (end_ms IS NULL OR end_ms >= start_ms)
            )""",
            "CREATE INDEX ix_da_mine_start ON derived_alarm(mine_code, start_ms)",
            "CREATE INDEX ix_da_state ON derived_alarm(db_key, state, ycbj_match_state)",
            "CREATE INDEX ix_da_sensor_start ON derived_alarm(sensor_code, start_ms)",
            "CREATE INDEX ix_da_end ON derived_alarm(end_ms)",
            // 采集水位（每个库一行，60 秒写一次）：后端重启或断网后，从 last_rt_db_time 到现在的缺口按 15 分钟一段从日表补算
            // last_rt_db_time：最后一次实时采集成功时的库时钟；last_backfill_to：补算已经补到哪个库时钟
            """
            CREATE TABLE collect_watermark (
              db_key           TEXT    PRIMARY KEY,
              last_rt_db_time  TEXT    CHECK (last_rt_db_time IS NULL OR length(last_rt_db_time) = 19),
              last_rt_local_ms INTEGER,
              last_backfill_to TEXT    CHECK (last_backfill_to IS NULL OR length(last_backfill_to) = 19),
              updated_at       INTEGER NOT NULL
            )""");

    /**
     * 第 4 版（个人账号并发治理 + 单矿断传补算）：
     * <ul>
     * <li>persistent_logins 增加 session_id，会话被挤下线时同步吊销该设备记住我令牌，防关闭重开反挤</li>
     * <li>mine_recovery_task 持久化单矿离线恢复后的补算窗口，重启后不丢补算任务</li>
     * </ul>
     */
    private static final List<String> V4 = List.of(
            "ALTER TABLE persistent_logins ADD COLUMN session_id TEXT",
            "CREATE INDEX ix_pl_session ON persistent_logins(session_id)",
            """
            CREATE TABLE mine_recovery_task (
              id          INTEGER PRIMARY KEY AUTOINCREMENT,
              db_key      TEXT    NOT NULL,
              mine_code   TEXT    NOT NULL CHECK (length(mine_code) = 12),
              from_time   TEXT    NOT NULL CHECK (length(from_time) = 19),
              to_time     TEXT    NOT NULL CHECK (length(to_time) = 19),
              ready_at    INTEGER NOT NULL,
              attempts    INTEGER NOT NULL DEFAULT 0,
              created_at  INTEGER NOT NULL,
              UNIQUE (mine_code, from_time, to_time)
            )""",
            "CREATE INDEX ix_recovery_db ON mine_recovery_task(db_key, ready_at)");

    /**
     * 第 5 版（F 异常发现与 F0 测点突变试算）：
     * <ul>
     * <li>anomaly_finding：纯规则异常引擎产出的 5 类客观设备/上传异常线索（绝不推断"隐瞒/遮挡"）</li>
     * <li>gas_mutation_batch / gas_mutation_hit：F0 专利规避三类气体突变试算记录，与正式报警表严格隔离</li>
     * </ul>
     */
    private static final List<String> V5 = List.of(
            """
            CREATE TABLE anomaly_finding (
              id           INTEGER PRIMARY KEY AUTOINCREMENT,
              finding_uid  TEXT    NOT NULL UNIQUE,
              mine_code    TEXT    NOT NULL CHECK (length(mine_code) = 12),
              sensor_code  TEXT,
              address      TEXT    NOT NULL DEFAULT '',
              rule_code    TEXT    NOT NULL CHECK (rule_code IN ('DEAD_VALUE', 'FREQUENT_BREAK', 'REPEATED_OVER', 'FAN_STOP_GAS_RISE', 'UPLOAD_BLACKOUT')),
              severity     TEXT    NOT NULL CHECK (severity IN ('HIGH', 'MEDIUM', 'LOW')),
              title        TEXT    NOT NULL,
              detail       TEXT    NOT NULL,
              metric_value REAL,
              metric_unit  TEXT    NOT NULL DEFAULT '',
              occurred_at  TEXT    NOT NULL CHECK (length(occurred_at) = 19),
              detected_at  INTEGER NOT NULL,
              active       INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
              meta_json    TEXT
            )""",
            "CREATE INDEX ix_af_mine_active ON anomaly_finding(mine_code, active, detected_at)",
            "CREATE INDEX ix_af_rule ON anomaly_finding(rule_code, active)",
            """
            CREATE TABLE gas_mutation_batch (
              id            INTEGER PRIMARY KEY AUTOINCREMENT,
              from_time     TEXT    NOT NULL CHECK (length(from_time) = 19),
              to_time       TEXT    NOT NULL CHECK (length(to_time) = 19),
              rule_version  TEXT    NOT NULL,
              total_hits    INTEGER NOT NULL DEFAULT 0,
              reliable_hits INTEGER NOT NULL DEFAULT 0,
              created_at    INTEGER NOT NULL
            )""",
            """
            CREATE TABLE gas_mutation_hit (
              id              INTEGER PRIMARY KEY AUTOINCREMENT,
              hit_uid         TEXT    NOT NULL UNIQUE,
              batch_id        INTEGER REFERENCES gas_mutation_batch(id) ON DELETE CASCADE,
              mine_code       TEXT    NOT NULL CHECK (length(mine_code) = 12),
              sensor_code     TEXT    NOT NULL,
              sensor_type     TEXT,
              address         TEXT    NOT NULL DEFAULT '',
              gas_kind        TEXT    NOT NULL CHECK (gas_kind IN ('CH4', 'CO')),
              mutation_type   TEXT    NOT NULL CHECK (mutation_type IN ('A_JUMP', 'B_SPIKE', 'C_STEP')),
              event_time      TEXT    NOT NULL CHECK (length(event_time) = 19),
              baseline_val    REAL    NOT NULL,
              peak_val        REAL    NOT NULL,
              delta_val       REAL    NOT NULL,
              alarm_limit     REAL,
              stat_unreliable INTEGER NOT NULL DEFAULT 0 CHECK (stat_unreliable IN (0, 1)),
              detail          TEXT    NOT NULL,
              created_at      INTEGER NOT NULL
            )""",
            "CREATE INDEX ix_gmh_mine_time ON gas_mutation_hit(mine_code, event_time)",
            "CREATE INDEX ix_gmh_type ON gas_mutation_hit(mutation_type, stat_unreliable)");

    /**
     * 第 6 版（E 每日安全简报持久化）：
     * 存储每日 07:30 生成的事实包 JSON 与经四层防幻觉校验后的结构化简报，按日幂等落盘。
     */
    private static final List<String> V6 = List.of(
            """
            CREATE TABLE daily_brief (
              report_date   TEXT    PRIMARY KEY CHECK (length(report_date) = 10),
              facts_json    TEXT    NOT NULL,
              brief_json    TEXT    NOT NULL,
              ai_generated  INTEGER NOT NULL DEFAULT 0 CHECK (ai_generated IN (0, 1)),
              model_name    TEXT,
              missing_mines TEXT    NOT NULL DEFAULT '',
              published_at  INTEGER NOT NULL,
              created_at    INTEGER NOT NULL
            )""");

    /**
     * 第 7 版（局扇 / 主扇单机长停异常线索）：
     * 扩展 anomaly_finding.rule_code 约束，新增 {@code SINGLE_FAN_LONG_STOP}（成对风机单台停机超 30 分钟且备机运行中），
     * 迁移在同一事务内原子重建表并保留全部既有线索。
     */
    private static final List<String> V7 = List.of(
            """
            CREATE TABLE anomaly_finding_v7 (
              id           INTEGER PRIMARY KEY AUTOINCREMENT,
              finding_uid  TEXT    NOT NULL UNIQUE,
              mine_code    TEXT    NOT NULL CHECK (length(mine_code) = 12),
              sensor_code  TEXT,
              address      TEXT    NOT NULL DEFAULT '',
              rule_code    TEXT    NOT NULL CHECK (rule_code IN ('DEAD_VALUE', 'FREQUENT_BREAK', 'REPEATED_OVER', 'FAN_STOP_GAS_RISE', 'UPLOAD_BLACKOUT', 'SINGLE_FAN_LONG_STOP')),
              severity     TEXT    NOT NULL CHECK (severity IN ('HIGH', 'MEDIUM', 'LOW')),
              title        TEXT    NOT NULL,
              detail       TEXT    NOT NULL,
              metric_value REAL,
              metric_unit  TEXT    NOT NULL DEFAULT '',
              occurred_at  TEXT    NOT NULL CHECK (length(occurred_at) = 19),
              detected_at  INTEGER NOT NULL,
              active       INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
              meta_json    TEXT
            )""",
            """
            INSERT INTO anomaly_finding_v7 (id, finding_uid, mine_code, sensor_code, address, rule_code, severity,
              title, detail, metric_value, metric_unit, occurred_at, detected_at, active, meta_json)
            SELECT id, finding_uid, mine_code, sensor_code, address, rule_code, severity,
              title, detail, metric_value, metric_unit, occurred_at, detected_at, active, meta_json
            FROM anomaly_finding""",
            "DROP TABLE anomaly_finding",
            "ALTER TABLE anomaly_finding_v7 RENAME TO anomaly_finding",
            "CREATE INDEX ix_af_mine_active ON anomaly_finding(mine_code, active, detected_at)",
            "CREATE INDEX ix_af_rule ON anomaly_finding(rule_code, active)");

    /** 现在的版本 */
    static final int LATEST = 7;

    /** 每一版在一个事务里建完（SQLite 的建表也能回滚），半途出错不会留下半套表。 */
    static void apply(JdbcTemplate jdbc, TransactionTemplate tx) {
        apply(jdbc, tx, LATEST);
    }

    /** 升到 target 版为止（测试用它先造一个旧版本的库，再看升级）。 */
    static void apply(JdbcTemplate jdbc, TransactionTemplate tx, int target) {
        List<List<String>> all = List.of(V1, V2, V3, V4, V5, V6, V7);
        tx.executeWithoutResult(s -> {
            Integer v = jdbc.queryForObject("PRAGMA user_version", Integer.class);
            int version = v == null ? 0 : v;
            for (int n = version + 1; n <= Math.min(target, all.size()); n++) {
                for (String sql : all.get(n - 1)) jdbc.execute(sql);
                jdbc.execute("PRAGMA user_version = " + n);
            }
        });
    }
}
