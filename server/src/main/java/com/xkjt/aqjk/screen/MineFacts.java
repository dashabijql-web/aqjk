package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 一个矿此刻的情况（快照里每个矿一份，不可变）。A4 按账号能看的矿挑出来、再汇总成 /api/screen；
 * "今日报警""近 24 小时逐小时"这些要几个矿相加的，用 {@link AlarmTally} 按同一个时刻从 {@link #events} 现算。
 *
 * @param lastUpload    服务器最后收到这个矿文件的时间（MINE_INFO.LAST_TIME_SERVER），没有是 null
 * @param offline       离线：lastUpload 是空的、或者超过 mineOfflineMinutes 没上传
 * @param sensors       有效测点数
 * @param sensorsOnline 有数据的测点数（近 onlineWindowMinutes 有实时值、状态位不是故障类）；离线矿算 0
 * @param stations      有效测点挂在几个分站上（首页现在不显示分站数）
 * @param kinds         传感器在线板块 7 类，顺序同 {@link SensorKind}
 * @param ch4At         甲烷最高值（井下环境、有数据、不在标校）；离线或一个能算的测点都没有时是 null
 * @param coAt          CO 最高值，同上
 * @param ch4Trend      近 trendHours 小时每小时甲烷最高值（5 分钟统计，去掉标校、断线的时段），最后一个是当前小时；没数据的小时是 null
 * @param coTrend       同上，CO
 * @param events        eventHours 小时内开始的报警（去重后，从新到旧），加上进行中的（不管多久以前开始）
 * @param ongoing       进行中的报警（报警表没结束 + 实时表报警状态是同一类型 + 矿在线），从新到旧
 */
public record MineFacts(String code, String name, String region, LocalDateTime lastUpload, boolean offline, int sensors,
        int sensorsOnline, int stations, List<KindCount> kinds, GasAt ch4At, GasAt coAt, List<Double> ch4Trend,
        List<Double> coTrend, List<AlarmEvent> events, List<LiveAlarm> ongoing) {

    /** 一类传感器：有效测点数、有数据的个数。 */
    public record KindCount(SensorKind kind, int total, int online) {}

    /**
     * 甲烷 / CO 最高值。
     *
     * @param alarm   那个测点自己的报警值（ALARM_MAX）
     * @param address 读数是 0 时不写位置（全矿都是 0，写哪个测点都没意义）
     */
    public record GasAt(double value, Double alarm, String address, String sensor) {}

    /**
     * 进行中的一条报警，带上那个测点此刻的读数（模拟量 value，开关量 other）。
     */
    public record LiveAlarm(AlarmEvent event, Double value, String other) {}
}
