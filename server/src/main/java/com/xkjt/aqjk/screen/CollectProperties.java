package com.xkjt.aqjk.screen;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 采集和内存缓存（application.yml 的 aqjk.collect.*，A3）。默认值就是改版计划 A3 定的，一般不用改。
 *
 * @param enabled          false 时不采集（库没连时本来也不采）
 * @param realtimeInterval 实时一轮（库时钟、各矿最后上传、实时表、报警增量）隔多久，上一轮跑完开始算
 * @param alarmLookback    报警增量每次往回多看多久（重叠取、按 ID 合并）。新疆库的 UPDATETIME 像是矿上文件里的时间（比库的时钟还快 70 秒），
 *                         矿的时钟慢多少就要回看多少；30 分钟内改过的行最多一百多行，每 10 秒取一次也不重
 * @param alarmWindowDays  报警在内存里留几天（没结束的不管多久都留）
 * @param alarmReconcile   报警全量对账隔多久（补上增量漏掉的、库里删掉的）
 * @param statsInterval    5 分钟统计隔多久取一次
 * @param statsLookback    5 分钟统计每次往回看多久（矿上晚传的统计也补得上）
 * @param statsChunk       启动时补 24 小时统计，每条查询取多长一段（失败了下一个 5 分钟从断点接着补）
 * @param trendHours       巡视卡曲线几个小时
 * @param eventHours       快照里每个矿给多少小时内开始的报警（近 24 小时 + 前一天同时段 + 当前小时 = 49，多留 3 小时给各库时钟差）
 */
@ConfigurationProperties("aqjk.collect")
public record CollectProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("10s") Duration realtimeInterval,
        @DefaultValue("30m") Duration alarmLookback,
        @DefaultValue("35") int alarmWindowDays,
        @DefaultValue("30m") Duration alarmReconcile,
        @DefaultValue("5m") Duration statsInterval,
        @DefaultValue("60m") Duration statsLookback,
        @DefaultValue("1h") Duration statsChunk,
        @DefaultValue("24") int trendHours,
        @DefaultValue("52") int eventHours) {

    public CollectProperties {
        if (alarmWindowDays < 3) throw new IllegalArgumentException("aqjk.collect.alarm-window-days 至少 3 天（首页要 48 小时）");
        if (eventHours < 49) throw new IllegalArgumentException("aqjk.collect.event-hours 至少 49（近 24 小时 + 前一天同时段 + 当前小时）");
        if (trendHours < 1 || trendHours > 48) throw new IllegalArgumentException("aqjk.collect.trend-hours 要在 1～48");
    }

    /** 默认值（测试用）。 */
    public static CollectProperties defaults() {
        return new CollectProperties(true, Duration.ofSeconds(10), Duration.ofMinutes(30), 35, Duration.ofMinutes(30),
                Duration.ofMinutes(5), Duration.ofMinutes(60), Duration.ofHours(1), 24, 52);
    }
}
