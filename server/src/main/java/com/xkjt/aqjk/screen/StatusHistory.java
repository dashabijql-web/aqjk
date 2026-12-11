package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 一个库各测点近 90 分钟的状态位历史（计划"实时值判出的报警也算"3.4；只在采集线程上读写）。
 * 每轮实时把实时表的状态位按矿上的时间（UPDATETIME_VALUE）记下来，只记<b>变了的那一下</b>（第一次看到也记一下当起点），
 * 所以任何时刻的状态 = 它之前最近的那一下。
 *
 * <p>实时表只有最新一条：矿上一次补传一批时（郭家河分批晚传 10～18 分钟）中间的读数看不到，10 秒之内变了两次也只看到后一次。
 * 所以这里只当"大概"用——主要给实时判定算"标校位已经挂了多久"（挂超 30 分钟不再信，用户 12-11 定）；
 * 统计判报警要的"那 5 分钟里有没有标校、故障"直接定点查日表（{@link Source#readings}），不靠这里。
 */
final class StatusHistory {

    /** 每个测点：状态变了的时刻（矿上的时钟）→ 变成了什么 */
    private final Map<String, NavigableMap<LocalDateTime, Integer>> marks = new HashMap<>();
    /** 每个测点第一次看到的时刻：从这以后的状态都知道（再往前不知道） */
    private final Map<String, LocalDateTime> firstSeen = new HashMap<>();

    /** 记一轮实时表。读数时间没有的跳过；时间往回走的（矿上改了钟）记在上一下后面 1 秒。 */
    void observe(List<Sensor> sensors) {
        Set<String> seen = new HashSet<>();
        for (Sensor s : sensors) {
            if (s.valueTime() == null) continue;
            seen.add(s.code());
            NavigableMap<LocalDateTime, Integer> m = marks.computeIfAbsent(s.code(), k -> new TreeMap<>());
            if (m.isEmpty()) {
                m.put(s.valueTime(), s.status());
                firstSeen.put(s.code(), s.valueTime());
                continue;
            }
            Map.Entry<LocalDateTime, Integer> last = m.lastEntry();
            if (last.getValue() == s.status()) continue;
            LocalDateTime t = s.valueTime().isAfter(last.getKey()) ? s.valueTime() : last.getKey().plusSeconds(1);
            m.put(t, s.status());
        }
        // 实时表里没了的测点（删了、停用了）：不再记
        marks.keySet().retainAll(seen);
        firstSeen.keySet().retainAll(seen);
    }

    /** 去掉 cutoff 之前的变化，但留下 cutoff 之前最后那一下（不然一段 2 小时前开始、还没完的标校就看不出来了）。 */
    void prune(LocalDateTime cutoff) {
        for (NavigableMap<LocalDateTime, Integer> m : marks.values()) {
            LocalDateTime keep = m.floorKey(cutoff);
            if (keep != null) m.headMap(keep, false).clear();
        }
    }

    /** 这个测点现在的状态位（没看到过是 null）。 */
    Integer current(String sensor) {
        NavigableMap<LocalDateTime, Integer> m = marks.get(sensor);
        return m == null || m.isEmpty() ? null : m.lastEntry().getValue();
    }

    /**
     * 这个测点从什么时候起一直带着 bit 这一位（矿上的时钟）。现在没带着返回 null；
     * 内存里看不出起点（后端启动时它就已经带着）也返回 null——调用方查日表（{@link Source#readings}）。
     */
    LocalDateTime bitSince(String sensor, int bit) {
        NavigableMap<LocalDateTime, Integer> m = marks.get(sensor);
        if (m == null || m.isEmpty() || (m.lastEntry().getValue() & bit) == 0) return null;
        LocalDateTime since = null;
        for (Map.Entry<LocalDateTime, Integer> e : m.descendingMap().entrySet()) {
            if ((e.getValue() & bit) == 0) return since; // 前一下没带：since 就是这一段的起点
            since = e.getKey();
        }
        // 一路带到最早那一下：最早那一下就是第一次看到的，起点不知道；
        // 否则它是 prune 留下的"cutoff 前最后一下"——只记变化，所以它就是这一段开始的时刻
        return since.equals(firstSeen.get(sensor)) ? null : since;
    }

    /**
     * 这个测点 [from, to] 里出现过的状态位（各次按位或起来，含 from 那一刻正处在的状态）。
     * 内存覆盖不到 from（第一次看到它晚于 from）返回 null，调用方查日表。只是"大概"：见类的说明。
     */
    Integer bitsIn(String sensor, LocalDateTime from, LocalDateTime to) {
        NavigableMap<LocalDateTime, Integer> m = marks.get(sensor);
        LocalDateTime first = firstSeen.get(sensor);
        if (m == null || m.isEmpty() || first == null || first.isAfter(from)) return null;
        Map.Entry<LocalDateTime, Integer> at = m.floorEntry(from);
        int bits = at == null ? 0 : at.getValue();
        for (int v : m.subMap(from, false, to, true).values()) bits |= v;
        return bits;
    }

    /** 记着几个测点（看内存用）。 */
    int size() {
        return marks.size();
    }
}
