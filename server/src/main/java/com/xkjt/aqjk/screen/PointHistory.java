package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.auth.scope.MineAccessDeniedException;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDbs;
import com.xkjt.aqjk.oracle.TableCatalog;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.screen.HistorySeries.Sample;
import com.xkjt.aqjk.screen.MinePoints.Point;

@Component
public class PointHistory {
    static final String RAW = "select /*+ INDEX(m (SENSOR_CODE)) */ m.UPDATETIME,m.STATUS,m.SENSOR_VALUE from %s m"
            + " where m.MINE_CODE in (?) and m.SENSOR_CODE=? and m.UPDATETIME>=? and m.UPDATETIME<? order by m.UPDATETIME";
    static final String STATS = "select /*+ INDEX(m (SENSOR_CODE)) */ m.STARTTIME,m.ENDTIME,m.MAX_VALUE,m.MIN_VALUE,m.AVERAGE,m.MAXTIME,m.MINTIME from %s m"
            + " where m.MINE_CODE in (?) and m.SENSOR_CODE=? and m.STARTTIME>=? and m.STARTTIME<? order by m.STARTTIME";
    static final String RECOVER = "select RECOVER_MAX from %s where IS_VALID='Y' and IS_NEW='Y' and MINE_CODE in (?) and SENSOR_CODE=?";
    private final ScreenProjector projector;
    private final OracleDbs oracle;
    private final HistoryEvents events;

    public PointHistory(ScreenProjector projector, OracleDbs oracle, HistoryEvents events) {
        this.projector = projector;
        this.oracle = oracle;
        this.events = events;
    }

    public HistoryView query(AuthorizedMines am, String sensor, String from, String to) {
        LocalDateTime start = DbTime.parse(from), end = DbTime.parse(to);
        if (start == null || end == null || !DbTime.fmt(start).equals(from) || !DbTime.fmt(end).equals(to)
                || !start.isBefore(end) || end.isAfter(start.plusDays(30)))
            throw new IllegalArgumentException("查询时段须大于 0 且不超过 30 天");
        var mine = projector.facts(am);
        if (mine == null || mine.points() == null) throw new DbException("", DbException.Kind.UNAVAILABLE, "测点清单未载入");
        Point point = mine.points().stream().filter(p -> p.code().equals(sensor)).findFirst()
                .orElseThrow(() -> new MineAccessDeniedException("该矿当前有效测点清单内没有所选测点"));
        var db = oracle.get(am.byDb().keySet().iterator().next());
        boolean stats = point.analog() && Duration.between(start, end).compareTo(Duration.ofDays(1)) > 0;
        var family = stats ? Family.SENSOR_STATISTIC : Family.SENSOR_MONITOR;
        var parts = db.tables().split(family, start, end);
        var missing = new ArrayList<String>();
        var samples = new HistorySeries();
        Double recover = db.online("测点历史", session -> {
            for (var part : parts) {
                if (!part.exists()) {
                    missing.add(part.from().substring(0, stats ? 7 : 10));
                    continue;
                }
                var query = session.named(stats ? "测点历史统计" : "测点历史日表");
                query.each((stats ? STATS : RAW).formatted(part.table().name()), rs -> {
                    var time = DbTime.parse(rs.getString(1));
                    if (stats) {
                        Double max = OracleSource.parse(rs.getString(3)), min = OracleSource.parse(rs.getString(4));
                        Double avg = OracleSource.parse(rs.getString(5));
                        var stat = new Rows.Stat(sensor, mine.code(), time, DbTime.parse(rs.getString(2)), max,
                                DbTime.parse(rs.getString(6)), min, DbTime.parse(rs.getString(7)), avg);
                        samples.add(new Sample(time, max, min, avg, null, null, !StatDetector.sane(stat)));
                    } else {
                        int status = rs.getInt(2);
                        Integer state = rs.wasNull() ? null : status;
                        String raw = OracleSource.trim(rs.getString(3));
                        Double value = OracleSource.parse(raw);
                        String label = point.analog() ? null : SensorTypes.stateText(point.type(), raw);
                        samples.add(new Sample(time, value, null, null, state, label, false));
                    }
                }, mine.code(), point.code(), part.from(), part.to());
            }
            if (!point.analog()) return null;
            var limits = session.named("测点复电值").list(RECOVER.formatted(db.tables().fixed(TableCatalog.SENSOR_INFO).name()),
                    rs -> OracleSource.parse(rs.getString(1)), mine.code(), point.code());
            return limits.size() == 1 && RealtimeDetector.positive(limits.get(0)) ? limits.get(0) : null;
        });
        List<HistoryView.Event> alarms = events.forPoint(am, mine, point, start, end);
        return new HistoryView(mine.code(), from, to, point, recover, samples.build(start, end, point.analog(), stats),
                missing, alarms, mine.alarmsLoaded());
    }
}
