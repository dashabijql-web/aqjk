package com.xkjt.aqjk.screen;

import java.util.List;

/**
 * {@code GET /api/screen} 返回的东西（结构照 web/src/mock/screen.js，逐字段说明见 docs/首页接口字段.md）。
 * 只由 {@link ScreenProjector#project} 按账号能看的矿算出来，里面没有别的矿的任何东西。
 * <b>没取到的是 null，不是 0</b>：几个矿相加的数只加取到了的矿，<b>一个都没取到才是 null</b>（第十二轮 #4），{@link #health} 里写着哪个库缺了。
 *
 * @param updateTime 三个库同一个"现在"（各库最后一次实时成功时库的时钟里最晚的）
 * @param serverTime 后端本机此刻的时钟，<b>每次请求现取</b>（不进缓存）；页面拿它减 health 里的 okAt 算滞后，不用浏览器的时钟（第十二轮 #11）
 * @param startedAt  后端启动的时刻（本机时钟）；页面拿 serverTime − startedAt 分"刚开机还在载入"和"一直没载入"（第十二轮 #12）
 */
    public record ScreenView(String updateTime, String serverTime, String startedAt, Kpi kpi, List<RegionRow> regions,
        List<MineRow> mines, List<KindRow> sensorKinds, List<AlarmRow> alarms, List<HourRow> trend24h, List<DbHealth> health) {

    /** 换上此刻的 serverTime（别的字段原样共用，缓存里那份不动）。 */
    public ScreenView withServerTime(String t) {
        return new ScreenView(updateTime, t, startedAt, kpi, regions, mines, sensorKinds, alarms, trend24h, health);
    }

    /**
     * minesOnline：实时取到了、没离线的矿（报警没载入不扣，第十二轮 #5）；一个矿的实时都没取到是 null。
     * alarmToday / faultToday / alarmYesterday 是短时间反复报的合并后的次数（aqjk.tally.*，3.7b）；alarmTodayRaw / faultTodayRaw 是不合并的原始条数（页面悬停写），
     * alarmTodayPlatform 是 alarmTodayRaw 里平台判出、矿上没有报警记录的几条（矿上原始上报的 = 两个相减，3.10）。
     */
    public record Kpi(int minesTotal, Integer minesOnline, Integer sensors, Integer sensorsOnline, Integer stations,
            Integer alarmNow, Integer faultNow, Integer alarmToday, Integer faultToday, Integer alarmYesterday, Integer alarmTodayRaw,
            Integer faultTodayRaw, Integer alarmTodayPlatform) {}

    public record RegionRow(String key, String name, int total, Integer online, Integer sensors, Integer sensorsOnline,
            Integer alarmNow, Integer faultNow, Integer alarmToday, Integer faultToday) {}

    /**
     * @param status           normal / fault / alarm / offline，加上 unknown（实时或报警一次都没取到，不知道）
     * @param db               数据在哪个库（对 health 用；"最后上传 X 前"= 这个库的 dataTime − lastTime）
     * @param gasBeforeOffline 离线矿：离线前最后看到的、还没恢复的井下甲烷 / CO 报警（超限、断电、馈电异常）；在线是 []，不知道是 null
     * @param gasRemoved       报着井下甲烷 / CO 报警、测点却被删了（失效）的，30 分钟内的；没有是 []，不知道是 null
     */
    public record MineRow(String code, String name, String fullName, String region, String db, String status, String lastTime,
            Integer sensors, Integer sensorsOnline, Integer stations, Integer alarmNow, Integer faultNow, Integer alarmToday,
            Integer faultToday, GasNow ch4At, GasNow coAt, List<Double> ch4Trend, List<Double> coTrend, Integer coAlarm24h,
                Double coTrendAlarm, List<GasPeak> ch4Peaks, List<GasPeak> coPeaks, List<AlarmRow> gasBeforeOffline, List<GasRemovedRow> gasRemoved) {}

    /** removedAt：几点发现测点没了（库的时钟）；alarm：当时在报的那条，value 是报警期间的峰值（不在 alarms 里，也不算进行中）。 */
    public record GasRemovedRow(String removedAt, AlarmRow alarm) {}

    /** 甲烷 / CO 最高值：读数、那个测点自己的报警值、位置（读数是 0 时没有位置）。 */
    public record GasNow(double value, Double alarm, String address, String sensorCode) {}

    public record GasPeak(int hour, String time, double value, String sensorCode, String address) {}

    public record KindRow(String key, String name, Integer total, Integer online, List<KindRegion> regions, List<KindMine> mines) {}

    public record KindRegion(String key, String name, Integer total, Integer online) {}

    public record KindMine(String code, String name, String region, Integer total, Integer online, boolean offline) {}

    /**
     * 一条报警。短时间反复报的合成一行（和今日报警同一个口径，见 {@link Incidents}）。
     * value 是数（模拟量）或文字（开关量的状态）：超限、断电、超量程、预警有；进行中的井下甲烷 / CO 报警（含馈电异常）是此刻读数。
     *
     * @param gas        井下环境甲烷 ch4、CO co，别的 null
     * @param companions 同一事件里一起报的别的类型（如超限时一起报的断电 002）
     * @param start      这一条的开始（合成一行的是最后那次的开始；第一次的看 firstStart）
     * @param seconds    已结束的报着的总秒数（合成一行的是几次加起来）；进行中是 null
     * @param source     MINE 矿上报的 / REALTIME 平台按实时值判出的 / STAT 平台按 5 分钟统计判出的
     * @param unreported 平台判的、等够了矿上还没有报警记录：页面加小标"实时值"（还在等的 90 秒内是 false，不加小标）
     * @param closeReason       平台判的、已结束的怎么结束的：VALUE_RECOVERED 读数恢复、STAT_POINT 统计判的一个时刻，别的（MINE_OFFLINE 矿离线、SENSOR_REMOVED 测点删了、
     *                          ENTERED_CALIBRATION、SENSOR_FAULT、COLLECT_GAP、RULE_CHANGED）不是真恢复，页面别写"恢复"；矿上报的、进行中的是 null
     * @param repeatCount       反复几次（1 = 没反复）；进行中的是第几次
     * @param firstStart        第一次的开始时间（没反复时和 start 一样）
     * @param durationEstimated 起止是估的（5 分钟统计判的，只知道极值时刻）：页面写"&lt;1分"
     * @param readingLost       进行中：测点断线 / 故障、此刻读数不可信，value 是断线前的峰值
     * @param recoveredSince    进行中：矿上还报着、读数已回到报警值以下满 15 分钟，从几点起；不是这种情况是 null
     * @param mergedFromId      平台先判出、后来矿上的记录到了：平台那条原来的 id（页面把静音、弹过没有接过来）；别的是 null
     * @param low               低于下限报的（风速、氧气等）：alarmValue 是下限，页面写"报警下限"
     */
    public record AlarmRow(String id, String mineCode, String mineName, String type, String typeName, String level, String gas,
            List<String> companions, String sensorType, String sensorName, String address, Object value, String unit,
            Double alarmValue, String start, String end, Long seconds, boolean ongoing, String source, boolean unreported, String closeReason,
            int repeatCount,
            String firstStart, boolean durationEstimated, boolean readingLost, String recoveredSince, String mergedFromId, boolean low,
            String sensorCode, MineReport report) {}

    /** 一小时的计数；授权的矿报警都没载入过时全是 null。 */
    public record HourRow(String hour, Integer alarm, Integer fault, Integer info, Integer alarmPrev, Integer faultPrev) {}

    /** 一个库的数据状态（A5 标"滞后""中断"用）。dataTime：最后一次实时成功时库的时钟，一次都没成功是 null。 */
    public record DbHealth(String key, String name, String dataTime, PartView realtime, PartView alarms, PartView reconcile,
            PartView stats) {}

    /** 一类数据的状态。okAt / failAt 是后端本机时钟（和 serverTime 同一个钟）；技术性的出错原因只写日志，不给页面。 */
    public record PartView(boolean loaded, String okAt, String failAt, String errorKind, int failsInRow) {}
}
