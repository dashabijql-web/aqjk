package com.xkjt.aqjk.anomaly;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * F 纯规则异常发现引擎阈值与局扇-甲烷关联配置（{@code aqjk.anomaly.*}）。
 * 默认阈值基于三个 Oracle 生产库真数据分布核定；局扇-甲烷联动对默认空，待矿上确认配对名单后在配置中填入即可生效。
 */
@ConfigurationProperties(prefix = "aqjk.anomaly")
public record AnomalyProperties(
        @DefaultValue("true") boolean enabled,
        /** 模拟量持续上报但读数纹丝不动判"死数"的最短时长（分钟）；默认 120 分钟（CH4/CO 正常 0.00 基线自动豁免）。 */
        @DefaultValue("120") int deadValueMinutes,
        /** 24 小时内同一测点断线（004）达几次判"频繁断线"；默认 5 次。 */
        @DefaultValue("5") int frequentBreakThreshold,
        /** 24 小时内同一测点超限/断电（001/002）原始条数达几次判"反复超限"；默认 5 次。 */
        @DefaultValue("5") int repeatedOverThreshold,
        /** 矿井正常在线前提下，单个测点超过多少分钟无新读数判"测点停传"；默认 120 分钟。 */
        @DefaultValue("120") int stalePointMinutes,
        /** 局扇停机后关联甲烷上升联动判定配置（默认空，待现场确认对应关系后配置）。 */
        @DefaultValue List<FanGasPair> fanGasPairs,
        /** 成对局扇/主扇中单台停机并报警且备机持续顶班满多少分钟后，在异常线索中给出橙色检修提示；默认 30 分钟。 */
        @DefaultValue("30") int singleFanTimeoutMinutes) {

    public record FanGasPair(String mineCode, String fanSensorCode, String ch4SensorCode,
            @DefaultValue("0.15") double riseDelta, @DefaultValue("15") int windowMinutes) {}

    public static AnomalyProperties defaults() {
        return new AnomalyProperties(true, 120, 5, 5, 120, List.of(), 30);
    }
}
