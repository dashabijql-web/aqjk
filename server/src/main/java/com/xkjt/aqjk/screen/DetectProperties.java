package com.xkjt.aqjk.screen;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 平台自己判报警（application.yml 的 aqjk.detect.*；计划"实时值判出的报警也算"，口径见 docs/布局评审-Gemini-第十四轮.md 的"用户的决定"）。
 *
 * @param enabled        false 时不判（只看矿上报的）
 * @param ycbjGrace      判出来以后等矿上的报警记录多久，过了还没有才记"矿上没传"（12-11 量的入库延迟：陕甘十几秒、新疆最多 58 秒）
 * @param mergeGap       平台判的：读数恢复后这么久之内又越限，算同一次（用户 12-11 18:47 同意）
 * @param calibrateStuck 标校位连着挂这么久就不再信（近 30 天标校最长 22 分钟，用户 12-11 同意 30 分钟）
 * @param statusTrail    只靠状态位（读数没超）判的：矿上同一测点的报警结束后这么久之内不判（状态位比矿上的报警多挂 1～5 分钟）
 * @param matchSlack     和矿上的报警对的时候，前后各放宽多少（实时 1 分钟一个读数，和矿上报警的秒级时间对不齐）
 * @param ycbjEndSlack   矿上的报警结束后，读数时间在这么久以内的还当是结束前的旧读数，不另开
 * @param heartbeat      进行中的，读数没变也隔这么久写一次本地库
 * @param ruleVersion    规则版本（存进每条记录：以后改了规则，旧记录不回头改）
 */
@ConfigurationProperties("aqjk.detect")
public record DetectProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("90s") Duration ycbjGrace,
        @DefaultValue("3m") Duration mergeGap,
        @DefaultValue("30m") Duration calibrateStuck,
        @DefaultValue("6m") Duration statusTrail,
        @DefaultValue("2m") Duration matchSlack,
        @DefaultValue("90s") Duration ycbjEndSlack,
        @DefaultValue("60s") Duration heartbeat,
        @DefaultValue("2026-12-11") String ruleVersion) {

    /** 默认值（测试用）。 */
    public static DetectProperties defaults() {
        return new DetectProperties(true, Duration.ofSeconds(90), Duration.ofMinutes(3), Duration.ofMinutes(30), Duration.ofMinutes(6),
                Duration.ofMinutes(2), Duration.ofSeconds(90), Duration.ofSeconds(60), "2026-12-11");
    }
}
