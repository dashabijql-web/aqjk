package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.Table;
import com.xkjt.aqjk.oracle.TableCatalog;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.screen.Rows.Alarm;

/** 只读取数。离线核实表和后台每日试算使用相同的报警年表、日表及过滤条件。 */
final class GasInputs {
    private GasInputs() {}

    // 单独查离线窗口，不能按运行当天推算年表。起点前还要覆盖原始值的 7 小时和遮挡的 15 分钟。
    static final String EVENT_SQL = "select /*+ FULL(a) */ " + OracleSource.ALARM_COLS + " from %s a"
            + " where a.MINE_CODE in (%s) and (a.STARTTIME >= ? or a.ENDTIME is null or a.ENDTIME >= ?)";

    static List<Table> eventTables(TableCatalog tables, LocalDateTime start, LocalDateTime now) {
        var result = new ArrayList<Table>();
        // 另向前查一个年表，保留上年开始、本年结束的长事件。窗口所需的年表看不到时停止提取。
        tables.at(Family.SENSOR_ALARM, start.minusDays(2).minusYears(1)).ifPresent(result::add);
        for (var part : tables.split(Family.SENSOR_ALARM, start.minusDays(2), now.plusSeconds(1))) {
            if (!part.exists()) throw new IllegalStateException("缺报警年表 " + part.name());
            result.add(part.table());
        }
        if (now.plusDays(1).getYear() != now.getYear())
            tables.at(Family.SENSOR_ALARM, now.plusDays(1)).ifPresent(result::add);
        return result;
    }

    static Object[] eventParams(List<String> codes, LocalDateTime start) {
        var params = new ArrayList<>(codes);
        params.add(DbTime.fmt(start.minusDays(2)));
        params.add(DbTime.fmt(start.minusHours(7).minusMinutes(15)));
        return params.toArray();
    }

    static List<Alarm> eventRows(OracleDb db, List<Mine> mines, LocalDateTime start, LocalDateTime now) {
        var tables = eventTables(db.tables(), start, now);
        var params = eventParams(mines.stream().map(Mine::code).toList(), start);
        var marks = String.join(",", Collections.nCopies(mines.size(), "?"));
        return db.online("F0 回放遮挡", session -> {
            var rows = new ArrayList<Alarm>();
            for (var table : tables)
                session.each(EVENT_SQL.formatted(table.name(), marks), OracleSource.alarmInto(rows), params);
            return rows;
        });
    }

    static final String RAW = "select /*+ INDEX(m (UPDATETIME)) */ m.SENSOR_CODE, m.UPDATETIME, m.STATUS, m.SENSOR_VALUE from %s m"
            + " where m.MINE_CODE in (%s) and substr(m.SENSOR_CODE,17,4) in (%s) and m.UPDATETIME >= ? and m.UPDATETIME < ?";

    record Sample(String sensor, String time, String status, String value) {}

    /** 郭家河同一时段会散落在前后日表。单独取相邻表，按原始时刻放入本日的 15 分钟段。 */
    static List<Sample> adjacentGas(OracleDb db, TableCatalog.Part part,
            Set<String> sensors) {
        var rows = new ArrayList<Sample>();
        if (sensors.stream().noneMatch(code -> code.startsWith(MonitorDays.MINE))) return rows;
        for (var other : MonitorDays.neighbors(db.tables(), part)) {
            var sql = OracleSource.MONITOR_SQL.formatted(other.table().name(), "?");
            db.online("F0 郭家河相邻日表", s -> {
                s.each(sql, rs -> {
                    String code=rs.getString(1);
                    if (code!=null && code.startsWith(MonitorDays.MINE) && sensors.contains(code))
                        rows.add(new Sample(code,rs.getString(2),rs.getString(3),rs.getString(4)));
                },other.from(),other.to(),MonitorDays.MINE);
                return null;
            });
        }
        return rows;
    }

    static List<Sample> samples(OracleDb db, String sql, List<String> mines, List<String> types,
                                LocalDateTime t, LocalDateTime until) {
        List<String> params = new ArrayList<>(mines);
        params.addAll(types);
        params.add(DbTime.fmt(t));
        params.add(DbTime.fmt(until));
        return db.online("F0 原始读数", s -> s.list(sql, rs -> new Sample(rs.getString(1),
                rs.getString(2), rs.getString(3), rs.getString(4)), params.toArray()));
    }
}
