package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;

/** 从库里读出来的几种行（只留要用的列）。时间列都是 CHAR(19)，读不出来的是 null。 */
public final class Rows {

    private Rows() {}

    /**
     * 实时表 SENSOR_INFO 的一个有效测点（IS_VALID='Y' AND IS_NEW='Y'）。
     *
     * @param alarmMax    这个测点自己的报警上限（ALARM_MAX，库里是字符串；空的、不是数的是 null）
     * @param value       模拟量读数（SENSOR_VALUE_NUM）
     * @param other       开关量等的读数（SENSOR_VALUE_OTHER）
     * @param warn        报警状态（WARN_STATUS，报警类型编码；没报警是 null）
     * @param status      测点状态（SENSOR_STATUS10，见 {@link Codes}；库里是空的当 0）
     * @param valueTime   最后一次实时值的时间（UPDATETIME_VALUE，矿上的时钟）
     * @param onDes       开关量读数是 1 时的文字（ON_DES，如"开""有风""有烟""复电"）。页面不用（按标准 B.2，见 SensorTypes），留着排查
     * @param offDes      读数是 0 时的文字（OFF_DES，如"停""无风""无烟""断电"）
     * @param alarmMin    报警下限（ALARM_MIN；氧气、风速这类低于它算报警；0、空的当没有，判定时再按类型白名单挑）
     * @param disAlarmMax 解除上限（DIS_ALARM_MAX：读数回到它以下算报警解除）
     * @param disAlarmMin 解除下限（DIS_ALARM_MIN）
     * @param cutoffMax   断电值（CUTOFF_MAX）
     * @param valueType   测点值类型（SENSOR_VALUE_TYPE：MN 模拟量、KG 开关量…）
     * @param recoverMax  复电值（RECOVER_MAX，B 测点历史曲线开关可选叠加）
     * @param relate      关联关系（RELATE：含局扇/主扇主备关联 Z-测点编码、断电关联 D-测点编码等）
     */
    public record Sensor(String code, String mine, String station, String type, String address, Double alarmMax, String unit,
            Double value, String other, String warn, int status, LocalDateTime valueTime, String onDes, String offDes,
            Double alarmMin, Double disAlarmMax, Double disAlarmMin, Double cutoffMax, String valueType, Double recoverMax,
            String relate) {

        public Sensor(String code, String mine, String station, String type, String address, Double alarmMax, String unit,
                Double value, String other, String warn, int status, LocalDateTime valueTime, String onDes, String offDes,
                Double alarmMin, Double disAlarmMax, Double disAlarmMin, Double cutoffMax, String valueType) {
            this(code, mine, station, type, address, alarmMax, unit, value, other, warn, status, valueTime, onDes, offDes,
                    alarmMin, disAlarmMax, disAlarmMin, cutoffMax, valueType, null, null);
        }

        public Sensor(String code, String mine, String station, String type, String address, Double alarmMax, String unit,
                Double value, String other, String warn, int status, LocalDateTime valueTime, String onDes, String offDes,
                Double alarmMin, Double disAlarmMax, Double disAlarmMin, Double cutoffMax, String valueType, Double recoverMax) {
            this(code, mine, station, type, address, alarmMax, unit, value, other, warn, status, valueTime, onDes, offDes,
                    alarmMin, disAlarmMax, disAlarmMin, cutoffMax, valueType, recoverMax, null);
        }
    }

    /**
     * 分站表 STATION_INFO 的一个有效分站（IS_VALID='Y' AND IS_NEW='Y'）。
     * 按《煤安监办〔2019〕42 号》：STATION_STATUS 0=通讯正常 / 1=通讯中断 / 2=故障 / 9=未知；
     * STATION_POWER_STATUS 1=交流正常 / 2=直流备电 / 0=断电或故障 / 9=未知。
     */
    public record Station(String code, String mine, String address, String status, String powerStatus, LocalDateTime valueTime) {}

    /**
     * 报警表 SENSOR_ALARM_年 的一行。
     *
     * @param ended     ENDTIME 不是空的（结束时间读不出来时 end 是 null，但照样算结束了）
     * @param updated   UPDATETIME 原样（个别行被旧系统写成了"管理员"，只在挑重复行时比大小用）
     * @param minValue  报警期间最小值（MIN_VALUE）：低于下限报的（风速、氧气、井口温度等）看它
     * @param reason    矿上填报的报警原因（REASON）
     * @param handle    矿上填报的处理措施（HANDLE）
     * @param addTime   矿上填报原因/措施的录入时间（ADDTIME）
     * @param addPeople 矿上填报人（ADDPEOPLE）
     */
    public record Alarm(String id, String sensor, String mine, String address, String unit, String type, LocalDateTime start,
            LocalDateTime end, boolean ended, Double maxValue, String updated, Double minValue,
            String reason, String handle, LocalDateTime addTime, String addPeople) {
        public Alarm(String id, String sensor, String mine, String address, String unit, String type, LocalDateTime start,
                LocalDateTime end, boolean ended, Double maxValue, String updated) {
            this(id, sensor, mine, address, unit, type, start, end, ended, maxValue, updated, null, null, null, null, null);
        }

        public Alarm(String id, String sensor, String mine, String address, String unit, String type, LocalDateTime start,
                LocalDateTime end, boolean ended, Double maxValue, String updated, Double minValue) {
            this(id, sensor, mine, address, unit, type, start, end, ended, maxValue, updated, minValue, null, null, null, null);
        }
    }

    /**
     * 日表 SENSOR_MONITOR_年月日 的一条实时读数（矿上传的每一条都在，实时表只有最新一条）。
     *
     * @param time   UPDATETIME（矿上的时钟，和统计的极值时刻、实时表的 UPDATETIME_VALUE 是同一个钟）
     * @param status 状态位（STATUS，见 {@link Codes}；空的当 0）
     * @param value  读数原样（SENSOR_VALUE，字符串）
     */
    public record Reading(LocalDateTime time, int status, String value) {}

    /**
     * 日表的一条读数，带测点编码（停机补算一次取一段时间里这个库所有矿的，见 {@link MonitorBackfill}）。列的意思同 {@link Reading}。
     */
    public record Monitor(String sensor, LocalDateTime time, int status, String value) {}

    /**
     * 5 分钟统计 SENSOR_STATISTIC_年月 的一行。开始、结束是矿上标的时段（12-11 查过：玉华整体标晚一个 5 分钟、郭家河一半照抄上一段、
     * 新疆几个测点极值时刻早正好 100 万秒，见计划"实时值判出的报警也算"3.1），判报警时以极值时刻为准。
     *
     * @param maxTime 最大值时刻（MAXTIME；读不出来是 null）
     * @param min     最小值（MIN_VALUE）
     * @param minTime 最小值时刻（MINTIME）
     * @param avg     平均值（AVERAGE）
     */
    public record Stat(String sensor, String mine, LocalDateTime start, LocalDateTime end, Double max, LocalDateTime maxTime,
            Double min, LocalDateTime minTime, Double avg) {

        /** 只有最大值的（曲线只用它；测试里造数用） */
        public Stat(String sensor, String mine, LocalDateTime start, LocalDateTime end, Double max) {
            this(sensor, mine, start, end, max, null, null, null, null);
        }
    }
}
