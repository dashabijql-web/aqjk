package com.xkjt.aqjk.anomaly;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.xkjt.aqjk.anomaly.AnomalyEngine.Finding;
import com.xkjt.aqjk.anomaly.AnomalyEngine.RuleCode;
import com.xkjt.aqjk.anomaly.AnomalyEngine.Severity;
import com.xkjt.aqjk.anomaly.GasMutationEngine.MutationHit;
import com.xkjt.aqjk.anomaly.GasMutationEngine.MutationType;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.SensorKind;

/**
 * F 异常线索与 F0 突变试算结果的本地 SQLite 读写仓库（对应 LocalSchema V5）。
 */
@Repository
public class AnomalyStore {

    private final LocalDb db;
    private final JdbcTemplate jdbc;

    public AnomalyStore(LocalDb db) {
        this.db = db;
        this.jdbc = db.jdbc();
    }

    public record StoredFinding(long id, String uid, String mineCode, String sensorCode, String address,
            RuleCode rule, Severity severity, String title, String detail,
            Double metricValue, String metricUnit, String occurredAt, long detectedAt, boolean active) {}

    public record StoredMutation(long id, String hitUid, String mineCode, String sensorCode, String sensorType,
            String address, SensorKind gasKind, MutationType type, String eventTime,
            double baselineVal, double peakVal, double deltaVal, Double alarmLimit,
            boolean statUnreliable, String detail) {}

    /** 按矿刷新当前活跃异常线索（同 finding_uid 幂等覆盖，本轮未再命中的旧线索标记 active=0）。 */
    public void syncMineFindings(String mineCode, List<Finding> current, long nowMs) {
        db.tx().executeWithoutResult(st -> {
            jdbc.update("UPDATE anomaly_finding SET active = 0 WHERE mine_code = ? AND active = 1", mineCode);
            for (Finding f : current) {
                jdbc.update("""
                        INSERT INTO anomaly_finding (finding_uid, mine_code, sensor_code, address, rule_code, severity,
                          title, detail, metric_value, metric_unit, occurred_at, detected_at, active)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                        ON CONFLICT(finding_uid) DO UPDATE SET
                          severity = excluded.severity, title = excluded.title, detail = excluded.detail,
                          metric_value = excluded.metric_value, occurred_at = excluded.occurred_at,
                          detected_at = excluded.detected_at, active = 1""",
                        f.uid(), f.mineCode(), f.sensorCode(), f.address(), f.rule().name(), f.severity().name(),
                        f.title(), f.detail(), f.metricValue(), f.metricUnit(), DbTime.fmt(f.occurredAt()), nowMs);
            }
        });
    }

    /** 查询授权矿集合的活跃异常线索（按严重度与发生时刻倒序）。 */
    public List<StoredFinding> listActive(Collection<String> mines, String ruleFilter, String severityFilter, int limit) {
        if (mines == null || mines.isEmpty()) return List.of();
        String marks = mines.stream().map(x -> "?").collect(Collectors.joining(","));
        StringBuilder sql = new StringBuilder(
                "SELECT id, finding_uid, mine_code, sensor_code, address, rule_code, severity, title, detail,"
                + " metric_value, metric_unit, occurred_at, detected_at, active"
                + " FROM anomaly_finding WHERE active = 1 AND mine_code IN (" + marks + ")");
        List<Object> params = new ArrayList<>(mines);
        if (ruleFilter != null && !ruleFilter.isBlank() && !"all".equalsIgnoreCase(ruleFilter)) {
            sql.append(" AND rule_code = ?");
            params.add(ruleFilter.trim().toUpperCase());
        }
        if (severityFilter != null && !severityFilter.isBlank() && !"all".equalsIgnoreCase(severityFilter)) {
            sql.append(" AND severity = ?");
            params.add(severityFilter.trim().toUpperCase());
        }
        sql.append(" ORDER BY CASE severity WHEN 'HIGH' THEN 0 WHEN 'MEDIUM' THEN 1 ELSE 2 END, occurred_at DESC LIMIT ?");
        params.add(Math.max(1, Math.min(500, limit)));
        return jdbc.query(sql.toString(), (rs, i) -> findingRow(rs), params.toArray());
    }

    /** 持久化一批 F0 突变试算命中（严格隔离在 gas_mutation_* 表，绝不写入 derived_alarm；同时清理已下线的历史 C 类记录及本次重算窗内失效旧样本）。 */
    public long saveMutationBatch(String fromTime, String toTime, String ruleVersion, List<MutationHit> hits, long nowMs) {
        return saveMutationBatch(fromTime, toTime, ruleVersion, hits, List.of(), nowMs);
    }

    public long saveMutationBatch(String fromTime, String toTime, String ruleVersion, List<MutationHit> hits,
            Collection<String> scannedMines, long nowMs) {
        int reliable = (int) hits.stream().filter(h -> !h.statUnreliable()).count();
        return db.tx().execute(st -> {
            jdbc.update("DELETE FROM gas_mutation_hit WHERE mutation_type NOT IN ('A_JUMP', 'B_SPIKE')");
            if (scannedMines != null && !scannedMines.isEmpty()) {
                String marks = scannedMines.stream().map(x -> "?").collect(Collectors.joining(","));
                List<Object> delParams = new ArrayList<>(scannedMines);
                delParams.add(fromTime);
                delParams.add(toTime);
                jdbc.update("DELETE FROM gas_mutation_hit WHERE mine_code IN (" + marks + ") AND event_time >= ? AND event_time <= ?",
                        delParams.toArray());
            }
            jdbc.update("""
                    INSERT INTO gas_mutation_batch (from_time, to_time, rule_version, total_hits, reliable_hits, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)""",
                    fromTime, toTime, ruleVersion, hits.size(), reliable, nowMs);
            Long batchId = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
            long bid = batchId == null ? 0L : batchId;
            for (MutationHit h : hits) {
                jdbc.update("""
                        INSERT INTO gas_mutation_hit (hit_uid, batch_id, mine_code, sensor_code, sensor_type, address,
                          gas_kind, mutation_type, event_time, baseline_val, peak_val, delta_val, alarm_limit,
                          stat_unreliable, detail, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT(hit_uid) DO UPDATE SET
                          batch_id = excluded.batch_id, baseline_val = excluded.baseline_val,
                          peak_val = excluded.peak_val, delta_val = excluded.delta_val,
                          stat_unreliable = excluded.stat_unreliable, detail = excluded.detail""",
                        h.hitUid(), bid, h.mineCode(), h.sensorCode(), h.sensorType(), h.address(),
                        h.gasKind().name(), h.type().name(), DbTime.fmt(h.eventTime()),
                        h.baselineVal(), h.peakVal(), h.deltaVal(), h.alarmLimit(),
                        h.statUnreliable() ? 1 : 0, h.detail(), nowMs);
            }
            return bid;
        });
    }

    /** 查询单矿 F0 突变试算命中列表（最新在前，仅返回仍在运行的 A/B 类）。 */
    public List<StoredMutation> listMutations(String mineCode, String typeFilter, int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, hit_uid, mine_code, sensor_code, sensor_type, address, gas_kind, mutation_type,"
                + " event_time, baseline_val, peak_val, delta_val, alarm_limit, stat_unreliable, detail"
                + " FROM gas_mutation_hit WHERE mine_code = ? AND mutation_type IN ('A_JUMP', 'B_SPIKE')");
        List<Object> params = new ArrayList<>();
        params.add(mineCode);
        if (typeFilter != null && !typeFilter.isBlank() && !"all".equalsIgnoreCase(typeFilter)) {
            sql.append(" AND mutation_type = ?");
            params.add(typeFilter.trim().toUpperCase());
        }
        sql.append(" ORDER BY event_time DESC LIMIT ?");
        params.add(Math.max(1, Math.min(200, limit)));
        return jdbc.query(sql.toString(), (rs, i) -> mutationRow(rs), params.toArray());
    }

    private static StoredFinding findingRow(ResultSet rs) throws SQLException {
        double mv = rs.getDouble("metric_value");
        Double metric = rs.wasNull() ? null : mv;
        return new StoredFinding(rs.getLong("id"), rs.getString("finding_uid"), rs.getString("mine_code"),
                rs.getString("sensor_code"), rs.getString("address"),
                RuleCode.valueOf(rs.getString("rule_code")), Severity.valueOf(rs.getString("severity")),
                rs.getString("title"), rs.getString("detail"), metric, rs.getString("metric_unit"),
                rs.getString("occurred_at"), rs.getLong("detected_at"), rs.getInt("active") == 1);
    }

    private static StoredMutation mutationRow(ResultSet rs) throws SQLException {
        double lim = rs.getDouble("alarm_limit");
        Double alarmLimit = rs.wasNull() ? null : lim;
        return new StoredMutation(rs.getLong("id"), rs.getString("hit_uid"), rs.getString("mine_code"),
                rs.getString("sensor_code"), rs.getString("sensor_type"), rs.getString("address"),
                SensorKind.valueOf(rs.getString("gas_kind")), MutationType.valueOf(rs.getString("mutation_type")),
                rs.getString("event_time"), rs.getDouble("baseline_val"), rs.getDouble("peak_val"),
                rs.getDouble("delta_val"), alarmLimit, rs.getInt("stat_unreliable") == 1, rs.getString("detail"));
    }
}
