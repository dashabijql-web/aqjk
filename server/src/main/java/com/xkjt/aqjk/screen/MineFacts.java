package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 一个矿此刻的情况（快照里每个矿一份，不可变）。A4 按账号能看的矿挑出来、再汇总成 /api/screen；
 * "今日报警""近 24 小时逐小时"这些要几个矿相加的，用 {@link AlarmTally} 按同一个时刻从 {@link #events} 现算。
 *
 * <p><b>没取到不是 0</b>（第十一轮 #22）：实时一次都没取到时 {@code realtimeLoaded=false}、不算离线、各个数是 0 但不能用；
 * 报警一次都没取到时 {@code events}、{@code ongoing}、{@code gasBeforeOffline} 是 null（A4 必须先看是不是 null，不能当成"0 条报警"）。
 *
 * @param realtimeLoaded   这个库的实时表至少取到过一次
 * @param alarmsLoaded     这个库的报警至少全量载入过一次
 * @param lastUpload       这个矿最后上传的时间（MINE_INFO.LAST_TIME_SERVER，<b>矿上的时钟</b>，哈密比库快 79 秒；只给人看、排查用）
 * @param lastSeen         按库的时钟，最后一次看到这个矿"最后上传"或测点最新时间往前走的时刻（判离线、页面"最后上传 X 前"用这个）
 * @param offline          离线：库连得上，但 mineOfflineMinutes 内没看到这个矿有新数据（库连不上时快照停在最后一次成功的时刻，不会变成离线）
 * @param sensors          有效测点数
 * @param sensorsOnline    有数据的测点数（近 onlineWindowMinutes 有实时值、状态位不是故障类）；离线矿算 0
 * @param stations         有效测点挂在几个分站上（首页现在不显示）
 * @param kinds            传感器在线板块 7 类，顺序同 {@link SensorKind}
 * @param ch4At            甲烷最高值（井下环境、有数据、不在标校）；离线或一个能算的测点都没有时是 null
 * @param coAt             CO 最高值，同上
 * @param ch4Trend         近 trendHours 小时每小时甲烷最高值（5 分钟统计，去掉标校、断线的时段；当前小时并进此刻最高值和确实在超限的峰值），
 *                         最后一个是当前小时；没数据的小时是 null
 * @param coTrend          同上，CO
 * @param events           eventHours 小时内开始的报警（去重后，从新到旧），加上进行中的（不管多久以前开始）和 eventHours 小时内结束的；报警没载入过是 null
 * @param ongoing          进行中的报警（见 SnapshotBuilder），从新到旧；矿离线时是空的；报警没载入过是 null
 * @param gasBeforeOffline 矿离线时：离线前最后看到的、还没恢复的井下甲烷 / CO 报警（第十一轮 #10；A4 给页面，第十二轮 #13）；在线时是空的
 * @param gasRemoved       报着井下甲烷 / CO 报警、测点却从有效测点里没了的（删了 / 失效），30 分钟内的（第十四轮 ②；3.10）；报警或实时没载入过是 null
 */
public record MineFacts(String code, String name, String fullName, String region, boolean realtimeLoaded, boolean alarmsLoaded,
        LocalDateTime lastUpload, LocalDateTime lastSeen, boolean offline, int sensors, int sensorsOnline, int stations,
        List<KindCount> kinds, GasAt ch4At, GasAt coAt, List<Double> ch4Trend, List<Double> coTrend, List<AlarmEvent> events,
        List<LiveAlarm> ongoing, List<LiveAlarm> gasBeforeOffline, List<GasRemoved> gasRemoved,
        List<Rows.Sensor> pointRows, List<Rows.Station> stationRows,
        List<TrendPeak> ch4TrendPeaks, List<TrendPeak> coTrendPeaks,
        List<AlarmEvent> suppressedEvents) {

    /** 兼容旧 21 参数构造（测试里只关注汇总数时不填明细列表） */
    public MineFacts(String code, String name, String fullName, String region, boolean realtimeLoaded, boolean alarmsLoaded,
            LocalDateTime lastUpload, LocalDateTime lastSeen, boolean offline, int sensors, int sensorsOnline, int stations,
            List<KindCount> kinds, GasAt ch4At, GasAt coAt, List<Double> ch4Trend, List<Double> coTrend, List<AlarmEvent> events,
            List<LiveAlarm> ongoing, List<LiveAlarm> gasBeforeOffline, List<GasRemoved> gasRemoved) {
        this(code, name, fullName, region, realtimeLoaded, alarmsLoaded, lastUpload, lastSeen, offline, sensors, sensorsOnline, stations,
                kinds, ch4At, coAt, ch4Trend, coTrend, events, ongoing, gasBeforeOffline, gasRemoved, List.of(), List.of(), List.of(), List.of(),
                List.of());
    }

    /** 兼容旧 23 参数构造（测试里不填逐小时峰值来源测点时默认空列表） */
    public MineFacts(String code, String name, String fullName, String region, boolean realtimeLoaded, boolean alarmsLoaded,
            LocalDateTime lastUpload, LocalDateTime lastSeen, boolean offline, int sensors, int sensorsOnline, int stations,
            List<KindCount> kinds, GasAt ch4At, GasAt coAt, List<Double> ch4Trend, List<Double> coTrend, List<AlarmEvent> events,
            List<LiveAlarm> ongoing, List<LiveAlarm> gasBeforeOffline, List<GasRemoved> gasRemoved,
            List<Rows.Sensor> pointRows, List<Rows.Station> stationRows) {
        this(code, name, fullName, region, realtimeLoaded, alarmsLoaded, lastUpload, lastSeen, offline, sensors, sensorsOnline, stations,
                kinds, ch4At, coAt, ch4Trend, coTrend, events, ongoing, gasBeforeOffline, gasRemoved, pointRows, stationRows, List.of(), List.of(),
                List.of());
    }

    /** 兼容旧 25 参数构造（测试里不填被静默的单台风机切换记录时默认空列表） */
    public MineFacts(String code, String name, String fullName, String region, boolean realtimeLoaded, boolean alarmsLoaded,
            LocalDateTime lastUpload, LocalDateTime lastSeen, boolean offline, int sensors, int sensorsOnline, int stations,
            List<KindCount> kinds, GasAt ch4At, GasAt coAt, List<Double> ch4Trend, List<Double> coTrend, List<AlarmEvent> events,
            List<LiveAlarm> ongoing, List<LiveAlarm> gasBeforeOffline, List<GasRemoved> gasRemoved,
            List<Rows.Sensor> pointRows, List<Rows.Station> stationRows,
            List<TrendPeak> ch4TrendPeaks, List<TrendPeak> coTrendPeaks) {
        this(code, name, fullName, region, realtimeLoaded, alarmsLoaded, lastUpload, lastSeen, offline, sensors, sensorsOnline, stations,
                kinds, ch4At, coAt, ch4Trend, coTrend, events, ongoing, gasBeforeOffline, gasRemoved, pointRows, stationRows,
                ch4TrendPeaks, coTrendPeaks, List.of());
    }

    /** 24 小时气体浓度波形中某一小时最高值对应的来源测点与时刻（供悬停显示与点击直达曲线）。 */
    public record TrendPeak(double value, String sensor, String address, String time) {}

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
     * 进行中的一条报警（同一测点同一次事件只出一条），带上那个测点此刻的读数。矿上报的、平台判的（{@code event.source()}）都在这里（3.9a）。
     *
     * @param event          主报警：同一事件里有超限 001 就是它，否则是报警档的，再否则是和实时表报警状态对上的那条；
     *                       平台判的和矿上报着的断线 / 故障合成一条时是平台那条
     * @param companions     同一事件里别的报警类型（如超限时一起报的断电 002、报着警断了线的 004），从小到大；没有是空的
     * @param value          此刻读数（模拟量）；readingLost 时不能当此刻读数用
     * @param other          此刻读数（开关量 0 / 1）
     * @param text           开关量此刻的文字（读数 0 / 1 按标准 B.2 表示什么，如"停""无风"）；模拟量是 null
     * @param readingLost    此刻读数不可信：测点断线 / 故障（状态位 16 / 32 / 64 / 128、实时表报着断线 / 基站断电 / 基站不通、伴生里有它们），
     *                       或读数太久没更新——页面写报警期间的峰值（断线前峰值），不写此刻读数（断线时常是假的 0；第十四轮 P0-7）
     * @param recoveredSince 矿上报着超限 / 断电、读数却已回到报警值以下（状态位正常、一直有新读数）满 15 分钟时，从几点起（库的时钟）；
     *                       不到 15 分钟、或不是这种情况是 null（页面加注"此刻读数已低于报警值"，3.9c）
     * @param mergedFrom     平台先判出、后来对上了这次矿上记录的那条的 key（主报警没有就看伴生的；见 {@link AlarmEvent#mergedFrom}）；没有是 null
     */
    public record LiveAlarm(AlarmEvent event, List<String> companions, Double value, String other, String text, boolean readingLost,
            LocalDateTime recoveredSince, String mergedFrom) {}

    /**
     * 报着井下甲烷 / CO 报警时测点从有效测点里没了。
     *
     * @param alarm 当时在报的那条（没有此刻读数，页面给报警期间的峰值）
     * @param at    几点发现没了的（库的时钟）
     */
    public record GasRemoved(LiveAlarm alarm, LocalDateTime at) {}
}
