package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import com.xkjt.aqjk.oracle.DbTime;

/** 复核线索与报警分开。规则只比较已收到的事实，不推断故障原因。 */
final class ReviewRules {
    record Finding(String mine, String sensor, String address, String rule, LocalDateTime start,
            LocalDateTime observed, double magnitude, String evidence) {}
    private record Key(String sensor, String rule) {}

    static List<Finding> scan(MineFacts mine, LocalDateTime now, SensorRules rules, int breaks, int overs) {
        List<Finding> out = new ArrayList<>();
        if (!mine.realtimeLoaded() || mine.points() == null) return out;
        Map<String, MinePoints.Point> points = new HashMap<>();
        for (var p : mine.points()) {
            points.put(p.code(), p);
            if (mine.offline()) continue;
            var last = DbTime.parse(p.valueTime());
            if (last != null && last.isBefore(now.minusMinutes(rules.onlineWindowMinutes())))
                out.add(gap(mine.code(), p.code(), p.address(), last, now));
        }
        if (mine.offline() && mine.lastSeen() != null) out.add(gap(mine.code(), "", "全矿", mine.lastSeen(), now));
        if (!mine.alarmsLoaded()) return out;
        Map<Key, TreeSet<LocalDateTime>> times = new HashMap<>();
        for (var e : mine.events()) {
            if (!e.fromMine() || !mine.code().equals(e.mine()) || !points.containsKey(e.sensor())
                    || e.start().isAfter(now) || !e.start().isAfter(now.minusHours(1))) continue;
            String rule;
            if (Codes.T_BREAK.equals(e.type())) rule = "BREAKS";
            else if (Codes.T_OVER.equals(e.type()) && e.level() == Codes.Level.ALARM && points.get(e.sensor()).analog()) rule = "OVERS";
            else continue;
            times.computeIfAbsent(new Key(e.sensor(), rule), k -> new TreeSet<>()).add(e.start());
        }
        times.forEach((key, ts) -> {
            boolean fault = key.rule().equals("BREAKS");
            if (ts.size() < (fault ? breaks : overs)) return;
            var point = points.get(key.sensor());
            out.add(new Finding(mine.code(), point.code(), point.address(), key.rule(), ts.first(), ts.last(), ts.size(),
                    "1 小时内矿报" + (fault ? "断线" : "模拟量超限") + " " + ts.size() + " 次，按开始时间去重"));
        });
        return out;
    }

    private static Finding gap(String mine, String code, String address, LocalDateTime last, LocalDateTime now) {
        long minutes = Duration.between(last, now).toMinutes();
        return new Finding(mine, code, address, code.isEmpty() ? "MINE_GAP" : "POINT_GAP", last, now, minutes,
                (code.isEmpty() ? "全矿未见新上传" : "测点时间未更新") + " " + minutes + " 分钟");
    }
}
