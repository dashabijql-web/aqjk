package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 一个库在内存里的报警行（近 N 天开始的 + 所有没结束的），按报警表的 ID 存，重复取到同一行只是覆盖。
 * 只在这个库的采集线程上读写，不加锁；对外只给去重后的 {@link AlarmEvent} 列表（新建的、不可变的）。
 */
final class AlarmBook {

    /**
     * 同一 (测点, 类型, 开始时间) 有好几行时挑哪一行（12-10 查库：矿上重传时解析程序有时新插一行，最多见到 7 行一样的；
     * 还有"一行没结束 + 一行已结束、开始时间相同"）：已结束的优先 → 结束时间晚的 → UPDATETIME 晚的（按时间比：被旧系统写成
     * "管理员"的读不出时间、排最后，第十一轮 #13）→ ID 大的。
     */
    static final Comparator<Alarm> BEST = Comparator.comparing(Alarm::ended)
            .thenComparing(Alarm::end, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing((Alarm a) -> DbTime.parse(a.updated()), Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(Alarm::id);

    private final Map<String, Alarm> rows = new HashMap<>();
    private boolean loaded;

    /** 全量载入（启动、对账）：整个换掉。 */
    void replaceAll(Collection<Alarm> all) {
        rows.clear();
        for (Alarm a : all) rows.put(a.id(), a);
        loaded = true;
    }

    /** 增量：按 ID 覆盖。 */
    void merge(Collection<Alarm> changed) {
        for (Alarm a : changed) rows.put(a.id(), a);
    }

    /** 去掉 windowStart 之前开始、已经结束的行（没结束的留着：可能还在进行中）。 */
    void prune(LocalDateTime windowStart) {
        for (Iterator<Alarm> it = rows.values().iterator(); it.hasNext();) {
            Alarm a = it.next();
            if (a.ended() && a.start().isBefore(windowStart)) it.remove();
        }
    }

    boolean loaded() {
        return loaded;
    }

    int size() {
        return rows.size();
    }

    /**
     * 去重后的报警，按开始时间从新到旧。
     *
     * @param sensorOf 测点编码 → 实时表里的这个测点（有效测点里没有就是 null：类型从编码里取、报警值不知道）
     */
    List<AlarmEvent> events(Function<String, Sensor> sensorOf, SensorRules rules) {
        Map<String, List<Alarm>> groups = new HashMap<>();
        for (Alarm a : rows.values()) groups.computeIfAbsent(key(a), k -> new ArrayList<>(1)).add(a);
        List<AlarmEvent> out = new ArrayList<>(groups.size());
        for (Map.Entry<String, List<Alarm>> g : groups.entrySet()) {
            List<Alarm> same = g.getValue();
            Alarm best = same.size() == 1 ? same.get(0) : same.stream().max(BEST).orElseThrow();
            String address = best.address(), unit = best.unit();
            Double max = best.maxValue(), min = best.minValue();
            String reason = best.reason(), handle = best.handle(), addPeople = best.addPeople();
            LocalDateTime addTime = best.addTime();
            for (Alarm a : same) { // 挑中的那行缺的，从别的重复行补
                if (address == null) address = a.address();
                if (unit == null) unit = a.unit();
                if (a.maxValue() != null && (max == null || a.maxValue() > max)) max = a.maxValue();
                if (a.minValue() != null && (min == null || a.minValue() < min)) min = a.minValue();
                if (reason == null && a.reason() != null) reason = a.reason();
                if (handle == null && a.handle() != null) handle = a.handle();
                if (addTime == null && a.addTime() != null) addTime = a.addTime();
                if (addPeople == null && a.addPeople() != null) addPeople = a.addPeople();
            }
            Sensor s = sensorOf.apply(best.sensor());
            String st = s != null ? s.type() : Codes.typeFromCode(best.sensor());
            if (address == null && s != null) address = s.address();
            if (unit == null && s != null) unit = s.unit();
            SensorKind gas = rules.envGas(best.mine(), st, address);
            boolean low = s != null && belowMin(rules, s, best, max, min);
            AlarmEvent.MineReport report = (reason != null || handle != null || addTime != null || addPeople != null)
                    ? new AlarmEvent.MineReport(reason, handle, addTime, addPeople) : null;
            out.add(new AlarmEvent(g.getKey(), best.mine(), best.sensor(), st, gas, best.type(), best.start(), best.end(),
                    best.ended(), address, unit, low && min != null ? min : max, s == null ? null : low ? s.alarmMin() : s.alarmMax(), low, report));
        }
        out.sort(Comparator.comparing(AlarmEvent::start).reversed().thenComparing(AlarmEvent::key));
        return out;
    }

    /**
     * 矿上报的超限 / 断电是低于下限报的：启用了下限的几类（风速、氧气、水位等，和平台判定同一个白名单），报警期间最小值（或此刻读数）到了下限、
     * 最大值和此刻读数都没到上限。报警表不说是超上限还是低于下限，只能这样看；12-12 拿三个库近 30 天的核过（上限没设、氧气 25 报的不是低于下限，
     * 所以不能只看"没到上限"）。
     */
    private static boolean belowMin(SensorRules rules, Sensor s, Alarm a, Double max, Double min) {
        if (!Codes.T_OVER.equals(a.type()) && !Codes.T_CUTOFF.equals(a.type())) return false;
        if (!RealtimeDetector.lowEnabled(rules, s)) return false;
        Double now = a.ended() ? null : s.value();
        if (RealtimeDetector.positive(s.alarmMax()) && ((max != null && max >= s.alarmMax()) || (now != null && now >= s.alarmMax()))) return false;
        return (min != null && min <= s.alarmMin()) || (now != null && now <= s.alarmMin());
    }

    static String key(Alarm a) {
        return a.sensor() + "|" + a.type() + "|" + DbTime.fmt(a.start());
    }
}
