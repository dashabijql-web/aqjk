package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.MinePoints.Point;
import com.xkjt.aqjk.screen.ReviewRules.Finding;

/** 只描述采集快照中的现象。停采、掉线或重启不追认观察时长。 */
final class StableReadings {
    private static final Set<String> INTERRUPT = Set.of("004","005","006","007","008");
    private record Run(LocalDateTime first, LocalDateTime last, double value, String address, String unit) {}
    private final Map<String,Map<String,Run>> byMine = new HashMap<>();
    private final Duration threshold;

    StableReadings(Duration threshold) {
        if (threshold.isNegative() || threshold.isZero()) throw new IllegalArgumentException("恒值观察时长须为正数");
        this.threshold = threshold;
    }

    void reset(String code) { byMine.remove(code); }

    List<Finding> scan(MineFacts mine, LocalDateTime now) {
        if (mine.offline() || !mine.realtimeLoaded() || !mine.alarmsLoaded() || mine.points() == null) {
            reset(mine.code());
            return List.of();
        }
        return observe(mine.code(),mine.points(),mine.events(),now);
    }

    List<Finding> observe(String mine, List<Point> points, List<AlarmEvent> events, LocalDateTime now) {
        var old = byMine.getOrDefault(mine,Map.of());
        Map<String,Run> next = new HashMap<>();
        Map<String,LocalDateTime> interruptions = new HashMap<>();
        for (var e : events) {
            if (!e.mine().equals(mine) || !INTERRUPT.contains(e.type()) || e.start().isAfter(now)) continue;
            var until = e.ended() && e.end()!=null ? e.end() : now;
            interruptions.merge(e.sensor(),until,(a,b)->a.isAfter(b)?a:b);
        }
        var out = new ArrayList<Finding>();
        for (var p : points) {
            if (!p.analog() || !("co".equals(p.kind()) || "ch4".equals(p.kind())) || !p.online() || p.calibrationWindow()
                    || !Integer.valueOf(0).equals(p.status()) || p.unavailable()!=null || p.value()==null
                    || p.value()<=0 || !Double.isFinite(p.value())) continue;
            var time = DbTime.parse(p.valueTime());
            if (time == null || time.isAfter(now) || time.isBefore(now.minusSeconds(90))) continue;
            var run = old.get(p.code());
            var lastBreak = interruptions.get(p.code());
            if (lastBreak != null && !lastBreak.isBefore(time)) continue;
            if (run != null && (time.isBefore(run.last()) || time.equals(run.last()) && p.value()!=run.value())) continue;
            boolean restart = run==null || run.value()!=p.value() || time.isAfter(run.last().plusSeconds(90))
                    || !Objects.equals(p.address(),run.address()) || !Objects.equals(p.unit(),run.unit())
                    || lastBreak!=null && !lastBreak.isBefore(run.first());
            var first = restart ? time : run.first();
            next.put(p.code(),new Run(first,time,p.value(),p.address(),p.unit()));
            if (!restart && time.equals(run.last())) continue;
            var span = Duration.between(first,time);
            if (span.compareTo(threshold)>=0) {
                long mins = span.toMinutes();
                out.add(new Finding(mine,p.code(),p.address(),"STABLE",first,time,mins,
                        "连续采样 " + mins + " 分钟均为 " + p.value() + Objects.toString(p.unit(),"") + "，请核对原始读数"));
            }
        }
        byMine.put(mine,next);
        return out;
    }
}
