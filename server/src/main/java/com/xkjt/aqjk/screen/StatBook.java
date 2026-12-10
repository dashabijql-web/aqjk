package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 一个库在内存里的 5 分钟统计（只留甲烷、CO 测点，近 25 小时左右），给巡视卡的 24 小时曲线用。
 * 按 (测点, 开始时间) 存：同一段有重复行（矿上重传）就取最大值，重复取到也只是覆盖。只在采集线程上读写。
 */
final class StatBook {

    /** 一段 5 分钟：[start, end) 里的最大值。 */
    record Slot(LocalDateTime start, LocalDateTime end, double max) {}

    private final Map<String, NavigableMap<LocalDateTime, Slot>> bySensor = new HashMap<>();
    private boolean loaded;
    private int size;

    void merge(Collection<Stat> rows) {
        for (Stat r : rows) {
            if (r.start() == null || r.max() == null) continue;
            LocalDateTime end = r.end() != null && r.end().isAfter(r.start()) ? r.end() : r.start().plusMinutes(5);
            NavigableMap<LocalDateTime, Slot> m = bySensor.computeIfAbsent(r.sensor(), k -> new TreeMap<>());
            Slot old = m.get(r.start());
            if (old == null) size++;
            if (old == null || r.max() > old.max()) m.put(r.start(), new Slot(r.start(), end, r.max()));
        }
    }

    /** 去掉 cutoff 之前开始的。 */
    void prune(LocalDateTime cutoff) {
        for (var it = bySensor.values().iterator(); it.hasNext();) {
            NavigableMap<LocalDateTime, Slot> m = it.next();
            NavigableMap<LocalDateTime, Slot> old = m.headMap(cutoff, false);
            size -= old.size();
            old.clear();
            if (m.isEmpty()) it.remove();
        }
    }

    /** 这个测点 [from, to) 之间开始的各段（没有就是空的）。 */
    Collection<Slot> slots(String sensor, LocalDateTime from, LocalDateTime to) {
        NavigableMap<LocalDateTime, Slot> m = bySensor.get(sensor);
        return m == null ? java.util.List.of() : m.subMap(from, true, to, false).values();
    }

    /** 启动时 24 小时补齐了。 */
    void markLoaded() {
        loaded = true;
    }

    boolean loaded() {
        return loaded;
    }

    int size() {
        return size;
    }
}
