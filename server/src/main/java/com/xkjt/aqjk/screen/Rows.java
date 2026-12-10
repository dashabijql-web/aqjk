package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;

/** 从库里读出来的几种行（只留要用的列）。时间列都是 CHAR(19)，读不出来的是 null。 */
public final class Rows {

    private Rows() {}

    /**
     * 实时表 SENSOR_INFO 的一个有效测点（IS_VALID='Y' AND IS_NEW='Y'）。
     *
     * @param alarmMax  这个测点自己的报警上限（ALARM_MAX，库里是字符串；空的、不是数的是 null）
     * @param value     模拟量读数（SENSOR_VALUE_NUM）
     * @param other     开关量等的读数（SENSOR_VALUE_OTHER）
     * @param warn      报警状态（WARN_STATUS，报警类型编码；没报警是 null）
     * @param status    测点状态（SENSOR_STATUS10，见 {@link Codes}；库里是空的当 0）
     * @param valueTime 最后一次实时值的时间（UPDATETIME_VALUE，矿上的时钟）
     * @param onDes     开关量读数是 1 时的文字（ON_DES，如"开""有风""有烟""复电"）。页面不用（按标准 B.2，见 SensorTypes），留着排查
     * @param offDes    读数是 0 时的文字（OFF_DES，如"停""无风""无烟""断电"）
     */
    public record Sensor(String code, String mine, String station, String type, String address, Double alarmMax, String unit,
            Double value, String other, String warn, int status, LocalDateTime valueTime, String onDes, String offDes) {}

    /**
     * 报警表 SENSOR_ALARM_年 的一行。
     *
     * @param ended   ENDTIME 不是空的（结束时间读不出来时 end 是 null，但照样算结束了）
     * @param updated UPDATETIME 原样（个别行被旧系统写成了"管理员"，只在挑重复行时比大小用）
     */
    public record Alarm(String id, String sensor, String mine, String address, String unit, String type, LocalDateTime start,
            LocalDateTime end, boolean ended, Double maxValue, String updated) {}

    /** 5 分钟统计 SENSOR_STATISTIC_年月 的一行（只留最大值）。 */
    public record Stat(String sensor, String mine, LocalDateTime start, LocalDateTime end, Double max) {}
}
