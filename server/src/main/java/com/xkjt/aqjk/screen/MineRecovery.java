package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.screen.DerivedAlarmStore.Recovery;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 单矿恢复后独立回放。不把中途的状态写到实时判定器或采集水位。 */
final class MineRecovery {
    static final Duration WAIT = Duration.ofMinutes(5);
    final Recovery task;
    final MonitorBackfill replay;
    private final DetectProperties detect;
    private final Map<String,Derived> findings = new HashMap<>();
    LocalDateTime cursor;
    LocalDateTime statsFrom;

    MineRecovery(Recovery task, Mine mine, List<Sensor> points, SensorRules rules, DetectProperties detect) {
        this.task = task;
        this.detect = detect;
        var detector = new RealtimeDetector(mine.db(), rules, detect);
        var sensors = points.stream().filter(s -> mine.code().equals(s.mine())).toList();
        // 恢复后的五分钟用于观察收尾，不在这段新开历史报警。
        replay = new MonitorBackfill(detector, rules, List.of(mine), sensors, task.from(), task.to().plus(WAIT),
                detect.calibrateStuck().plusMinutes(5));
        cursor = replay.warmFrom;
    }

    void slice(Source source, List<AlarmEvent> events) {
        var until = cursor.plus(detect.gapSlice());
        if (until.isAfter(replay.to)) until = replay.to;
        var rows = source.monitor(task.mine(), cursor, until);
        for (var d : replay.feed(rows, until, events)) {
            if (d.start.isBefore(task.to())) findings.put(d.uid, d);
        }
        cursor = until;
    }

    List<Derived> finished(List<Derived> existing, List<AlarmEvent> events, LocalDateTime now) {
        List<Derived> out = new ArrayList<>();
        for (var d : findings.values()) {
            if (!d.unmatched() || !task.mine().equals(d.mine)) continue;
            // 最后一条读数仍在越限，只能证明到该时刻。当前是否仍在报由实时判定负责。
            if (d.active) {
                d.active = false;
                d.end = d.lastSeen;
                d.closeReason = "REPLAY_END";
            }
            boolean covered = existing.stream().anyMatch(old -> old.uid.equals(d.uid) ||
                    old.sensor.equals(d.sensor) && (old.dir == d.dir || !old.byValue() || !d.byValue())
                    && old.overlaps(d.start,d.end,now));
            if (covered) continue;
            // 补传文件到达次序不固定，落盘前再对一遍刚收到的矿报。
            if (events.stream().anyMatch(e -> e.fromMine() && d.mine.equals(e.mine()) && d.sensor.equals(e.sensor())
                    && e.standsFor(d.byValue()) && !d.knownEnded.contains(e.key())
                    && !e.start().isAfter(d.end.plus(detect.matchSlack()))
                    && !e.until(now).isBefore(d.start.minus(detect.matchSlack())))) continue;
            if (d.ycbj == RealtimeDetector.Ycbj.PENDING && !now.isBefore(d.detectedAt.plus(detect.ycbjGrace())))
                d.ycbj = RealtimeDetector.Ycbj.UNREPORTED;
            out.add(d);
        }
        return out;
    }
}
