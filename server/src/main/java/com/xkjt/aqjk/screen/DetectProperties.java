package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.util.Map;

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
 * @param gapMin         停机补算（3.8）：判定停了这么久以上才按日表补（正常发版重启不到 2 分钟，靠实时接上）
 * @param gapMax         最多往回补多久（再早的不补，记日志）
 * @param gapSlice       补的时候一次取多长一段日表（段与段之间把采集线程让给实时一轮）。12-12 从 Mac 连真库量：15 分钟一段新疆 3.3 秒、托管 2～2.6 秒，
 *                       超过 2 秒的慢查询线；5 分钟一段最长新疆 1.2 秒、托管 0.7 秒、陕甘 0.3 秒（服务器上新疆库在本机，更快）
 * @param watermarkEvery "判到哪了"隔多久记一次本机库（collect_watermark；重启后从这算缺口）
 * @param mineEndSlack   个别矿的 ycbjEndSlack（矿编码 → 多久；没写的矿用上面那个）。哈密能源的实时数据比它自己的报警、统计晚将近 3 分钟：
 *                       12-05 风速超限矿上报到 10:20:59，同一次 10:22:41～10:23:41 才在实时里出现，90 秒挡不住、平台又另开一条"矿上没传"。
 *                       用户 12-12 定哈密放宽到 4 分钟，矿上把延迟修好就从 application.yml 去掉。矿上的标校记录（007）结束后这么久以内的实时超限也不判（同一天定）：
 *                       12-09 CO 标校 11:11:52 结束，实时 11:15:36 标校位没了、读数还停在标气上
 * @param fanDualStopEnabled true = 启用成对局扇/主扇同停判别与单机正常切换静默（用户 2026-12-15 确认）
 * @param fanDualStopGrace   成对风机全部为停（0）持续满多久才判正式同停，防主备自动切换 2～3 秒瞬间全 0 误报（默认 15 秒）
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
        @DefaultValue("2026-12-11") String ruleVersion,
        @DefaultValue("2m") Duration gapMin,
        @DefaultValue("48h") Duration gapMax,
        @DefaultValue("5m") Duration gapSlice,
        @DefaultValue("60s") Duration watermarkEvery,
        @DefaultValue Map<String, Duration> mineEndSlack,
        @DefaultValue("true") boolean fanDualStopEnabled,
        @DefaultValue("15s") Duration fanDualStopGrace) {

    public DetectProperties {
        if (gapSlice.isZero() || gapSlice.isNegative()) throw new IllegalArgumentException("aqjk.detect.gap-slice 要大于 0");
        if (gapMax.compareTo(gapMin) < 0) throw new IllegalArgumentException("aqjk.detect.gap-max 不能比 gap-min 小");
        if (fanDualStopGrace == null || fanDualStopGrace.isNegative() || fanDualStopGrace.compareTo(Duration.ofMinutes(5)) > 0)
            throw new IllegalArgumentException("aqjk.detect.fan-dual-stop-grace 要在 0～5 分钟之间");
        mineEndSlack = Map.copyOf(mineEndSlack);
        mineEndSlack.forEach((mine, d) -> {
            if (d.isNegative() || d.compareTo(Duration.ofMinutes(30)) > 0)
                throw new IllegalArgumentException("aqjk.detect.mine-end-slack." + mine + " 要在 0～30 分钟之间");
        });
    }

    /** 这个矿的报警结束后，读数时间在多久以内的还当是结束前的旧读数 */
    Duration endSlack(String mine) {
        return mineEndSlack.getOrDefault(mine, ycbjEndSlack);
    }

    /** 默认值，加上 application.yml 里写的那个矿（测试用；和 application.yml 一不一样由 AqjkApplicationTests 看着）。 */
    public static DetectProperties defaults() {
        return new DetectProperties(true, Duration.ofSeconds(90), Duration.ofMinutes(3), Duration.ofMinutes(30), Duration.ofMinutes(6),
                Duration.ofMinutes(2), Duration.ofSeconds(90), Duration.ofSeconds(60), "2026-12-11", Duration.ofMinutes(2), Duration.ofHours(48),
                Duration.ofMinutes(5), Duration.ofSeconds(60), Map.of("652201028630", Duration.ofMinutes(4)),
                true, Duration.ofSeconds(15));
    }
}
