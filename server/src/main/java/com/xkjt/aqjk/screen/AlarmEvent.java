package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;

import com.xkjt.aqjk.screen.Codes.Level;

/**
 * 去重后的一条报警：报警表里 (测点, 类型, 开始时间) 相同的几行合成一条（见 {@link AlarmBook#events}）。
 *
 * @param key        测点|类型|开始时间：同一条报警每次刷新都一样（页面拿它当 id）
 * @param sensorType 传感器类型（实时表里有这个测点就用实时表的，否则从测点编码里取）
 * @param gas        井下环境的甲烷 / CO 测点是 CH4 / CO，别的是 null（管道里的不算）
 * @param end        结束时间；没结束、或结束时间读不出来时是 null（看 {@link #ended}）
 * @param maxValue   报警期间最大值（MAX_VALUE；开关量是空的）
 * @param alarmValue 这个测点自己的报警值（实时表此刻的 ALARM_MAX；实时表里没有这个测点时是 null）
 * @param source     哪来的：{@link #MINE} 矿上报的（报警表）、{@link #REALTIME} 平台按实时值判出的、{@link #STAT} 平台按 5 分钟统计判出的
 *                   （平台判的只给没对上矿上报警记录的；计划"实时值判出的报警也算"3.7）
 * @param closeReason 平台判的结束原因（derived_alarm.close_reason，如 MINE_OFFLINE）；矿上报的、没结束的是 null
 */
public record AlarmEvent(String key, String mine, String sensor, String sensorType, SensorKind gas, String type,
        LocalDateTime start, LocalDateTime end, boolean ended, String address, String unit, Double maxValue, Double alarmValue,
        String source, String closeReason) {

    public static final String MINE = "MINE", REALTIME = "REALTIME", STAT = "STAT";

    /** 矿上报的 */
    public AlarmEvent(String key, String mine, String sensor, String sensorType, SensorKind gas, String type, LocalDateTime start,
            LocalDateTime end, boolean ended, String address, String unit, Double maxValue, Double alarmValue) {
        this(key, mine, sensor, sensorType, gas, type, start, end, ended, address, unit, maxValue, alarmValue, MINE, null);
    }

    /** 没有结束原因的 */
    public AlarmEvent(String key, String mine, String sensor, String sensorType, SensorKind gas, String type, LocalDateTime start,
            LocalDateTime end, boolean ended, String address, String unit, Double maxValue, Double alarmValue, String source) {
        this(key, mine, sensor, sensorType, gas, type, start, end, ended, address, unit, maxValue, alarmValue, source, null);
    }

    /** 当它在开始那一刻就结束了（没结束、又不算进行中的老记录——孤儿，给平台判定看，3.9d） */
    AlarmEvent endedAtStart() {
        return new AlarmEvent(key, mine, sensor, sensorType, gas, type, start, start, true, address, unit, maxValue, alarmValue, source,
                closeReason);
    }

    /** 矿上报的（不是平台判的） */
    public boolean fromMine() {
        return MINE.equals(source);
    }

    /** 报警档、故障档……（分站电源 4002 的"超限"算故障，见 {@link Codes#FAULT_SENSOR_TYPES}） */
    public Level level() {
        return Codes.level(type, sensorType);
    }

    /** 报警持续到什么时候：结束了是结束时间（读不出来当开始时间），没结束是 now。 */
    public LocalDateTime until(LocalDateTime now) {
        return ended ? (end == null ? start : end) : now;
    }

    /** 报警期间 [start, until] 和 [from, to) 有没有重叠（开始、结束在同一秒的也算占了那一刻）。 */
    public boolean overlaps(LocalDateTime from, LocalDateTime to, LocalDateTime now) {
        LocalDateTime e = until(now);
        return start.isBefore(to) && !e.isBefore(from);
    }
}
