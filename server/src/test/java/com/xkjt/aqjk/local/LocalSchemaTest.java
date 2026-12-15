package com.xkjt.aqjk.local;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** 本机库表结构：第 3 版（平台判出的报警、采集水位）的新建、从第 2 版升级、约束。 */
class LocalSchemaTest {

    @TempDir Path dir;

    @Test
    void 新库直接是最新版_全部表和索引都在() {
        try (LocalDb db = LocalDb.open(dir.resolve("aqjk.db"))) {
            JdbcTemplate j = db.jdbc();
            assertThat(j.queryForObject("PRAGMA user_version", Integer.class)).isEqualTo(LocalSchema.LATEST).isEqualTo(7);
            assertThat(names(j, "table")).contains("derived_alarm", "collect_watermark", "mine_recovery_task",
                    "anomaly_finding", "gas_mutation_batch", "gas_mutation_hit", "daily_brief", "sys_user", "sys_audit_log");
            assertThat(names(j, "index")).contains("ix_da_mine_start", "ix_da_state", "ix_da_sensor_start", "ix_da_end",
                    "ix_pl_session", "ix_recovery_db", "ix_af_mine_active", "ix_gmh_mine_time");
        }
    }

    @Test
    void 第2版的库升到最新版_旧数据还在() {
        Path file = dir.resolve("old.db");
        SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite:" + file, true);
        try {
            JdbcTemplate j = new JdbcTemplate(ds);
            LocalSchema.apply(j, new TransactionTemplate(new DataSourceTransactionManager(ds)), 2);
            assertThat(j.queryForObject("PRAGMA user_version", Integer.class)).isEqualTo(2);
            assertThat(names(j, "table")).doesNotContain("derived_alarm", "collect_watermark", "mine_recovery_task");
            j.update("INSERT INTO sys_user (username, password_hash, role, scope_type, pwd_changed_at, created_at, updated_at, created_by)"
                    + " VALUES ('xkjt', 'h', 'VIEWER', 'ALL', 1, 1, 1, 'test')");
            j.update("INSERT INTO sys_audit_log (at, event) VALUES (1, 'LOGIN_OK')");
        } finally {
            ds.destroy();
        }
        try (LocalDb db = LocalDb.open(file)) {
            JdbcTemplate j = db.jdbc();
            assertThat(j.queryForObject("PRAGMA user_version", Integer.class)).isEqualTo(LocalSchema.LATEST);
            assertThat(j.queryForObject("SELECT username FROM sys_user", String.class)).isEqualTo("xkjt");
            assertThat(j.queryForObject("SELECT COUNT(*) FROM sys_audit_log", Integer.class)).isEqualTo(1);
            assertThat(names(j, "table")).contains("derived_alarm", "collect_watermark", "mine_recovery_task");
        }
        // 再开一次：版本已经是最新，什么也不做、不报错
        try (LocalDb db = LocalDb.open(file)) {
            assertThat(db.jdbc().queryForObject("PRAGMA user_version", Integer.class)).isEqualTo(LocalSchema.LATEST);
        }
    }

    @Test
    void 第3版的库升到第4版_记住我绑定列与单矿补算表就位() {
        Path file = dir.resolve("v3.db");
        SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite:" + file, true);
        try {
            JdbcTemplate j = new JdbcTemplate(ds);
            LocalSchema.apply(j, new TransactionTemplate(new DataSourceTransactionManager(ds)), 3);
            assertThat(j.queryForObject("PRAGMA user_version", Integer.class)).isEqualTo(3);
            j.update("INSERT INTO persistent_logins (series, username, token, last_used, created_at) VALUES ('s1', 'xkjt', 'h1', 1, 1)");
        } finally {
            ds.destroy();
        }
        try (LocalDb db = LocalDb.open(file)) {
            JdbcTemplate j = db.jdbc();
            assertThat(j.queryForObject("PRAGMA user_version", Integer.class)).isEqualTo(LocalSchema.LATEST);
            assertThat(j.queryForObject("SELECT username FROM persistent_logins WHERE series = 's1'", String.class)).isEqualTo("xkjt");
            j.update("UPDATE persistent_logins SET session_id = 'sid-1' WHERE series = 's1'");
            assertThat(j.queryForObject("SELECT session_id FROM persistent_logins WHERE series = 's1'", String.class)).isEqualTo("sid-1");
            j.update("INSERT INTO mine_recovery_task (db_key, mine_code, from_time, to_time, ready_at, created_at)"
                    + " VALUES ('sg', '620823009201', '2026-12-10 10:00:00', '2026-12-10 11:00:00', 1000, 1)");
            assertThat(j.queryForObject("SELECT COUNT(*) FROM mine_recovery_task", Integer.class)).isEqualTo(1);
        }
    }

    @Test
    void 第6版的库升到第7版_保留已有异常线索并放行单机长停规则() {
        Path file = dir.resolve("v6.db");
        SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite:" + file, true);
        try {
            JdbcTemplate j = new JdbcTemplate(ds);
            LocalSchema.apply(j, new TransactionTemplate(new DataSourceTransactionManager(ds)), 6);
            assertThat(j.queryForObject("PRAGMA user_version", Integer.class)).isEqualTo(6);
            j.update("INSERT INTO anomaly_finding (finding_uid, mine_code, sensor_code, address, rule_code, severity, title, detail, occurred_at, detected_at, active)"
                    + " VALUES ('DEAD|1', '620823009201', 'S1', '回风巷', 'DEAD_VALUE', 'MEDIUM', '死数', 'detail', '2026-12-15 10:00:00', 1, 1)");
        } finally {
            ds.destroy();
        }
        try (LocalDb db = LocalDb.open(file)) {
            JdbcTemplate j = db.jdbc();
            assertThat(j.queryForObject("PRAGMA user_version", Integer.class)).isEqualTo(7);
            assertThat(j.queryForObject("SELECT COUNT(*) FROM anomaly_finding WHERE finding_uid = 'DEAD|1'", Integer.class)).isEqualTo(1);
            j.update("INSERT INTO anomaly_finding (finding_uid, mine_code, sensor_code, address, rule_code, severity, title, detail, occurred_at, detected_at, active)"
                    + " VALUES ('SF|1', '654226009814', 'F1', 'A4303回风巷掘面', 'SINGLE_FAN_LONG_STOP', 'MEDIUM', '单台局扇停机超30分钟', 'detail', '2026-12-15 10:30:00', 2, 1)");
            assertThat(j.queryForObject("SELECT COUNT(*) FROM anomaly_finding", Integer.class)).isEqualTo(2);
        }
    }

    @Test
    void 平台判出的报警_合法的能写_不合法的挡住() {
        try (LocalDb db = LocalDb.open(dir.resolve("aqjk.db"))) {
            JdbcTemplate j = db.jdbc();
            insert(j, row());                                   // 进行中的实时值超限
            Map<String, Object> ended = row();
            ended.put("event_uid", "STAT|S1|HIGH|2026-12-10 10:00:41");
            ended.put("source_kind", "STAT_EXTREME");
            ended.put("state", "ENDED");
            ended.put("end_time", "2026-12-10 10:00:41");
            ended.put("end_ms", ended.get("start_ms"));
            ended.put("close_reason", "STAT_POINT");
            ended.put("duration_estimated", 1);
            ended.put("slot_start", "2026-12-10 10:05:00");
            ended.put("slot_end", "2026-12-10 10:09:59");
            insert(j, ended);                                   // 统计判的，起止都是极值时刻
            Map<String, Object> group = row();
            group.put("event_uid", "PAIR|G1|2026-12-10 10:00:41");
            group.put("source_kind", "PAIR_LOCAL_FAN");
            group.put("target_kind", "GROUP");
            group.put("sensor_code", null);
            group.put("group_id", "G1");
            group.put("limit_dir", "PAIR");
            insert(j, group);                                   // 成对的一组（留给同停）
            assertThat(j.queryForObject("SELECT COUNT(*) FROM derived_alarm", Integer.class)).isEqualTo(3);

            assertRejected(j, row(), "同一个 event_uid 只能有一条");
            assertRejected(j, with("state", "ENDED"), "结束了却没写结束时间");
            Map<String, Object> noReason = with("state", "ENDED");
            noReason.put("event_uid", "X|noReason");
            noReason.put("end_time", "2026-12-10 10:05:00");
            noReason.put("end_ms", 2L);
            assertRejected(j, noReason, "结束了却没写结束原因");
            Map<String, Object> back = with("state", "ENDED");
            back.put("event_uid", "X|back");
            back.put("end_time", "2026-12-10 09:00:00");
            back.put("end_ms", 0L);
            back.put("close_reason", "VALUE_RECOVERED");
            assertRejected(j, back, "结束早于开始");
            assertRejected(j, with("sensor_code", null), "单个测点却没写测点编码");
            assertRejected(j, with("level", "WARN"), "档只有报警、故障");
            assertRejected(j, with("ycbj_match_state", "MAYBE"), "对没对上矿上的记录只有那几种");
            assertRejected(j, with("mine_code", "6522"), "矿井编码 12 位");
            assertRejected(j, with("start_time", "2026-12-10 10:00"), "时间是 19 位字符串");
        }
    }

    @Test
    void 采集水位_每个库一行() {
        try (LocalDb db = LocalDb.open(dir.resolve("aqjk.db"))) {
            JdbcTemplate j = db.jdbc();
            j.update("INSERT INTO collect_watermark (db_key, last_rt_db_time, last_rt_local_ms, updated_at) VALUES ('xj', '2026-12-11 21:00:00', 1, 1)");
            assertThatThrownBy(() -> j.update("INSERT INTO collect_watermark (db_key, updated_at) VALUES ('xj', 2)")).isInstanceOf(DataAccessException.class);
            j.update("INSERT OR REPLACE INTO collect_watermark (db_key, last_rt_db_time, updated_at) VALUES ('xj', '2026-12-11 21:01:00', 2)");
            assertThat(j.queryForObject("SELECT last_rt_db_time FROM collect_watermark WHERE db_key = 'xj'", String.class)).isEqualTo("2026-12-11 21:01:00");
            assertThatThrownBy(() -> j.update("INSERT INTO collect_watermark (db_key, last_rt_db_time, updated_at) VALUES ('sg', '21:00', 1)"))
                    .isInstanceOf(DataAccessException.class);
        }
    }

    // ---------------------------------------------------------------------------------------------

    private static List<String> names(JdbcTemplate j, String type) {
        return j.queryForList("SELECT name FROM sqlite_master WHERE type = ?", String.class, type);
    }

    /** 一条合法的：张双楼一个测点，实时读数超报警值，进行中、还在等矿上的报警记录 */
    private static Map<String, Object> row() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event_uid", "RT|S1|HIGH|2026-12-10 10:00:41");
        m.put("db_key", "sg");
        m.put("mine_code", "620823009203");
        m.put("source_kind", "REALTIME_VALUE");
        m.put("target_kind", "SENSOR");
        m.put("sensor_code", "S1");
        m.put("group_id", null);
        m.put("alarm_type", "001");
        m.put("level", "ALARM");
        m.put("limit_dir", "HIGH");
        m.put("threshold_val", 1.0);
        m.put("peak_value", 1.2);
        m.put("start_time", "2026-12-10 10:00:41");
        m.put("start_ms", 1L);
        m.put("state", "ACTIVE");
        m.put("ycbj_match_state", "PENDING");
        m.put("rule_version", "R1");
        m.put("created_at", 1L);
        m.put("updated_at", 1L);
        return m;
    }

    private static Map<String, Object> with(String col, Object v) {
        Map<String, Object> m = row();
        m.put("event_uid", "X|" + col + "|" + v);
        m.put(col, v);
        return m;
    }

    private static void insert(JdbcTemplate j, Map<String, Object> m) {
        String cols = String.join(", ", m.keySet());
        String marks = m.keySet().stream().map(k -> "?").collect(Collectors.joining(", "));
        j.update("INSERT INTO derived_alarm (" + cols + ") VALUES (" + marks + ")", m.values().toArray());
    }

    private static void assertRejected(JdbcTemplate j, Map<String, Object> m, String why) {
        assertThatThrownBy(() -> insert(j, m)).as(why).isInstanceOf(DataAccessException.class);
    }
}
