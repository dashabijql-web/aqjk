package com.xkjt.aqjk.screen;

import java.util.List;

/**
 * {@code GET /api/screen} 返回的东西（结构照 web/src/mock/screen.js，逐字段说明见 docs/首页接口字段.md）。
 * 只由 {@link ScreenProjector#project} 按账号能看的矿算出来，里面没有别的矿的任何东西。
 * <b>没取到的是 null，不是 0</b>（几个矿相加的数只加取到了的矿，{@link #health} 里写着哪个库缺了）。
 */
public record ScreenView(String updateTime, Kpi kpi, List<RegionRow> regions, List<MineRow> mines, List<KindRow> sensorKinds,
        List<AlarmRow> alarms, List<HourRow> trend24h, List<DbHealth> health) {

    public record Kpi(int minesTotal, int minesOnline, int sensors, int sensorsOnline, int stations, int alarmNow, int faultNow,
            int alarmToday, int faultToday, int alarmYesterday) {}

    public record RegionRow(String key, String name, int total, int online, int sensors, int sensorsOnline, int alarmNow,
            int faultNow, int alarmToday, int faultToday) {}

    /**
     * @param status normal / fault / alarm / offline，加上 unknown（实时或报警一次都没取到，不知道）
     * @param db     数据在哪个库（对 health 用）
     */
    public record MineRow(String code, String name, String fullName, String region, String db, String status, String lastTime,
            Integer sensors, Integer sensorsOnline, Integer stations, Integer alarmNow, Integer faultNow, Integer alarmToday,
            Integer faultToday, GasNow ch4At, GasNow coAt, List<Double> ch4Trend, List<Double> coTrend, Integer coAlarm24h,
            Double coTrendAlarm) {}

    /** 甲烷 / CO 最高值：读数、那个测点自己的报警值、位置（读数是 0 时没有位置）。 */
    public record GasNow(double value, Double alarm, String address) {}

    public record KindRow(String key, String name, int total, int online, List<KindRegion> regions, List<KindMine> mines) {}

    public record KindRegion(String key, String name, int total, int online) {}

    public record KindMine(String code, String name, String region, Integer total, Integer online, boolean offline) {}

    /**
     * 一条报警。value 是数（模拟量）或文字（开关量的状态），只有超限、断电、超量程、预警有。
     *
     * @param gas        井下环境甲烷 ch4、CO co，别的 null
     * @param companions 同一事件里一起报的别的类型（如超限时一起报的断电 002）
     */
    public record AlarmRow(String id, String mineCode, String mineName, String type, String typeName, String level, String gas,
            List<String> companions, String sensorType, String sensorName, String address, Object value, String unit,
            Double alarmValue, String start, String end, Long seconds, boolean ongoing) {}

    public record HourRow(String hour, int alarm, int fault, int info, int alarmPrev, int faultPrev) {}

    /** 一个库的数据状态（A5 标"滞后""中断"用）。dataTime：最后一次实时成功时库的时钟，一次都没成功是 null。 */
    public record DbHealth(String key, String name, String dataTime, PartView realtime, PartView alarms, PartView reconcile,
            PartView stats) {}

    /** 一类数据的状态。okAt / failAt 是后端本机时钟；技术性的出错原因只写日志，不给页面。 */
    public record PartView(boolean loaded, String okAt, String failAt, String errorKind, int failsInRow) {}
}
