package com.xkjt.aqjk.drill;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.xkjt.aqjk.drill.HistorySampler.RawPoint;
import com.xkjt.aqjk.drill.HistorySampler.StatPoint;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleDbs;
import com.xkjt.aqjk.oracle.Table;
import com.xkjt.aqjk.oracle.TableCatalog;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.screen.Rows;

/**
 * 下钻查询（B 测点历史、C 报警中心）的 Oracle 只读访问端口。
 * 所有查询全部经 {@link OracleDb#online} 执行（每库并发限流 3、排队 3 秒超时、单 SQL 限时 15 秒、显式只读事务），
 * 且每条 SQL 均已用 {@code tools/Plan.java} 在新疆 / 陕甘 / 托管三库核验执行计划。
 */
public interface DrillOraclePort {

    List<RawPoint> loadRawReadings(String dbKey, String mineCode, String sensorCode, LocalDateTime from, LocalDateTime to);

    List<StatPoint> loadStatReadings(String dbKey, String mineCode, String sensorCode, LocalDateTime from, LocalDateTime to);

    List<Rows.Alarm> loadSensorAlarms(String dbKey, String sensorCode, LocalDateTime from, LocalDateTime to);

    List<Rows.Alarm> loadMinesAlarms(String dbKey, List<String> mineCodes, LocalDateTime from, LocalDateTime to);

    /** 批量加载指定矿集合与时间段的甲烷/CO 5 分钟统计（供 F0 突变试算定时巡检，走 STARTTIME 索引）。 */
    default List<Rows.Stat> loadGasStats(String dbKey, List<String> mineCodes, LocalDateTime from, LocalDateTime to) {
        return List.of();
    }

    @Component
    final class OracleImpl implements DrillOraclePort {

        private static final String GUOJIAHE_MINE = "610301006605";
        private static final Duration MIDNIGHT_SPILL = Duration.ofMinutes(30);

        private static final String RAW_SQL = "select /*+ INDEX(m (SENSOR_CODE)) */ m.UPDATETIME, m.STATUS, m.SENSOR_VALUE"
                + " from %s m where m.SENSOR_CODE = ? and m.UPDATETIME >= ? and m.UPDATETIME < ? order by m.UPDATETIME";

        private static final String STAT_SQL = "select /*+ INDEX(t (SENSOR_CODE)) */ t.STARTTIME, t.ENDTIME, t.MAX_VALUE, t.MAXTIME,"
                + " t.MIN_VALUE, t.MINTIME, t.AVERAGE from %s t"
                + " where t.SENSOR_CODE = ? and t.STARTTIME >= ? and t.STARTTIME < ? order by t.STARTTIME";

        private static final String ALARM_COLS = "a.ID, a.SENSOR_CODE, a.MINE_CODE, a.SENSOR_ADDRESS, a.SENSOR_VALUE_UNIT,"
                + " a.EXCEPTION_TYPE, a.STARTTIME, a.ENDTIME, a.MAX_VALUE, a.UPDATETIME, a.MIN_VALUE,"
                + " a.REASON, a.HANDLE, a.ADDTIME, a.ADDPEOPLE";

        private static final String SENSOR_ALARM_SQL = "select /*+ INDEX(a (SENSOR_CODE)) */ " + ALARM_COLS
                + " from %s a where a.SENSOR_CODE = ? and ((a.STARTTIME >= ? and a.STARTTIME < ?)"
                + " or (a.ENDTIME is not null and a.ENDTIME >= ? and a.STARTTIME < ?)"
                + " or (a.ENDTIME is null and a.STARTTIME < ?))";

        private static final String MINES_ALARM_SQL = "select /*+ FULL(a) */ " + ALARM_COLS
                + " from %s a where a.MINE_CODE in (%s) and ((a.STARTTIME >= ? and a.STARTTIME < ?)"
                + " or (a.ENDTIME is not null and a.ENDTIME >= ? and a.STARTTIME < ?)"
                + " or (a.ENDTIME is null and a.STARTTIME < ?))";

        private static final String GAS_STATS_SQL = "select /*+ INDEX(t (STARTTIME)) */ t.SENSOR_CODE, t.MINE_CODE,"
                + " t.STARTTIME, t.ENDTIME, t.MAX_VALUE, t.MAXTIME, t.MIN_VALUE, t.MINTIME, t.AVERAGE from %s t"
                + " where t.STARTTIME >= ? and t.STARTTIME < ? and t.MINE_CODE in (%s)"
                + " and substr(t.SENSOR_CODE, 17, 4) in ('0001','0011','0043','0044','0004')";

        private final OracleDbs dbs;

        public OracleImpl(OracleDbs dbs) {
            this.dbs = dbs;
        }

        @Override
        public List<RawPoint> loadRawReadings(String dbKey, String mineCode, String sensorCode, LocalDateTime from, LocalDateTime to) {
            OracleDb db = dbs.get(dbKey);
            TableCatalog tc = db.tables();
            if (!tc.loaded()) return List.of();
            List<TableCatalog.Part> parts = tc.split(Family.SENSOR_MONITOR, from, to);
            boolean guojiahe = GUOJIAHE_MINE.equals(mineCode);
            return db.online("测点历史日表", s -> {
                List<RawPoint> out = new ArrayList<>();
                for (TableCatalog.Part part : parts) {
                    if (!part.exists()) continue;
                    s.each(RAW_SQL.formatted(part.table().name()), rs -> {
                        LocalDateTime t = DbTime.parse(rs.getString(1));
                        if (t == null) return;
                        int st = rs.getInt(2);
                        int status = rs.wasNull() ? 0 : st;
                        String rawVal = trim(rs.getString(3));
                        out.add(new RawPoint(t, parseNum(rawVal), rawVal, status, false));
                    }, sensorCode, part.from(), part.to());
                }
                if (!guojiahe) return out;
                // 郭家河跨零点补偿：若查询覆盖某日 00:00～00:30，顺带回看前一日日表并去重归并
                List<RawPoint> spill = new ArrayList<>();
                LocalDate d = from.toLocalDate();
                LocalDate last = to.minusNanos(1).toLocalDate();
                while (!d.isAfter(last)) {
                    LocalDateTime ws = d.atStartOfDay();
                    LocalDateTime we = ws.plus(MIDNIGHT_SPILL);
                    LocalDateTime a = from.isAfter(ws) ? from : ws;
                    LocalDateTime b = to.isBefore(we) ? to : we;
                    if (b.isAfter(a)) {
                        Optional<Table> prevTable = tc.at(Family.SENSOR_MONITOR, d.minusDays(1).atStartOfDay());
                        if (prevTable.isPresent()) {
                            s.each(RAW_SQL.formatted(prevTable.get().name()), rs -> {
                                LocalDateTime t = DbTime.parse(rs.getString(1));
                                if (t == null) return;
                                int st = rs.getInt(2);
                                int status = rs.wasNull() ? 0 : st;
                                String rawVal = trim(rs.getString(3));
                                spill.add(new RawPoint(t, parseNum(rawVal), rawVal, status, false));
                            }, sensorCode, DbTime.fmt(a), DbTime.fmt(b));
                        }
                    }
                    d = d.plusDays(1);
                }
                if (spill.isEmpty()) return out;
                Set<RawPoint> unique = new LinkedHashSet<>(out.size() + spill.size());
                unique.addAll(out);
                unique.addAll(spill);
                List<RawPoint> merged = new ArrayList<>(unique);
                merged.sort(Comparator.comparing(RawPoint::time));
                return merged;
            });
        }

        @Override
        public List<StatPoint> loadStatReadings(String dbKey, String mineCode, String sensorCode, LocalDateTime from, LocalDateTime to) {
            OracleDb db = dbs.get(dbKey);
            TableCatalog tc = db.tables();
            if (!tc.loaded()) return List.of();
            // 玉华 5 分钟统计整体偏晚 5 分钟，多向后查 10 分钟以便回调对齐后不缺右端
            LocalDateTime queryTo = HistorySampler.YUHUA_MINE.equals(mineCode) ? to.plusMinutes(10) : to;
            List<TableCatalog.Part> parts = tc.split(Family.SENSOR_STATISTIC, from, queryTo);
            return db.online("测点历史统计", s -> {
                List<StatPoint> out = new ArrayList<>();
                for (TableCatalog.Part part : parts) {
                    if (!part.exists()) continue;
                    s.each(STAT_SQL.formatted(part.table().name()), rs -> {
                        LocalDateTime st = DbTime.parse(rs.getString(1));
                        if (st == null) return;
                        out.add(new StatPoint(st, DbTime.parse(rs.getString(2)), num(rs, 3), num(rs, 7), num(rs, 5),
                                DbTime.parse(rs.getString(4)), DbTime.parse(rs.getString(6)), false, null, false));
                    }, sensorCode, part.from(), part.to());
                }
                return out;
            });
        }

        @Override
        public List<Rows.Alarm> loadSensorAlarms(String dbKey, String sensorCode, LocalDateTime from, LocalDateTime to) {
            OracleDb db = dbs.get(dbKey);
            TableCatalog tc = db.tables();
            if (!tc.loaded()) return List.of();
            List<Table> tables = alarmTables(tc, from, to);
            if (tables.isEmpty()) return List.of();
            String f = DbTime.fmt(from), t = DbTime.fmt(to);
            return db.online("测点历史报警", s -> {
                List<Rows.Alarm> out = new ArrayList<>();
                for (Table tbl : tables) {
                    s.each(SENSOR_ALARM_SQL.formatted(tbl.name()), rs -> addAlarm(rs, out),
                            sensorCode, f, t, f, t, t);
                }
                return out;
            });
        }

        @Override
        public List<Rows.Alarm> loadMinesAlarms(String dbKey, List<String> mineCodes, LocalDateTime from, LocalDateTime to) {
            if (mineCodes == null || mineCodes.isEmpty()) return List.of();
            OracleDb db = dbs.get(dbKey);
            TableCatalog tc = db.tables();
            if (!tc.loaded()) return List.of();
            List<Table> tables = alarmTables(tc, from, to);
            if (tables.isEmpty()) return List.of();
            String marks = mineCodes.stream().map(c -> "?").collect(Collectors.joining(","));
            String f = DbTime.fmt(from), t = DbTime.fmt(to);
            Object[] params = new Object[mineCodes.size() + 5];
            for (int i = 0; i < mineCodes.size(); i++) params[i] = mineCodes.get(i);
            params[mineCodes.size()] = f;
            params[mineCodes.size() + 1] = t;
            params[mineCodes.size() + 2] = f;
            params[mineCodes.size() + 3] = t;
            params[mineCodes.size() + 4] = t;
            return db.online("报警中心", s -> {
                List<Rows.Alarm> out = new ArrayList<>();
                for (Table tbl : tables) {
                    s.each(MINES_ALARM_SQL.formatted(tbl.name(), marks), rs -> addAlarm(rs, out), params);
                }
                return out;
            });
        }

        @Override
        public List<Rows.Stat> loadGasStats(String dbKey, List<String> mineCodes, LocalDateTime from, LocalDateTime to) {
            if (mineCodes == null || mineCodes.isEmpty()) return List.of();
            OracleDb db = dbs.get(dbKey);
            TableCatalog tc = db.tables();
            if (!tc.loaded()) return List.of();
            List<TableCatalog.Part> parts = tc.split(Family.SENSOR_STATISTIC, from, to);
            if (parts.isEmpty()) return List.of();
            String marks = mineCodes.stream().map(c -> "?").collect(Collectors.joining(","));
            return db.online("F0突变试算统计", s -> {
                List<Rows.Stat> out = new ArrayList<>();
                for (TableCatalog.Part part : parts) {
                    if (!part.exists()) continue;
                    Object[] params = new Object[mineCodes.size() + 2];
                    params[0] = part.from();
                    params[1] = part.to();
                    for (int i = 0; i < mineCodes.size(); i++) params[i + 2] = mineCodes.get(i);
                    s.each(GAS_STATS_SQL.formatted(part.table().name(), marks), rs -> {
                        LocalDateTime st = DbTime.parse(rs.getString(3));
                        if (st == null) return;
                        out.add(new Rows.Stat(rs.getString(1), rs.getString(2), st, DbTime.parse(rs.getString(4)),
                                num(rs, 5), DbTime.parse(rs.getString(6)), num(rs, 7), DbTime.parse(rs.getString(8)),
                                num(rs, 9)));
                    }, params);
                }
                return out;
            });
        }

        private static List<Table> alarmTables(TableCatalog tc, LocalDateTime from, LocalDateTime to) {
            List<Table> out = new ArrayList<>();
            int yStart = from.minusDays(1).getYear();
            int yEnd = to.plusDays(1).getYear();
            for (int y = yStart; y <= yEnd; y++) {
                tc.at(Family.SENSOR_ALARM, LocalDateTime.of(y, 1, 1, 0, 0)).ifPresent(out::add);
            }
            return out;
        }

        private static void addAlarm(ResultSet rs, List<Rows.Alarm> out) throws SQLException {
            LocalDateTime start = DbTime.parse(rs.getString(7));
            if (start == null) return;
            String endRaw = trim(rs.getString(8));
            boolean ended = endRaw != null;
            LocalDateTime end = ended ? DbTime.parse(endRaw) : null;
            out.add(new Rows.Alarm(rs.getString(1), rs.getString(2), rs.getString(3), trim(rs.getString(4)),
                    trim(rs.getString(5)), trim(rs.getString(6)), start, end, ended, num(rs, 9),
                    trim(rs.getString(10)), num(rs, 11), trim(rs.getString(12)), trim(rs.getString(13)),
                    DbTime.parse(rs.getString(14)), trim(rs.getString(15))));
        }

        private static Double num(ResultSet rs, int idx) throws SQLException {
            BigDecimal bd = rs.getBigDecimal(idx);
            return bd == null ? null : bd.doubleValue();
        }

        private static Double parseNum(String s) {
            if (s == null) return null;
            try {
                double d = Double.parseDouble(s);
                return Double.isFinite(d) ? d : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private static String trim(String s) {
            if (s == null) return null;
            String t = s.trim();
            return t.isEmpty() ? null : t;
        }
    }
}
