package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmTally.Merge;

/** 窗口按开始时刻归属。跨窗口仍在报的另带给“仅进行中”，不抬高窗口内次数。 */
@Component
public class AlarmCenter {
    public record View(String from, String to, String now, long gapSeconds, boolean excludeGas,
            List<String> staleMines, List<Row> rows) {}
    public record Row(String mineCode, String sensorCode, String sensorName, String address, String level,
            String start, String end, String unit, boolean gasOver, boolean switchPoint, boolean ongoing,
            boolean missingEnd, boolean carried, List<Item> items, boolean fanPair) {}
    public record Item(String type, String name, String start, String end, boolean ongoing, boolean missingEnd,
            String source, boolean estimated, Double peak, boolean low, MineReport report) {}

    private final ScreenProjector projector;
    private final HistoryEvents history;
    private final Merge configured;
    private final int eventHours;

    public AlarmCenter(ScreenProjector projector, HistoryEvents history, TallyProperties tally, CollectProperties collect) {
        this.projector = projector;
        this.history = history;
        this.configured = tally.merge();
        this.eventHours = collect.eventHours();
    }

    public View query(AuthorizedMines am, String from, String to, boolean raw) {
        var start = DbTime.parse(from);
        var end = DbTime.parse(to);
        if (start == null || end == null || !DbTime.fmt(start).equals(from) || !DbTime.fmt(end).equals(to)
                || !start.isBefore(end) || end.isAfter(start.plusDays(90))) throw new IllegalArgumentException("时段不正确");
        var scope = projector.authorizedFacts(am);
        if (scope.size() != am.codes().size()) throw unavailable();
        var now = ScreenProjector.commonNow(scope.stream().map(ScreenProjector.ScopedMine::snapshot).distinct().toList());
        var merge = raw ? Merge.NONE : configured;
        List<Row> rows = new ArrayList<>();
        List<String> stale = new ArrayList<>();
        // 从当天零点开始接链，避免截在反复报警中间时多算一次。
        var first = start.toLocalDate().atStartOfDay();
        for (var m : scope) {
            var mine = m.facts();
            var db = m.snapshot();
            if (!mine.alarmsLoaded() || !mine.realtimeLoaded()) throw unavailable();
            if (db.realtime().failsInRow() > 0 || db.alarms().failsInRow() > 0 || db.now().isBefore(now.minusMinutes(2)))
                stale.add(mine.code());
            var result = !first.isBefore(db.now().minusHours(eventHours))
                    ? new HistoryEvents.Result(mine.events(), HistoryEvents.activeKeys(mine))
                    : history.load(am, mine, first, end);
            rows.addAll(group(mine.code(), result, now, start, end, merge));
        }
        return new View(from, to, DbTime.fmt(now), merge.gap().toSeconds(), merge.excludeGas(), stale, rows);
    }

    private static DbException unavailable() {
        return new DbException("", DbException.Kind.UNAVAILABLE, "所选矿井快照尚未载入");
    }

    static List<Row> group(String mine, HistoryEvents.Result result, LocalDateTime now, LocalDateTime start,
            LocalDateTime end, Merge merge) {
        List<Row> rows = new ArrayList<>();
        for (var run : AlarmTally.runs(result.events(), now, merge, e -> mine.equals(e.mine()) && e.start().isBefore(end))) {
            boolean carried = run.at().isBefore(start);
            if (carried && run.members().stream().noneMatch(e -> !e.ended() && result.active().contains(e.key()))) continue;
            var e = run.first();
            var items = run.members().stream().map(a -> item(a, result.active())).toList();
            boolean ongoing = items.stream().anyMatch(Item::ongoing);
            boolean missing = items.stream().anyMatch(Item::missingEnd);
            String until = ongoing || missing ? null : items.stream().map(Item::end).max(String::compareTo).orElse(null);
            boolean gas = run.members().stream().anyMatch(a -> a.gas() != null && Codes.T_OVER.equals(a.type()));
            String type = e.sensorType();
            boolean fanPair = run.members().stream().anyMatch(a -> a.key().startsWith("FAN|"));
            rows.add(new Row(mine, e.sensor(), SensorTypes.name(type, e.gas()), e.address(), e.level().name(),
                    DbTime.fmt(run.at()), until, SensorTypes.unit(e.unit(), type, e.gas()), gas,
                    type != null && (type.startsWith("1") || type.startsWith("4")), ongoing, missing, carried, items, fanPair));
        }
        return rows;
    }

    private static Item item(AlarmEvent e, Set<String> active) {
        boolean live = !e.ended() && active.contains(e.key());
        boolean ended = e.hasConfirmedEnd();
        return new Item(e.type(), Codes.typeName(e.type(), e.sensorType()), DbTime.fmt(e.start()),
                ended ? DbTime.fmt(e.end()) : null, live, !live && !ended, e.source(), e.estimated(), e.maxValue(), e.low(), e.report());
    }
}
