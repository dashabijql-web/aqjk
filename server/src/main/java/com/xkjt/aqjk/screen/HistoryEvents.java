package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDbs;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.screen.MinePoints.Point;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 矿方年表保留原始结束状态。正在进行只认采集器快照，未闭合不延长到现在。 */
@Component
class HistoryEvents {
    static final String SQL = "select " + OracleSource.ALARM_COLS + " from %s a where a.MINE_CODE in (?)"
            + " and a.STARTTIME<? and (a.ENDTIME is null or a.ENDTIME>=? or a.STARTTIME>=?)";
    private final OracleDbs oracle;
    private final SensorRules rules;
    private final DerivedAlarmStore store;

    HistoryEvents(OracleDbs oracle, LocalDb local, AqjkProperties props, DetectProperties detect) {
        this.oracle = oracle;
        rules = new SensorRules(props.rules());
        store = new DerivedAlarmStore(local, detect.ruleVersion());
    }

    record Result(List<AlarmEvent> events, Set<String> active) {}

    Result load(AuthorizedMines am, MineFacts mine, LocalDateTime start, LocalDateTime end) {
        String key = am.byDb().entrySet().stream().filter(e -> e.getValue().contains(mine.code())).findFirst().orElseThrow().getKey();
        if (!am.contains(mine.code())) throw new IllegalArgumentException("矿井不在授权范围");
        return read(key, mine, start, end, store.history(am, mine.code(), start, end, rules));
    }

    /** 仅供后台按配置取数。调用方没有用户请求，也不能自由传库名或矿号。 */
    Result daily(DbSnapshot snapshot, MineFacts mine, java.time.LocalDate day) {
        String key = snapshot.db();
        if (snapshot.mines().get(mine.code()) != mine || oracle.mines(key).stream().noneMatch(m -> m.code().equals(mine.code())))
            throw new IllegalArgumentException("简报矿井和配置不符");
        var end = day.plusDays(1).atStartOfDay();
        var start = end.minusDays(30);
        return read(key, mine, start, end, store.dailyHistory(key, mine.code(), start, end, rules));
    }

    private Result read(String key, MineFacts mine, LocalDateTime start, LocalDateTime end,
            List<RealtimeDetector.Derived> derived) {
        var db = oracle.get(key);
        var parts = db.tables().split(Family.SENSOR_ALARM, start, end);
        var rows = db.online("报警历史", s -> {
            List<Alarm> list = new ArrayList<>();
            for (var part : parts) {
                if (!part.exists()) throw new DbException(key, DbException.Kind.MISSING_TABLE, "缺报警年表");
                s.each(SQL.formatted(part.table().name()), OracleSource.alarmInto(list), mine.code(), DbTime.fmt(end),
                        DbTime.fmt(start), DbTime.fmt(start));
            }
            return list;
        });
        Map<String, Sensor> points = new HashMap<>();
        if (mine.points() != null) for (var p : mine.points()) {
            points.put(p.code(), new Sensor(p.code(), mine.code(), p.station(), p.type(), p.address(), p.alarmMax(), p.unit(),
                    p.value(), null, null, 0, DbTime.parse(p.valueTime()), null, null, p.alarmMin(), null, null, p.cutoffMax(),
                    p.analog() ? "MN" : "KG"));
        }
        var book = new AlarmBook();
        book.replaceAll(rows);
        Map<String, AlarmEvent> combined = new HashMap<>();
        for (var e : book.events(points::get, rules)) if (mine.code().equals(e.mine())) combined.put(e.key(), e);
        for (var d : derived) {
            boolean pair = d.source != null && d.source.startsWith("PAIR_");
            if (!d.db.equals(key) || (!d.unmatched() && !pair) || (d.active && !pair)) continue;
            var e = d.toEvent();
            combined.put(e.key(), e);
        }
        if (mine.events() != null) for (var e : mine.events()) {
            if (!mine.code().equals(e.mine())) continue;
            if (e.fromMine()) combined.putIfAbsent(e.key(), e);
            else combined.put(e.key(), e);
        }
        var active = activeKeys(mine);
        var visible = combined.values().stream().filter(e -> overlaps(e, active, start, end))
                .sorted(Comparator.comparing(AlarmEvent::start).reversed().thenComparing(AlarmEvent::key)).toList();
        return new Result(visible, active);
    }

    static Set<String> activeKeys(MineFacts mine) {
        Set<String> active = new HashSet<>();
        var latest = SnapshotBuilder.latest(mine.events());
        if (mine.ongoing() != null) for (var live : mine.ongoing()) {
            active.add(live.event().key());
            for (var type : live.companions()) {
                var other = latest.getOrDefault(live.event().sensor(), Map.of()).get(type);
                if (other != null && !other.ended()) active.add(other.key());
            }
        }
        return active;
    }

    static boolean overlaps(AlarmEvent e, Set<String> active, LocalDateTime start, LocalDateTime end) {
        if (!e.start().isBefore(end)) return false;
        return !e.start().isBefore(start) || (e.ended() ? e.end() != null && !e.end().isBefore(start) : active.contains(e.key()));
    }

    List<HistoryView.Event> forPoint(AuthorizedMines am, MineFacts mine, Point p, LocalDateTime start, LocalDateTime end) {
        var result = load(am, mine, start, end);
        return forSensor(result, p.code());
    }

    static List<HistoryView.Event> forSensor(Result result, String sensor) {
        return result.events().stream().filter(e -> sensor.equals(e.sensor()))
                .map(e -> new HistoryView.Event(e.key(), e.mergedFrom(), e.type(), Codes.typeName(e.type(), e.sensorType()), e.level().name(),
                        DbTime.fmt(e.start()), e.hasConfirmedEnd() ? DbTime.fmt(e.end()) : null, !e.ended() && result.active().contains(e.key()),
                        e.maxValue(), e.source(), e.report(), e.estimated(), e.low())).toList();
    }
}
