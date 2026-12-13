package com.xkjt.aqjk.screen;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;

/**
 * 单矿离线恢复补算任务持久化（对应本地库 V4 表 {@code mine_recovery_task}）。
 *
 * <p>当某座矿井中断上传超过离线判定阈值（默认 10 分钟）后恢复传输，采矿侧可能整批补传停传期间的实时日表与 5 分钟统计。
 * 为等待矿端文件落库完毕，任务在恢复时刻之后延迟 5 分钟（{@code ready_at}）再执行；若中途后端重启，未执行的任务仍留在本机库里不丢。
 */
final class MineRecoveryStore {

    /** 一条单矿离线恢复补算任务。 */
    record Task(long id, String dbKey, String mineCode, LocalDateTime from, LocalDateTime to, long readyAtMs, int attempts) {}

    private final JdbcTemplate jdbc;

    MineRecoveryStore(LocalDb db) {
        this.jdbc = db.jdbc();
    }

    /** 登记一条补算任务（同矿、同起止时间幂等去重）。 */
    void enqueue(String dbKey, String mineCode, LocalDateTime from, LocalDateTime to, long readyAtMs, long nowMs) {
        if (from == null || to == null || !to.isAfter(from)) return;
        jdbc.update("""
                INSERT OR IGNORE INTO mine_recovery_task (db_key, mine_code, from_time, to_time, ready_at, attempts, created_at)
                VALUES (?, ?, ?, ?, ?, 0, ?)""",
                dbKey, mineCode, DbTime.fmt(from), DbTime.fmt(to), readyAtMs, nowMs);
    }

    /** 查询这个库此刻已到执行时间的任务（按入队顺序）。 */
    List<Task> due(String dbKey, long nowMs) {
        return jdbc.query("""
                SELECT id, db_key, mine_code, from_time, to_time, ready_at, attempts
                FROM mine_recovery_task WHERE db_key = ? AND ready_at <= ? ORDER BY id""",
                (rs, i) -> row(rs), dbKey, nowMs);
    }

    /** 列出这个库全部待执行任务（测试与诊断用）。 */
    List<Task> list(String dbKey) {
        return jdbc.query("""
                SELECT id, db_key, mine_code, from_time, to_time, ready_at, attempts
                FROM mine_recovery_task WHERE db_key = ? ORDER BY id""",
                (rs, i) -> row(rs), dbKey);
    }

    /** 补算完成，移除任务。 */
    void complete(long id) {
        jdbc.update("DELETE FROM mine_recovery_task WHERE id = ?", id);
    }

    /**
     * 补算失败：重试次数 +1；达到上限 {@code maxAttempts} 后移除并返回 {@code true}（放弃），否则推迟到 {@code nextReadyAtMs}。
     */
    boolean recordFailure(long id, long nextReadyAtMs, int maxAttempts) {
        List<Integer> cur = jdbc.queryForList("SELECT attempts FROM mine_recovery_task WHERE id = ?", Integer.class, id);
        if (cur.isEmpty()) return true;
        int next = cur.get(0) + 1;
        if (next >= maxAttempts) {
            jdbc.update("DELETE FROM mine_recovery_task WHERE id = ?", id);
            return true;
        }
        jdbc.update("UPDATE mine_recovery_task SET attempts = ?, ready_at = ? WHERE id = ?", next, nextReadyAtMs, id);
        return false;
    }

    private static Task row(ResultSet rs) throws SQLException {
        return new Task(rs.getLong("id"), rs.getString("db_key"), rs.getString("mine_code"),
                DbTime.parse(rs.getString("from_time")), DbTime.parse(rs.getString("to_time")),
                rs.getLong("ready_at"), rs.getInt("attempts"));
    }
}
