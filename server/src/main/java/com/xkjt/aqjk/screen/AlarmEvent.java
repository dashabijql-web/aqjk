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
 * @param maxValue   报警期间最大值（MAX_VALUE；低于下限报的是最小值 MIN_VALUE；开关量是空的）
 * @param alarmValue 这个测点自己的报警值（实时表此刻的 ALARM_MAX；低于下限报的是 ALARM_MIN，见 low；实时表里没有这个测点时是 null）
 * @param source     哪来的：{@link #MINE} 矿上报的（报警表）、{@link #REALTIME} 平台按实时值判出的、{@link #STAT} 平台按 5 分钟统计判出的
 *                   （平台判的只给没对上矿上报警记录的；计划"实时值判出的报警也算"3.7）
 * @param closeReason 平台判的结束原因（derived_alarm.close_reason，如 MINE_OFFLINE）；矿上报的、没结束的是 null
 * @param repeat     这一条里报了几次：平台判的 3 分钟内又越限接着算同一条，次数加一；矿上报的一条就是 1（短时间反复报的合并在 {@link AlarmTally.Merge}）
 * @param estimated  起止是估的（5 分钟统计判的，只知道极值时刻；页面写"&lt;1分"）
 * @param unreported 平台判的、等够了（90 秒）矿上还没有报警记录（页面加小标"实时值"；还在等的不加，用户 12-11 定）；矿上报的是 false
 * @param mergedFrom 矿上报的、对上了平台先判出的那条：平台那条的 key（页面把那条的静音接过来，不重弹、不重响）；别的是 null
 * @param low        低于下限报的（风速、氧气等）：alarmValue 是下限（3.11a；原来矿上报的一律给上限，风速 0.1 写成"报警值 6"）
 */
public record AlarmEvent(String key, String mine, String sensor, String sensorType, SensorKind gas, String type,
        LocalDateTime start, LocalDateTime end, boolean ended, String address, String unit, Double maxValue, Double alarmValue,
        String source, String closeReason, int repeat, boolean estimated, boolean unreported, String mergedFrom, boolean low,
        MineReport report) {

    public static final String MINE = "MINE", REALTIME = "REALTIME", STAT = "STAT",
            PAIR_LOCAL = "PAIR_LOCAL_FAN", PAIR_MAIN = "PAIR_MAIN_FAN";

    /** 矿上事后填报的报警原因与处置措施（来自 SENSOR_ALARM_yyyy 的 REASON / HANDLE / ADDTIME / ADDPEOPLE）。 */
    public record MineReport(String reason, String handle, LocalDateTime addTime, String addPeople) {
        public boolean present() {
            return (reason != null && !reason.isBlank()) || (handle != null && !handle.isBlank());
        }
    }

    /** 兼容旧 20 参数构造（不带矿上填报原因/处置） */
    public AlarmEvent(String key, String mine, String sensor, String sensorType, SensorKind gas, String type,
            LocalDateTime start, LocalDateTime end, boolean ended, String address, String unit, Double maxValue, Double alarmValue,
            String source, String closeReason, int repeat, boolean estimated, boolean unreported, String mergedFrom, boolean low) {
        this(key, mine, sensor, sensorType, gas, type, start, end, ended, address, unit, maxValue, alarmValue, source, closeReason,
                repeat, estimated, unreported, mergedFrom, low, null);
    }

    /** 矿上报的 */
    public AlarmEvent(String key, String mine, String sensor, String sensorType, SensorKind gas, String type, LocalDateTime start,
            LocalDateTime end, boolean ended, String address, String unit, Double maxValue, Double alarmValue) {
        this(key, mine, sensor, sensorType, gas, type, start, end, ended, address, unit, maxValue, alarmValue, false, null);
    }

    /** 矿上报的，说明是不是低于下限 */
    AlarmEvent(String key, String mine, String sensor, String sensorType, SensorKind gas, String type, LocalDateTime start,
            LocalDateTime end, boolean ended, String address, String unit, Double maxValue, Double alarmValue, boolean low) {
        this(key, mine, sensor, sensorType, gas, type, start, end, ended, address, unit, maxValue, alarmValue, low, null);
    }

    /** 矿上报的，带是否低于下限与矿上填报原因/措施 */
    AlarmEvent(String key, String mine, String sensor, String sensorType, SensorKind gas, String type, LocalDateTime start,
            LocalDateTime end, boolean ended, String address, String unit, Double maxValue, Double alarmValue, boolean low,
            MineReport report) {
        this(key, mine, sensor, sensorType, gas, type, start, end, ended, address, unit, maxValue, alarmValue, MINE, null, 1, false, false,
                null, low, report);
    }

    /** 换个结束（别的不变） */
    AlarmEvent withEnd(LocalDateTime newEnd, boolean nowEnded) {
        return new AlarmEvent(key, mine, sensor, sensorType, gas, type, start, newEnd, nowEnded, address, unit, maxValue, alarmValue, source,
                closeReason, repeat, estimated, unreported, mergedFrom, low, report);
    }

    /** 当它在开始那一刻就结束了（没结束、又不算进行中的老记录——孤儿，给平台判定看，3.9d） */
    AlarmEvent endedAtStart() {
        return withEnd(start, true);
    }

    /** 记下它是从平台先判出的哪条接过来的 */
    AlarmEvent withMergedFrom(String platformKey) {
        return new AlarmEvent(key, mine, sensor, sensorType, gas, type, start, end, ended, address, unit, maxValue, alarmValue, source,
                closeReason, repeat, estimated, unreported, platformKey, low, report);
    }

    /** 矿上报的（不是平台判的） */
    public boolean fromMine() {
        return MINE.equals(source);
    }

    /** 平台判出的局扇主备同停。 */
    public boolean isPairLocal() {
        return PAIR_LOCAL.equals(source);
    }

    /** 平台判出的主通风机同停。 */
    public boolean isPairMain() {
        return PAIR_MAIN.equals(source);
    }

    /** 平台判出的局扇或主扇同停（按风机组输出）。 */
    public boolean isPairFan() {
        return isPairLocal() || isPairMain();
    }

    /** 报警档、故障档……（分站电源 4002 的"超限"算故障，见 {@link Codes#FAULT_SENSOR_TYPES}） */
    public Level level() {
        return Codes.level(type, sensorType);
    }

    /**
     * 矿上这条能不能顶平台判的那种（能顶的：平台不另报、拿它来"对上"）：报警档的都能，只有<b>馈电异常 003 顶不了读数超限的</b>——
     * 它能挂好几天，挂着的时候真超限，页面上只有旧的"馈电异常"，不响、峰值也留不下（用户 12-12 定，第十五轮 #32）。断电 002 照旧能顶。
     *
     * @param byValue 平台那条是读数到了报警值判的（不是只靠状态位）
     */
    boolean standsFor(boolean byValue) {
        return level() == Level.ALARM && !(byValue && Codes.T_FEED.equals(type));
    }

    /** 报警持续到什么时候：结束了是结束时间（读不出来当开始时间），没结束是 now（矿的钟比库快、开始时间比 now 还晚时是开始时间，别倒过来）。 */
    public LocalDateTime until(LocalDateTime now) {
        return ended ? (end == null ? start : end) : now.isAfter(start) ? now : start;
    }

    /** 报警期间 [start, until] 和 [from, to) 有没有重叠（开始、结束在同一秒的也算占了那一刻）。 */
    public boolean overlaps(LocalDateTime from, LocalDateTime to, LocalDateTime now) {
        LocalDateTime e = until(now);
        return start.isBefore(to) && !e.isBefore(from);
    }
}
