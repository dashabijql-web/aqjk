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
     * alarmToday / faultToday / alarmYesterday 是短时间反复报的合并后的次数（aqjk.tally.*，3.7b）；alarmTodayRaw / faultTodayRaw 是不合并的原始条数（页面悬停写）。
     */
    public record Kpi(int minesTotal, Integer minesOnline, Integer sensors, Integer sensorsOnline, Integer stations,
            Integer alarmNow, Integer faultNow, Integer alarmToday, Integer faultToday, Integer alarmYesterday, Integer alarmTodayRaw,
            Integer faultTodayRaw) {}

    public record RegionRow(String key, String name, int total, Integer online, Integer sensors, Integer sensorsOnline,
            Integer alarmNow, Integer faultNow, Integer alarmToday, Integer faultToday) {}

    /**
     * @param status           normal / fault / alarm / offline，加上 unknown（实时或报警一次都没取到，不知道）
     * @param db               数据在哪个库（对 health 用；"最后上传 X 前"= 这个库的 dataTime − lastTime）
     * @param gasBeforeOffline 离线矿：离线前最后看到的、还没恢复的井下甲烷 / CO 报警（超限、断电、馈电异常）；在线是 []，不知道是 null
     */
    public record MineRow(String code, String name, String fullName, String region, String db, String status, String lastTime,
            Integer sensors, Integer sensorsOnline, Integer stations, Integer alarmNow, Integer faultNow, Integer alarmToday,
            Integer faultToday, GasNow ch4At, GasNow coAt, List<Double> ch4Trend, List<Double> coTrend, Integer coAlarm24h,
            Double coTrendAlarm, List<AlarmRow> gasBeforeOffline) {}

    /** 甲烷 / CO 最高值：读数、那个测点自己的报警值、位置（读数是 0 时没有位置）。 */
    public record GasNow(double value, Double alarm, String address) {}

    public record KindRow(String key, String name, Integer total, Integer online, List<KindRegion> regions, List<KindMine> mines) {}

    public record KindRegion(String key, String name, Integer total, Integer online) {}

    public record KindMine(String code, String name, String region, Integer total, Integer online, boolean offline) {}

    /**
     * 一条报警。value 是数（模拟量）或文字（开关量的状态）：超限、断电、超量程、预警有；进行中的井下甲烷 / CO 报警（含馈电异常）是此刻读数。
     *
     * @param gas        井下环境甲烷 ch4、CO co，别的 null
     * @param companions 同一事件里一起报的别的类型（如超限时一起报的断电 002）
     */
    public record AlarmRow(String id, String mineCode, String mineName, String type, String typeName, String level, String gas,
            List<String> companions, String sensorType, String sensorName, String address, Object value, String unit,
            Double alarmValue, String start, String end, Long seconds, boolean ongoing) {}

    /** 一小时的计数；授权的矿报警都没载入过时全是 null。 */
    public record HourRow(String hour, Integer alarm, Integer fault, Integer info, Integer alarmPrev, Integer faultPrev) {}

    /** 一个库的数据状态（A5 标"滞后""中断"用）。dataTime：最后一次实时成功时库的时钟，一次都没成功是 null。 */
    public record DbHealth(String key, String name, String dataTime, PartView realtime, PartView alarms, PartView reconcile,
            PartView stats) {}

    /** 一类数据的状态。okAt / failAt 是后端本机时钟（和 serverTime 同一个钟）；技术性的出错原因只写日志，不给页面。 */
    public record PartView(boolean loaded, String okAt, String failAt, String errorKind, int failsInRow) {}
}
