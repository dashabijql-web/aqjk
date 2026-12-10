package com.xkjt.aqjk.screen;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 从一个 Oracle 库取数（只读，A2 的 {@link OracleDb}）。每条 SQL 上线前都用 tools/Plan.java 在三个库看过执行计划（改版计划 A3"12-10 晚查库新发现"）：
 * 新疆库没统计信息，不写提示会走 MINE_CODE 索引把整年 / 整月回表，所以报警增量、5 分钟统计写死按列的索引提示。
 * 每个库里都有别的矿的旧数据，SQL 一律带 {@code MINE_CODE in (这个库展示的矿)}。
 */
final class OracleSource implements Source {

    static final String NOW_SQL = "select to_char(sysdate, 'yyyy-mm-dd hh24:mi:ss') from dual";

    /** 有效测点：要用的列。陕甘、托管全表扫（500 块以内），新疆走 IDX_SENSOR_INFO_FILTER。 */
    static final String SENSORS_SQL = "select SENSOR_CODE, MINE_CODE, STATION_CODE, SENSOR_TYPE, SENSOR_ADDRESS, ALARM_MAX, SENSOR_VALUE_UNIT,"
            + " SENSOR_VALUE_NUM, SENSOR_VALUE_OTHER, WARN_STATUS, SENSOR_STATUS10, UPDATETIME_VALUE from %s"
            + " where IS_VALID = 'Y' and IS_NEW = 'Y' and MINE_CODE in (%s)";

    static final String MINES_SQL = "select MINE_CODE, LAST_TIME_SERVER from %s where MINE_CODE in (%s)";

    private static final String ALARM_COLS = "a.ID, a.SENSOR_CODE, a.MINE_CODE, a.SENSOR_ADDRESS, a.SENSOR_VALUE_UNIT, a.EXCEPTION_TYPE,"
            + " a.STARTTIME, a.ENDTIME, a.MAX_VALUE, a.UPDATETIME";

    /**
     * 报警增量：按 UPDATETIME 索引取。上限挡掉被旧系统"处置"功能写成"管理员""admin"的行（中文排在数字后面，不挡的话每次都取到）。
     */
    static final String ALARM_INC_SQL = "select /*+ INDEX(a (UPDATETIME)) */ " + ALARM_COLS + " from %s a"
            + " where a.UPDATETIME >= ? and a.UPDATETIME < ? and a.MINE_CODE in (%s)";

    /** 报警全量（启动、每 30 分钟对账）：开始时间、结束时间都没索引，整表扫一遍（2,600 块左右）。 */
    static final String ALARM_FULL_SQL = "select /*+ FULL(a) */ " + ALARM_COLS + " from %s a"
            + " where a.MINE_CODE in (%s) and (a.STARTTIME >= ? or a.ENDTIME is null)";

    /**
     * 5 分钟统计：按 STARTTIME 索引取一段。统计表的 UPDATETIME 是矿上文件里的时间，看不出晚到的，所以按开始时间回看。
     * 只要甲烷、CO 测点：统计表没有类型列，测点编码第 17～20 位就是类型（三个库的有效测点全部对得上），在库里先挑掉别的，少传三分之二。
     */
    static final String STATS_SQL = "select /*+ INDEX(t (STARTTIME)) */ t.SENSOR_CODE, t.MINE_CODE, t.STARTTIME, t.ENDTIME, t.MAX_VALUE"
            + " from %s t where t.STARTTIME >= ? and t.STARTTIME < ? and t.MINE_CODE in (%s) and substr(t.SENSOR_CODE, 17, 4) in (%s)";

    private final OracleDb db;
    private final List<String> mineCodes;
    private final String marks;
    private final int windowDays;
    private final List<String> gasTypes;

    /** @param gasTypes 这个库的矿算甲烷、CO 的传感器类型（5 分钟统计只取这些） */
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
        return db.read(QueryKind.REALTIME, "实时", s -> {
            LocalDateTime now = now(s);
            Map<String, LocalDateTime> last = new HashMap<>();
            s.each(MINES_SQL.formatted(mineInfo.name(), marks), rs -> last.put(rs.getString(1), DbTime.parse(rs.getString(2))),
                    mineCodes.toArray());
            List<Sensor> sensors = s.list(SENSORS_SQL.formatted(sensorInfo.name(), marks), OracleSource::sensor, mineCodes.toArray());
            List<Alarm> changes = null;
            String alarmError = null;
            if (alarmSince != null) {
                List<Table> tables;
                try {
                    tables = alarmTables(now);
                } catch (DbException e) { // 报警表看不到只算报警这一类出错，实时表照样用
                    tables = null;
                    alarmError = e.getMessage();
                }
                if (tables != null) {
                    changes = new ArrayList<>();
                    for (Table t : tables) {
                        Object[] params = params(DbTime.fmt(alarmSince), DbTime.fmt(now.plusDays(1)), List.of());
                        s.each(ALARM_INC_SQL.formatted(t.name(), marks), alarmInto(changes), params);
                    }
                }
            }
            return new Realtime(now, last, sensors, changes, alarmError);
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
    public List<Stat> stats(LocalDateTime from, LocalDateTime to) {
        List<TableCatalog.Part> parts = db.tables().split(Family.SENSOR_STATISTIC, from, to);
        String typeMarks = gasTypes.stream().map(x -> "?").collect(Collectors.joining(","));
        return db.read(QueryKind.INCREMENTAL, "5 分钟统计", s -> {
            List<Stat> out = new ArrayList<>();
            for (TableCatalog.Part part : parts) {
                if (!part.exists()) continue; // 这个月的表还没建：这段没有数据
                Object[] p = params(part.from(), part.to(), gasTypes);
                s.each(STATS_SQL.formatted(part.table().name(), marks, typeMarks), rs -> {
                    LocalDateTime start = DbTime.parse(rs.getString(3));
                    if (start == null) return;
                    out.add(new Stat(rs.getString(1), rs.getString(2), start, DbTime.parse(rs.getString(4)), num(rs, 5)));
                }, p);
            }
            return out;
        });
    }

    /**
     * 报警要查哪几张年表：从内存窗口开始那年到今年（1 月初窗口跨年时连上一年的表一起查）。
     * 今年的表看不到算出错（解析程序没建表或没授权，不能悄悄当成"没有报警"）；去年的看不到就跳过。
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

    /** 报警要查哪几年的表：内存窗口开始那天所在的年到今年（窗口按天取整，和采集器一样）。 */
    static List<Integer> alarmYears(LocalDateTime now, int windowDays) {
        List<Integer> ys = new ArrayList<>();
        for (int y = now.toLocalDate().minusDays(windowDays).getYear(); y <= now.getYear(); y++) ys.add(y);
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
                    trim(rs.getString(6)), start, end, ended, num(rs, 9), trim(rs.getString(10))));
        };
    }

    private static Sensor sensor(ResultSet rs) throws SQLException {
        int status = rs.getInt(11);
        if (rs.wasNull()) status = 0;
        return new Sensor(rs.getString(1), rs.getString(2), trim(rs.getString(3)), trim(rs.getString(4)), trim(rs.getString(5)),
                parse(rs.getString(6)), trim(rs.getString(7)), num(rs, 8), trim(rs.getString(9)), trim(rs.getString(10)), status,
                DbTime.parse(rs.getString(12)));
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
