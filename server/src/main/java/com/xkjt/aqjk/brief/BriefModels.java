package com.xkjt.aqjk.brief;

import java.util.List;

/** E 每日安全简报的数据模型：确定性事实包（FactsPacket）与经防幻觉校验的结构化简报（BriefContent）。 */
public final class BriefModels {

    private BriefModels() {}

    /** 昨日气体（甲烷/CO）超限明细（单条事实）。 */
    public record GasOverFact(String mine, String mineName, String sensor, String address, String gasName,
            double peakValue, String unit, int durationMinutes, int count, String reason) {}

    /** 单矿昨日汇总事实。 */
    public record MineStatFact(String mine, String mineName, String region,
            int alarmCount, int prevAlarmCount, int faultCount, int gasOverCount, double surgePct) {}

    /** 异常线索摘要（来自 F 纯规则异常引擎 Top 5）。 */
    public record AnomalyFact(String mine, String mineName, String sensor, String address,
            String rule, String ruleName, String severity, String title, Double metricValue, String metricUnit) {}

    /**
     * 事实数据包：100% 由 Java 确定性统计计算得出，既作为大模型唯一输入源，也是防幻觉校验器的唯一数值/实体真值表。
     */
    public record FactsPacket(String reportDate, String generatedAt,
            int alarmTotal, int alarmPrevDay, int alarm7dAvg,
            int faultTotal, int faultPrevDay, int fault7dAvg,
            int ch4OverCount, int coOverCount,
            List<GasOverFact> gasOvers,
            List<MineStatFact> mineStats,
            List<MineStatFact> surgeMines,
            List<AnomalyFact> topAnomalies,
            List<String> missingMines,
            String dbHealthNote) {}

    /** 简报重点条目（每条支持前端一键下钻定位到目标矿/测点曲线）。 */
    public record BriefFinding(String mine, String mineName, String sensor, String title,
            String detail, String severity, String jumpTarget) {}

    /** 简报今日关注项。 */
    public record BriefWatchItem(String mine, String mineName, String sensor, String text) {}

    /** 最终落盘/展示的结构化每日安全简报。 */
    public record BriefContent(String reportDate, String headline, String overview,
            List<BriefFinding> findings, List<BriefWatchItem> watchItems,
            String dataNote, String plainText,
            boolean aiGenerated, String attribution, String modelName,
            List<String> missingMines) {}

    /** 左侧 30 天日历列表的轻量化摘要项。 */
    public record BriefIndexItem(String reportDate, String headline, boolean aiGenerated,
            int alarmTotal, int faultTotal, int gasOverTotal, boolean hasMissingData) {}

    /** GET /api/briefs 返回体。 */
    public record BriefListView(List<BriefIndexItem> dates, BriefContent latest) {}
}
