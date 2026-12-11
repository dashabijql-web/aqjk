package com.xkjt.aqjk.screen;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 首页报警计数的口径（application.yml 的 aqjk.tally.*；计划"实时值判出的报警也算"3.7b）。规则见 {@link AlarmTally.Merge}。
 * <b>合不合、合几分钟要问领导</b>（计划"待确认"第一条，带五档对照表）：领导要按矿上的原始条数算，把 merge-gap-seconds 改成 0、重启就回到原口径。
 *
 * @param mergeGapSeconds 同一测点、同一档（报警 / 故障）上一条结束到下一条开始不到这么多秒，算同一次；0 = 不合并。
 *                        默认 180（3 分钟，和平台判的"3 分钟内再越限算同一次"一样）
 * @param mergeExcludeGas true = 井下甲烷 / CO 测点的报警档（超限、断电、馈电异常）不合并（和矿上、省局的气体报警条数完全一致）；故障档照合
 */
@ConfigurationProperties("aqjk.tally")
public record TallyProperties(
        @DefaultValue("180") int mergeGapSeconds,
        @DefaultValue("false") boolean mergeExcludeGas) {

    public TallyProperties {
        if (mergeGapSeconds < 0 || mergeGapSeconds > 3600)
            throw new IllegalArgumentException("aqjk.tally.merge-gap-seconds 要在 0～3600（0 = 不合并）：" + mergeGapSeconds);
    }

    public AlarmTally.Merge merge() {
        return new AlarmTally.Merge(Duration.ofSeconds(mergeGapSeconds), mergeExcludeGas);
    }

    /** 默认值（测试用）。 */
    public static TallyProperties defaults() {
        return new TallyProperties(180, false);
    }
}
