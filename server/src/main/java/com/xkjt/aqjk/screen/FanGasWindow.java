package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** 局扇矿报前后各五分钟，另取两侧各十五分钟排查标校和故障。 */
final class FanGasWindow {
    record Change(double before, double after, double rise) {}
    private final LocalDateTime at;
    private final TreeMap<Integer, Double> values = new TreeMap<>();
    private boolean blocked;

    FanGasWindow(LocalDateTime at) { this.at = at; }

    void add(LocalDateTime t, Integer status, Double value) {
        if (t == null) { blocked = true; return; }
        long offset = Duration.between(at, t).getSeconds();
        if (offset < -1200 || offset >= 1200) return;
        if (status != null && (status & 252) != 0) blocked = true;
        if (offset < -300 || offset >= 300) return;
        if (status == null || status != 0 || value == null || !Double.isFinite(value) || value < 0) {
            blocked = true;
            return;
        }
        var old = values.putIfAbsent((int) offset, value);
        if (old != null && old.doubleValue() != value.doubleValue()) blocked = true;
    }

    Change compare() {
        if (blocked || values.isEmpty() || values.firstKey() > -210 || values.lastKey() < 210) return null;
        var minutes = new TreeMap<Integer,List<Double>>();
        int last = -300;
        for (var row : values.entrySet()) {
            if (row.getKey() - last > 90) return null;
            last = row.getKey();
            minutes.computeIfAbsent(Math.floorDiv(last,60), k -> new ArrayList<>()).add(row.getValue());
        }
        var before = new ArrayList<Double>();
        var after = new ArrayList<Double>();
        minutes.forEach((k,v) -> (k < 0 ? before : after).add(median(v)));
        if (before.size() < 4 || after.size() < 4) return null;
        double a = median(before), b = median(after);
        return new Change(round(a),round(b),round(b-a));
    }

    private static double median(List<Double> v) {
        v.sort(Double::compare);
        return (v.get((v.size()-1)/2) + v.get(v.size()/2)) / 2;
    }

    private static double round(double value) { return Math.rint(value * 1_000_000) / 1_000_000; }
}
