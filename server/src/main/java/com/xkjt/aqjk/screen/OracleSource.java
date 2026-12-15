package com.xkjt.aqjk.screen;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.QueryKind;
import com.xkjt.aqjk.oracle.ReadSession;
import com.xkjt.aqjk.oracle.Table;
import com.xkjt.aqjk.oracle.TableCatalog;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Station;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 从一个 Oracle 库取数（只读，A2 的 {@link OracleDb}）。每条 SQL 上线前都用 tools/Plan.java 在三个库看过执行计划（改版计划 A3"12-10 晚查库新发现"）：
 * 新疆库没统计信息，不写提示会走 MINE_CODE 索引把整年 / 整月回表，所以报警增量、5 分钟统计写死按列的索引提示。
 * 每个库里都有别的矿的旧数据，SQL 一律带 {@code MINE_CODE in (这个库展示的矿)}。
 */
final class OracleSource implements Source {

    static final String NOW_SQL = "select to_char(sysdate, 'yyyy-mm-dd hh24:mi:ss') from dual";

    /**
     * 有效测点：要用的列。陕甘、托管全表扫（500 块以内），新疆走 IDX_SENSOR_INFO_FILTER。
     * 报警下限、解除值、断电值、值类型是实时值判报警用的（12-11 加，三个库看过执行计划，和加之前一样）。
     */
    static final String SENSORS_SQL = "select SENSOR_CODE, MINE_CODE, STATION_CODE, SENSOR_TYPE, SENSOR_ADDRESS, ALARM_MAX, SENSOR_VALUE_UNIT,"
            + " SENSOR_VALUE_NUM, SENSOR_VALUE_OTHER, WARN_STATUS, SENSOR_STATUS10, UPDATETIME_VALUE, ON_DES, OFF_DES,"
            + " ALARM_MIN, DIS_ALARM_MAX, DIS_ALARM_MIN, CUTOFF_MAX, SENSOR_VALUE_TYPE, RECOVER_MAX, RELATE from %s"
            + " where IS_VALID = 'Y' and IS_NEW = 'Y' and MINE_CODE in (%s)";

    /** 有效分站信息（小表，随实时一轮一起读进内存缓存，单矿页零额外查库；已用 tools/Plan.java 核过三库计划）。 */
    static final String STATIONS_SQL = "select STATION_CODE, MINE_CODE, STATION_ADDRESS, STATION_STATUS, STATION_POWER_STATUS, UPDATETIME_VALUE"
            + " from %s where IS_VALID = 'Y' and IS_NEW = 'Y' and MINE_CODE in (%s)";

    static final String MINES_SQL = "select MINE_CODE, LAST_TIME_SERVER from %s where MINE_CODE in (%s)";

    private static final String ALARM_COLS = "a.ID, a.SENSOR_CODE, a.MINE_CODE, a.SENSOR_ADDRESS, a.SENSOR_VALUE_UNIT, a.EXCEPTION_TYPE,"
            + " a.STARTTIME, a.ENDTIME, a.MAX_VALUE, a.UPDATETIME, a.MIN_VALUE, a.REASON, a.HANDLE, a.ADDTIME, a.ADDPEOPLE";

    /**
     * 报警增量：按 UPDATETIME 索引取。上限是常量 {@link #UPDATETIME_MAX}：挡掉被旧系统"处置"功能写成"管理员""admin"的行
     * （字母、中文都排在数字后面，不挡的话每次都取到），又不会把时钟快了一天以上的矿漏掉（第十一轮 #3）。
     */
    static final String ALARM_INC_SQL = "select /*+ INDEX(a (UPDATETIME)) */ " + ALARM_COLS + " from %s a"
            + " where a.UPDATETIME >= ? and a.UPDATETIME < ? and a.MINE_CODE in (%s)";

    /** 报警全量（启动、每 30 分钟对账）：开始时间、结束时间都没索引，整表扫一遍（2,600 块左右）。 */
    static final String ALARM_FULL_SQL = "select /*+ FULL(a) */ " + ALARM_COLS + " from %s a"
            + " where a.MINE_CODE in (%s) and (a.STARTTIME >= ? or a.ENDTIME is null)";

    /**
     * 5 分钟统计：按 STARTTIME 索引取一段。统计表的 UPDATETIME 是矿上文件里的时间，看不出晚到的，所以按开始时间回看。
     * 全部模拟量（统计判报警用，12-11 起）：半小时一个库 4 千～7 千行，三个库看过执行计划（STARTTIME 索引范围扫）。
     */
    static final String STATS_SQL = "select /*+ INDEX(t (STARTTIME)) */ t.SENSOR_CODE, t.MINE_CODE, t.STARTTIME, t.ENDTIME, t.MAX_VALUE,"
            + " t.MAXTIME, t.MIN_VALUE, t.MINTIME, t.AVERAGE from %s t where t.STARTTIME >= ? and t.STARTTIME < ? and t.MINE_CODE in (%s)";

    /**
     * 只要甲烷、CO 测点（启动时补 24 小时曲线用）：统计表没有类型列，测点编码第 17～20 位就是类型（三个库的有效测点全部对得上），
     * 在库里先挑掉别的，少传三分之二。
     */
    static final String GAS_STATS_SQL = STATS_SQL + " and substr(t.SENSOR_CODE, 17, 4) in (%s)";

    /** 一个测点一段时间的实时读数（日表按测点索引，三个库看过执行计划；新疆库没统计信息，靠提示走测点索引）。 */
    static final String READINGS_SQL = "select /*+ INDEX(m (SENSOR_CODE)) */ m.UPDATETIME, m.STATUS, m.SENSOR_VALUE from %s m"
            + " where m.SENSOR_CODE = ? and m.UPDATETIME >= ? and m.UPDATETIME < ? order by m.UPDATETIME";

    /** 一段时间里这个库展示的矿的全部实时读数（停机补算，5 分钟一段；三个库看过执行计划，走 UPDATETIME 索引）。 */
    static final String MONITOR_SQL = "select /*+ INDEX(m (UPDATETIME)) */ m.SENSOR_CODE, m.UPDATETIME, m.STATUS, m.SENSOR_VALUE from %s m"
            + " where m.UPDATETIME >= ? and m.UPDATETIME < ? and m.MINE_CODE in (%s)";

    /** 一段时间里单个矿的实时读数（单矿断传恢复补算，5 分钟一段，走 UPDATETIME 索引）。 */
    static final String MONITOR_MINE_SQL = "select /*+ INDEX(m (UPDATETIME)) */ m.SENSOR_CODE, m.UPDATETIME, m.STATUS, m.SENSOR_VALUE from %s m"
            + " where m.UPDATETIME >= ? and m.UPDATETIME < ? and m.MINE_CODE = ?";

    /** 郭家河矿井编码：每天零点后约有 65 条读数因分批延迟落入前一天的日表，查询跨零点时段时需顺带回看前一日表。 */
    static final String GUOJIAHE_MINE = "610301006605";
    /** 郭家河跨零点溢写窗口（00:00:00～00:30:00）。 */
    static final Duration GUOJIAHE_MIDNIGHT_SPILL = Duration.ofMinutes(30);

    static final String UPDATETIME_MAX = "2999-12-31 23:59:59";

    private final OracleDb db;
    private final List<String> mineCodes;
    private final String marks;
    private final int windowDays;
    private final List<String> gasTypes;

    /** @param gasTypes 这个库的矿算甲烷、CO 的传感器类型（补 24 小时曲线时 5 分钟统计只取这些） */
    OracleSource(OracleDb db, List<Mine> mines, int windowDays, List<String> gasTypes) {
        this.db = db;
        this.mineCodes = mines.stream().map(Mine::code).toList();
        this.marks = mineCodes.stream().map(c -> "?").collect(Collectors.joining(","));
        this.windowDays = windowDays;
        this.gasTypes = List.copyOf(gasTypes);
        if (gasTypes.isEmpty()) throw new IllegalArgumentException("没有甲烷、CO 类型");
        if (mineCodes.isEmpty()) throw new IllegalArgumentException(db.name() + "没有要展示的矿");
    }

    @Override
    public Realtime realtime(LocalDateTime alarmSince) {
        TableCatalog tc = db.tables();
        Table sensorInfo = tc.fixed(TableCatalog.SENSOR_INFO);
        Table mineInfo = tc.fixed(TableCatalog.MINE_INFO);
        Optional<Table> stationInfo = tc.hasFixed(TableCatalog.STATION_INFO) ? Optional.of(tc.fixed(TableCatalog.STATION_INFO)) : Optional.empty();
        return db.read(QueryKind.REALTIME, "实时", s -> {
            LocalDateTime now = now(s);
            Map<String, LocalDateTime> last = new HashMap<>();
            s.each(MINES_SQL.formatted(mineInfo.name(), marks), rs -> last.put(rs.getString(1), DbTime.parse(rs.getString(2))),
                    mineCodes.toArray());
            List<Sensor> sensors = s.list(SENSORS_SQL.formatted(sensorInfo.name(), marks), OracleSource::sensor, mineCodes.toArray());
            List<Station> stations = stationInfo.isPresent()
                    ? s.list(STATIONS_SQL.formatted(stationInfo.get().name(), marks), OracleSource::station, mineCodes.toArray())
                    : List.of();
            List<Alarm> changes = null;
            DbException alarmError = null;
            if (alarmSince != null) {
                // 同一个只读事务（和实时表看到的是同一时刻），但单独限时（增量那一档）、单独接住：报警这边出错只记报警一类，实时表照样用
                ReadSession inc = s.withTimeout(db.timeoutSeconds(QueryKind.INCREMENTAL));
                try {
                    List<Alarm> rows = new ArrayList<>();
                    for (Table t : alarmTables(now)) {
                        Object[] params = params(DbTime.fmt(alarmSince), UPDATETIME_MAX, List.of());
                        inc.each(ALARM_INC_SQL.formatted(t.name(), marks), alarmInto(rows), params);
                    }
                    changes = rows;
                } catch (DbException e) {
                    alarmError = e;
                } catch (SQLException e) {
                    alarmError = new DbException(db.key(), DbException.kindOf(e), db.name() + "「报警增量」：" + DbException.oneLine(e), e);
                }
            }
            return new Realtime(now, last, sensors, stations, changes, alarmError);
        });
    }

    @Override
    public AlarmLoad alarmsFull(LocalDateTime windowStart) {
        return db.read(QueryKind.INCREMENTAL, "报警全量", s -> {
            LocalDateTime now = now(s);
            List<Alarm> rows = new ArrayList<>();
            for (Table t : alarmTables(now)) {
                Object[] params = new Object[mineCodes.size() + 1];
                for (int i = 0; i < mineCodes.size(); i++) params[i] = mineCodes.get(i);
                params[mineCodes.size()] = DbTime.fmt(windowStart);
                s.each(ALARM_FULL_SQL.formatted(t.name(), marks), alarmInto(rows), params);
            }
            return new AlarmLoad(now, rows);
        });
    }

    @Override
    public List<Stat> stats(LocalDateTime from, LocalDateTime to, boolean gasOnly) {
        List<TableCatalog.Part> parts = db.tables().split(Family.SENSOR_STATISTIC, from, to);
        // "现在"所在月的统计表看不到算出错（第十一轮 #19：不能悄悄当成"这段没数据"、还标成功）；更早的月份看不到就跳过
        String missing = missingCurrent(parts, to.minusMinutes(5));
        if (missing != null)
            throw new DbException(db.key(), DbException.Kind.MISSING_TABLE, db.name() + "看不到这个月的 5 分钟统计表 " + missing);
        String typeMarks = gasTypes.stream().map(x -> "?").collect(Collectors.joining(","));
        return db.read(QueryKind.INCREMENTAL, "5 分钟统计", s -> {
            List<Stat> out = new ArrayList<>();
            for (TableCatalog.Part part : parts) {
                if (!part.exists()) continue; // 以前月份的表没有：这段没有数据
                String sql = gasOnly ? GAS_STATS_SQL.formatted(part.table().name(), marks, typeMarks)
                        : STATS_SQL.formatted(part.table().name(), marks);
                Object[] p = params(part.from(), part.to(), gasOnly ? gasTypes : List.of());
                s.each(sql, rs -> {
                    LocalDateTime start = DbTime.parse(rs.getString(3));
                    if (start == null) return;
                    out.add(new Stat(rs.getString(1), rs.getString(2), start, DbTime.parse(rs.getString(4)), num(rs, 5),
                            DbTime.parse(rs.getString(6)), num(rs, 7), DbTime.parse(rs.getString(8)), num(rs, 9)));
                }, p);
            }
            return out;
        });
    }

    @Override
    public List<Reading> readings(String sensorCode, LocalDateTime from, LocalDateTime to) {
        List<TableCatalog.Part> parts = db.tables().split(Family.SENSOR_MONITOR, from, to);
        String missing = missingCurrent(parts, to.minusSeconds(1));
        if (missing != null)
            throw new DbException(db.key(), DbException.Kind.MISSING_TABLE, db.name() + "看不到实时日表 " + missing);
        boolean guojiahe = isGuojiaheSensor(sensorCode);
        return db.read(QueryKind.INCREMENTAL, "实时读数", s -> {
            List<Reading> out = new ArrayList<>();
            for (TableCatalog.Part part : parts) {
                if (!part.exists()) continue;
                s.each(READINGS_SQL.formatted(part.table().name()), rs -> {
                    LocalDateTime t = DbTime.parse(rs.getString(1));
                    if (t == null) return;
                    int st = rs.getInt(2);
                    out.add(new Reading(t, rs.wasNull() ? 0 : st, trim(rs.getString(3))));
                }, sensorCode, part.from(), part.to());
            }
            if (!guojiahe) return out;
            // 郭家河跨零点补偿：若 [from, to) 触及任一自然日的 00:00:00～00:30:00，额外读取前一日日表并按时间去重归并
            List<Reading> spill = new ArrayList<>();
            for (MidnightWindow w : midnightWindows(from, to)) {
                Optional<Table> prevTable = db.tables().at(Family.SENSOR_MONITOR, w.prevDay().atStartOfDay());
                if (prevTable.isEmpty()) continue;
                s.each(READINGS_SQL.formatted(prevTable.get().name()), rs -> {
                    LocalDateTime t = DbTime.parse(rs.getString(1));
                    if (t == null) return;
                    int st = rs.getInt(2);
                    spill.add(new Reading(t, rs.wasNull() ? 0 : st, trim(rs.getString(3))));
                }, sensorCode, DbTime.fmt(w.from()), DbTime.fmt(w.to()));
            }
            return spill.isEmpty() ? out : mergeReadings(out, spill);
        });
    }

    @Override
    public List<Monitor> monitor(LocalDateTime from, LocalDateTime to) {
        List<TableCatalog.Part> parts = db.tables().split(Family.SENSOR_MONITOR, from, to);
        String missing = missingCurrent(parts, to.minusSeconds(1));
        if (missing != null)
            throw new DbException(db.key(), DbException.Kind.MISSING_TABLE, db.name() + "看不到实时日表 " + missing);
        return db.read(QueryKind.INCREMENTAL, "日表补算", s -> {
            List<Monitor> out = new ArrayList<>();
            for (TableCatalog.Part part : parts) {
                if (!part.exists()) continue;
                s.each(MONITOR_SQL.formatted(part.table().name(), marks), rs -> {
                    String code = rs.getString(1);
                    LocalDateTime t = DbTime.parse(rs.getString(2));
                    if (code == null || t == null) return;
                    int st = rs.getInt(3);
                    out.add(new Monitor(code, t, rs.wasNull() ? 0 : st, trim(rs.getString(4))));
                }, params(part.from(), part.to(), List.of()));
            }
            return out;
        });
    }

    @Override
    public List<Monitor> monitorForMine(String mineCode, LocalDateTime from, LocalDateTime to) {
        List<TableCatalog.Part> parts = db.tables().split(Family.SENSOR_MONITOR, from, to);
        String missing = missingCurrent(parts, to.minusSeconds(1));
        if (missing != null)
            throw new DbException(db.key(), DbException.Kind.MISSING_TABLE, db.name() + "看不到实时日表 " + missing);
        boolean guojiahe = GUOJIAHE_MINE.equals(mineCode);
        return db.read(QueryKind.INCREMENTAL, "单矿补算", s -> {
            List<Monitor> out = new ArrayList<>();
            for (TableCatalog.Part part : parts) {
                if (!part.exists()) continue;
                s.each(MONITOR_MINE_SQL.formatted(part.table().name()), rs -> {
                    String code = rs.getString(1);
                    LocalDateTime t = DbTime.parse(rs.getString(2));
                    if (code == null || t == null) return;
                    int st = rs.getInt(3);
                    out.add(new Monitor(code, t, rs.wasNull() ? 0 : st, trim(rs.getString(4))));
                }, part.from(), part.to(), mineCode);
            }
            if (guojiahe) {
                List<Monitor> spill = new ArrayList<>();
                for (MidnightWindow w : midnightWindows(from, to)) {
                    Optional<Table> prevTable = db.tables().at(Family.SENSOR_MONITOR, w.prevDay().atStartOfDay());
                    if (prevTable.isEmpty()) continue;
                    s.each(MONITOR_MINE_SQL.formatted(prevTable.get().name()), rs -> {
                        String code = rs.getString(1);
                        LocalDateTime t = DbTime.parse(rs.getString(2));
                        if (code == null || t == null) return;
                        int st = rs.getInt(3);
                        spill.add(new Monitor(code, t, rs.wasNull() ? 0 : st, trim(rs.getString(4))));
                    }, DbTime.fmt(w.from()), DbTime.fmt(w.to()), mineCode);
                }
                if (!spill.isEmpty()) return mergeMonitors(out, spill);
            }
            return out;
        });
    }

    /** 跨零点溢写窗口：目标查询区间与 day 的 [00:00:00, 00:30:00) 的交集，对应前一日表 prevDay。 */
    record MidnightWindow(LocalDate prevDay, LocalDateTime from, LocalDateTime to) {}

    static boolean isGuojiaheSensor(String sensorCode) {
        return sensorCode != null && sensorCode.startsWith(GUOJIAHE_MINE);
    }

    /** 计算 [from, to) 中落在每日 00:00:00～00:30:00 的子窗口，用于郭家河前一日表补偿查询。 */
    static List<MidnightWindow> midnightWindows(LocalDateTime from, LocalDateTime to) {
        if (from == null || to == null || !to.isAfter(from)) return List.of();
        List<MidnightWindow> out = new ArrayList<>();
        LocalDate d = from.toLocalDate();
        LocalDate last = to.minusNanos(1).toLocalDate();
        while (!d.isAfter(last)) {
            LocalDateTime winStart = d.atStartOfDay();
            LocalDateTime winEnd = winStart.plus(GUOJIAHE_MIDNIGHT_SPILL);
            LocalDateTime a = from.isAfter(winStart) ? from : winStart;
            LocalDateTime b = to.isBefore(winEnd) ? to : winEnd;
            if (b.isAfter(a)) out.add(new MidnightWindow(d.minusDays(1), a, b));
            d = d.plusDays(1);
        }
        return out;
    }

    /** 合并当日与前一日溢写读数，按 (time, status, value) 去重并按时间升序返回。 */
    static List<Reading> mergeReadings(List<Reading> primary, List<Reading> spillover) {
        Set<Reading> unique = new LinkedHashSet<>(primary.size() + spillover.size());
        unique.addAll(primary);
        unique.addAll(spillover);
        List<Reading> merged = new ArrayList<>(unique);
        merged.sort(Comparator.comparing(Reading::time));
        return merged;
    }

    /** 合并当日与前一日溢写整矿读数，按 (sensor, time, status, value) 去重并按时间升序返回。 */
    static List<Monitor> mergeMonitors(List<Monitor> primary, List<Monitor> spillover) {
        Set<Monitor> unique = new LinkedHashSet<>(primary.size() + spillover.size());
        unique.addAll(primary);
        unique.addAll(spillover);
        List<Monitor> merged = new ArrayList<>(unique);
        merged.sort(Comparator.comparing(Monitor::time).thenComparing(Monitor::sensor));
        return merged;
    }

    /**
     * 报警要查哪几张年表：从内存窗口开始那年到"库时钟 + 1 天"那年（1 月初窗口跨年时连上一年的表；12-31 深夜时钟快的矿的报警
     * 已经进了明年的表，第十一轮 #2）。今年的表看不到算出错（解析程序没建表或没授权，不能悄悄当成"没有报警"）；别的年看不到就跳过。
     */
    private List<Table> alarmTables(LocalDateTime now) {
        TableCatalog tc = db.tables();
        List<Table> out = new ArrayList<>();
        for (int y : alarmYears(now, windowDays)) {
            Optional<Table> t = tc.at(Family.SENSOR_ALARM, LocalDateTime.of(y, 1, 1, 0, 0));
            if (t.isPresent()) out.add(t.get());
            else if (y == now.getYear())
                throw new DbException(db.key(), DbException.Kind.MISSING_TABLE, db.name() + "看不到今年的报警表 SENSOR_ALARM_" + y);
        }
        return out;
    }

    /** 拆出来的几段里，含 current 那一刻的那段表不在名单上时返回它的表名；都在（或缺的是以前月份的）返回 null。 */
    static String missingCurrent(List<TableCatalog.Part> parts, LocalDateTime current) {
        for (TableCatalog.Part part : parts)
            if (!part.exists() && !DbTime.parse(part.from()).isAfter(current) && DbTime.parse(part.to()).isAfter(current))
                return part.name();
        return null;
    }

    /** 报警要查哪几年的表：内存窗口开始那天所在的年到"库时钟 + 1 天"所在的年（窗口按天取整，和采集器一样）。 */
    static List<Integer> alarmYears(LocalDateTime now, int windowDays) {
        List<Integer> ys = new ArrayList<>();
        for (int y = now.toLocalDate().minusDays(windowDays).getYear(); y <= now.plusDays(1).getYear(); y++) ys.add(y);
        return ys;
    }

    /** 时间参数在前、矿编码在后，再后面是别的（类型）。 */
    private Object[] params(String a, String b, List<String> more) {
        List<Object> p = new ArrayList<>(mineCodes.size() + 2 + more.size());
        p.add(a);
        p.add(b);
        p.addAll(mineCodes);
        p.addAll(more);
        return p.toArray();
    }

    private LocalDateTime now(ReadSession s) throws SQLException {
        List<String> r = s.list(NOW_SQL, rs -> rs.getString(1));
        LocalDateTime t = r.isEmpty() ? null : DbTime.parse(r.get(0));
        if (t == null) throw new DbException(db.key(), DbException.Kind.SQL, db.name() + "取不到库的时钟");
        return t;
    }

    private static ReadSession.RowCallback alarmInto(List<Alarm> out) {
        return rs -> {
            LocalDateTime start = DbTime.parse(rs.getString(7));
            if (start == null) return; // 开始时间读不出来的行不要
            String endRaw = trim(rs.getString(8));
            boolean ended = endRaw != null;
            LocalDateTime end = ended ? DbTime.parse(endRaw) : null;
            out.add(new Alarm(rs.getString(1), rs.getString(2), rs.getString(3), trim(rs.getString(4)), trim(rs.getString(5)),
                    trim(rs.getString(6)), start, end, ended, num(rs, 9), trim(rs.getString(10)), num(rs, 11),
                    trim(rs.getString(12)), trim(rs.getString(13)), DbTime.parse(rs.getString(14)), trim(rs.getString(15))));
        };
    }

    private static Sensor sensor(ResultSet rs) throws SQLException {
        int status = rs.getInt(11);
        if (rs.wasNull()) status = 0;
        return new Sensor(rs.getString(1), rs.getString(2), trim(rs.getString(3)), trim(rs.getString(4)), trim(rs.getString(5)),
                parse(rs.getString(6)), trim(rs.getString(7)), num(rs, 8), trim(rs.getString(9)), trim(rs.getString(10)), status,
                DbTime.parse(rs.getString(12)), trim(rs.getString(13)), trim(rs.getString(14)),
                parse(rs.getString(15)), parse(rs.getString(16)), parse(rs.getString(17)), parse(rs.getString(18)), trim(rs.getString(19)),
                parse(rs.getString(20)), trim(rs.getString(21)));
    }

    private static Station station(ResultSet rs) throws SQLException {
        return new Station(trim(rs.getString(1)), trim(rs.getString(2)), trim(rs.getString(3)),
                trim(rs.getString(4)), trim(rs.getString(5)), DbTime.parse(rs.getString(6)));
    }

    private static Double num(ResultSet rs, int i) throws SQLException {
        BigDecimal v = rs.getBigDecimal(i);
        return v == null ? null : v.doubleValue();
    }

    /** 报警值等是字符串列：空的、不是数的当没有。 */
    static Double parse(String s) {
        String t = trim(s);
        if (t == null) return null;
        try {
            double d = Double.parseDouble(t);
            return Double.isFinite(d) ? d : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String trim(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
