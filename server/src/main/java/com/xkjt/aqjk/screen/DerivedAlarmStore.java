package com.xkjt.aqjk.screen;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Dir;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;

/**
 * 平台判出的报警写本机库的 derived_alarm（计划"实时值判出的报警也算"3.5b；表结构见 local/LocalSchema 第 3 版）。
 * 按 event_uid 插入或更新：同一条报警进行中更新几次、结束写一次；重启后把没结束的、还在等矿上报警记录的接回来。
 * 只写本机库，不碰 Oracle（用户 12-11 定）。在各库的采集线程上调；本机库只有一个连接，写入自然排队。
 */
final class DerivedAlarmStore {

    private static final String UPSERT = """
            INSERT INTO derived_alarm (event_uid, db_key, mine_code, source_kind, target_kind, sensor_code, group_id, member_codes,
              sensor_type, address, unit, alarm_type, level, limit_dir, threshold_val, dis_threshold, peak_value, peak_time, last_value,
              start_time, end_time, last_seen_time, start_ms, end_ms, repeat_count, state, close_reason, ycbj_match_state,
              matched_ycbj_key, matched_at, rule_version, backfilled, slot_start, slot_end, duration_estimated, meta_json, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ALARM', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(event_uid) DO UPDATE SET
              group_id = excluded.group_id, member_codes = excluded.member_codes, address = excluded.address, unit = excluded.unit,
              peak_value = excluded.peak_value, peak_time = excluded.peak_time, last_value = excluded.last_value,
              end_time = excluded.end_time, last_seen_time = excluded.last_seen_time, end_ms = excluded.end_ms,
              repeat_count = excluded.repeat_count, state = excluded.state, close_reason = excluded.close_reason,
              ycbj_match_state = %s, matched_ycbj_key = %s, matched_at = %s, meta_json = excluded.meta_json, updated_at = excluded.updated_at"""
            .formatted(keepMatched("ycbj_match_state"), keepMatched("matched_ycbj_key"), keepMatched("matched_at"));

    /** 库里已经对上矿上记录的，晚写回来的旧对象（补峰值那次没写成的）不能把它改回没对上（第十五轮 #15） */
    private static String keepMatched(String col) {
        return "CASE WHEN derived_alarm.ycbj_match_state IN ('MERGED', 'LATE_MERGED') AND excluded.ycbj_match_state NOT IN ('MERGED', 'LATE_MERGED')"
                + " THEN derived_alarm." + col + " ELSE excluded." + col + " END";
    }

    private static final Logger log = LoggerFactory.getLogger(DerivedAlarmStore.class);

    private final JdbcTemplate jdbc;
    private final LocalDb db;
    private final String ruleVersion;

    DerivedAlarmStore(LocalDb db, String ruleVersion) {
        this.db = db;
        this.jdbc = db.jdbc();
        this.ruleVersion = ruleVersion;
    }

    /**
     * 写一批（一个事务）；写成了给每条补上本机库的 id。写不进去（磁盘满、被锁住）整批抛出去，下一轮再写；
     * 是哪一条自己的内容不对（违反约束、缺东西）就一条条写：好的照样写进去，坏的记 ERROR、跳过——不然它一条能让这个库以后什么都写不进去（第十五轮 #21）。
     */
    void save(List<Derived> ds, long nowMs) {
        if (ds.isEmpty()) return;
        try {
            write(ds, nowMs);
            return;
        } catch (RuntimeException e) {
            if (!badRow(e)) throw e;
        }
        for (Derived d : ds) {
            try {
                write(List.of(d), nowMs);
            } catch (RuntimeException e) {
                if (!badRow(e)) throw e;
                log.error("平台判出的这条写不进本机库，跳过（别的照写）：{}（矿 {} 测点 {} 开始 {} 结束 {}）", d, d.mine, d.sensor, d.start, d.end, e);
            }
        }
    }

    /** 是这一行自己的内容不对（SQLite 约束错误 19，或拼参数时就出错），不是库写不进去 */
    private static boolean badRow(Throwable e) {
        boolean db = false;
        for (Throwable x = e; x != null; x = x.getCause()) {
            if (x instanceof SQLException s && (s.getErrorCode() & 0xff) == 19) return true;
            db |= x instanceof SQLException || x instanceof DataAccessException || x instanceof TransactionException;
        }
        return !db;
    }

    private void write(List<Derived> ds, long nowMs) {
        Map<Derived, Long> ids = new IdentityHashMap<>(); // 事务成了才补到对象上（没成的话库里没有这一行）
        db.tx().executeWithoutResult(st -> {
            for (Derived d : ds) {
                String targetKind = d.targetKind != null ? d.targetKind : "SENSOR";
                jdbc.update(UPSERT, d.uid, d.db, d.mine, d.sourceKind(), targetKind, d.sensor, d.groupId, d.memberCodes,
                        d.sensorType, nz(d.address), nz(d.unit), d.alarmType,
                        d.dir.name(), d.threshold, d.disThreshold, d.peak, fmt(d.peakTime), d.lastValue, DbTime.fmt(d.start), fmt(d.end),
                        fmt(d.lastSeen), ms(d.start), d.end == null ? null : ms(d.end), d.repeat, d.active ? "ACTIVE" : "ENDED",
                        d.closeReason, d.ycbj.name(), d.matchedKey, d.matchedAt == null ? null : ms(d.matchedAt), ruleVersion,
                        d.backfilled ? 1 : 0, fmt(d.slotStart), fmt(d.slotEnd), d.estimated ? 1 : 0, d.meta, nowMs, nowMs);
                if (d.id == null) ids.put(d, jdbc.queryForObject("SELECT id FROM derived_alarm WHERE event_uid = ?", Long.class, d.uid));
            }
        });
        ids.forEach((d, id) -> d.id = id);
    }

    /** 这个库近期的（from 以后开始的、还没结束的、from 以后才结束的——持续好几天的长报警刚恢复也要）：并进计数、对账时用 */
    List<Derived> loadSince(String dbKey, LocalDateTime from, SensorRules rules) {
        return jdbc.query("SELECT * FROM derived_alarm WHERE db_key = ? AND (state = 'ACTIVE' OR start_ms >= ? OR end_ms >= ?)",
                (rs, i) -> row(rs, rules), dbKey, ms(from), ms(from));
    }

    /** 这个测点 [from, to] 里有过的平台判出的（实时的、统计的；统计判的看要不要另算） */
    List<Derived> overlapping(String sensor, LocalDateTime from, LocalDateTime to, SensorRules rules) {
        return jdbc.query("SELECT * FROM derived_alarm WHERE sensor_code = ? AND start_ms <= ? AND (end_ms IS NULL OR end_ms >= ?)",
                (rs, i) -> row(rs, rules), sensor, ms(to), ms(from));
    }

    /** 一批矿在 [from, to] 里有过的、未对上矿上记录（PENDING / UNREPORTED）的平台判出报警，供 B/C/E/F 查询。 */
    List<Derived> loadUnmatchedRange(java.util.Collection<String> mines, LocalDateTime from, LocalDateTime to, SensorRules rules) {
        if (mines == null || mines.isEmpty()) return List.of();
        String marks = mines.stream().map(x -> "?").collect(java.util.stream.Collectors.joining(","));
        java.util.List<Object> params = new java.util.ArrayList<>(mines.size() + 2);
        params.addAll(mines);
        params.add(ms(to));
        params.add(ms(from));
        return jdbc.query("SELECT * FROM derived_alarm WHERE mine_code IN (" + marks + ")"
                + " AND ycbj_match_state IN ('PENDING', 'UNREPORTED', 'NOT_APPLICABLE')"
                + " AND start_ms <= ? AND (end_ms IS NULL OR end_ms >= ?) ORDER BY start_ms DESC",
                (rs, i) -> row(rs, rules), params.toArray());
    }

    /** 重启时接回来：这个库的实时判出的、还没结束的，结束了但还在等矿上报警记录的，和 endedSince 以后才结束的。 */
    List<Derived> loadOpen(String dbKey, LocalDateTime endedSince, SensorRules rules) {
        return jdbc.query("SELECT * FROM derived_alarm WHERE db_key = ? AND source_kind IN ('REALTIME_VALUE', 'REALTIME_STATUS')"
                + " AND (state = 'ACTIVE' OR ycbj_match_state = 'PENDING' OR end_ms >= ?)", (rs, i) -> row(rs, rules), dbKey, ms(endedSince));
    }

    /** 重启时接回局扇/主扇同停记录：未结束的与 endedSince 以后才结束的（3 分钟内再次同停续接同一次）。 */
    List<Derived> loadOpenPair(String dbKey, LocalDateTime endedSince, SensorRules rules) {
        return jdbc.query("SELECT * FROM derived_alarm WHERE db_key = ? AND source_kind IN ('PAIR_LOCAL_FAN', 'PAIR_MAIN_FAN')"
                + " AND (state = 'ACTIVE' OR end_ms >= ?)", (rs, i) -> row(rs, rules), dbKey, ms(endedSince));
    }

    /** 一批矿在 [from, to] 内发生过的局扇 / 主扇同停记录（供风机同停专区与每日简报查询）。 */
    List<Derived> loadPairRange(java.util.Collection<String> mines, LocalDateTime from, LocalDateTime to, SensorRules rules) {
        if (mines == null || mines.isEmpty()) return List.of();
        String marks = mines.stream().map(x -> "?").collect(java.util.stream.Collectors.joining(","));
        java.util.List<Object> params = new java.util.ArrayList<>(mines.size() + 2);
        params.addAll(mines);
        params.add(ms(to));
        params.add(ms(from));
        return jdbc.query("SELECT * FROM derived_alarm WHERE mine_code IN (" + marks + ")"
                + " AND source_kind IN ('PAIR_LOCAL_FAN', 'PAIR_MAIN_FAN')"
                + " AND start_ms <= ? AND (end_ms IS NULL OR end_ms >= ?) ORDER BY start_ms DESC",
                (rs, i) -> row(rs, rules), params.toArray());
    }

    private static Derived row(ResultSet rs, SensorRules rules) throws SQLException {
        String mine = rs.getString("mine_code"), type = rs.getString("sensor_type"), address = rs.getString("address");
        LocalDateTime start = DbTime.parse(rs.getString("start_time"));
        Derived d = new Derived(rs.getString("event_uid"), rs.getString("db_key"), mine, rs.getString("sensor_code"), type,
                rs.getString("alarm_type"), Dir.valueOf(rs.getString("limit_dir")), rules.envGas(mine, type, address), start, start);
        d.id = rs.getLong("id");
        d.address = address;
        d.unit = rs.getString("unit");
        d.threshold = num(rs, "threshold_val");
        d.disThreshold = num(rs, "dis_threshold");
        d.peak = num(rs, "peak_value");
        d.peakTime = DbTime.parse(rs.getString("peak_time"));
        d.lastValue = num(rs, "last_value");
        d.end = DbTime.parse(rs.getString("end_time"));
        d.lastSeen = DbTime.parse(rs.getString("last_seen_time"));
        if (d.lastSeen == null) d.lastSeen = start;
        d.repeat = rs.getInt("repeat_count");
        d.active = "ACTIVE".equals(rs.getString("state"));
        d.closeReason = rs.getString("close_reason");
        d.ycbj = Ycbj.valueOf(rs.getString("ycbj_match_state"));
        d.matchedKey = rs.getString("matched_ycbj_key");
        long at = rs.getLong("matched_at");
        if (!rs.wasNull()) d.matchedAt = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), DbTime.ZONE); // 不读回来的话，重启后再写一次就把它清空了
        d.backfilled = rs.getInt("backfilled") == 1;
        String src = rs.getString("source_kind");
        if ("STAT_EXTREME".equals(src) || "PAIR_LOCAL_FAN".equals(src) || "PAIR_MAIN_FAN".equals(src)) d.source = src;
        d.targetKind = rs.getString("target_kind");
        d.groupId = rs.getString("group_id");
        d.memberCodes = rs.getString("member_codes");
        d.slotStart = DbTime.parse(rs.getString("slot_start"));
        d.slotEnd = DbTime.parse(rs.getString("slot_end"));
        d.estimated = rs.getInt("duration_estimated") == 1;
        d.meta = rs.getString("meta_json");
        return d;
    }

    private static Double num(ResultSet rs, String col) throws SQLException {
        double v = rs.getDouble(col);
        return rs.wasNull() ? null : v;
    }

    private static String fmt(LocalDateTime t) {
        return t == null ? null : DbTime.fmt(t);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /** 这个库上次记下的"平台判定做到了哪"（库的时钟）；没记过是 null（第一次上线）。 */
    LocalDateTime watermark(String dbKey) {
        List<String> t = jdbc.queryForList("SELECT last_rt_db_time FROM collect_watermark WHERE db_key = ?", String.class, dbKey);
        return t.isEmpty() ? null : DbTime.parse(t.get(0));
    }

    /**
     * 记下"平台判定做到了哪"（每库一行，覆盖）。
     *
     * @param backfillTo 这次补算补到哪；null = 不改原来记的
     */
    void saveWatermark(String dbKey, LocalDateTime covered, long localMs, LocalDateTime backfillTo, long nowMs) {
        jdbc.update("""
                INSERT INTO collect_watermark (db_key, last_rt_db_time, last_rt_local_ms, last_backfill_to, updated_at) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(db_key) DO UPDATE SET last_rt_db_time = excluded.last_rt_db_time, last_rt_local_ms = excluded.last_rt_local_ms,
                  last_backfill_to = COALESCE(excluded.last_backfill_to, collect_watermark.last_backfill_to), updated_at = excluded.updated_at""",
                dbKey, DbTime.fmt(covered), localMs, fmt(backfillTo), nowMs);
    }

    /** 库时钟的时刻按北京时间换成毫秒（本机库按范围查用） */
    static long ms(LocalDateTime t) {
        return ZonedDateTime.of(t, DbTime.ZONE).toInstant().toEpochMilli();
    }
}
