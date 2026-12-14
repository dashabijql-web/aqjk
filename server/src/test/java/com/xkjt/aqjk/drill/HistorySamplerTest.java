package com.xkjt.aqjk.drill;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.drill.HistorySampler.RawPoint;
import com.xkjt.aqjk.drill.HistorySampler.SampledRaw;
import com.xkjt.aqjk.drill.HistorySampler.StatPoint;
import com.xkjt.aqjk.screen.Codes;

/** 测点历史抽稀、开关量压缩、玉华偏移修正、新疆 100 万秒修正与断弧检测单元测试。 */
class HistorySamplerTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 13, 0, 0, 0);

    @Test
    void 模拟量2000点以内原样保留_超过2000点按MinMax分桶抽稀且绝不丢失尖峰() {
        List<RawPoint> small = new ArrayList<>();
        for (int i = 0; i < 500; i++) small.add(new RawPoint(T0.plusSeconds(i * 10L), 0.12, "0.12", 0, false));
        SampledRaw s1 = HistorySampler.sampleAnalogRaw(small);
        assertThat(s1.downsampled()).isFalse();
        assertThat(s1.rawCount()).isEqualTo(500);
        assertThat(s1.points()).hasSize(500);

        // 造 5000 点（跨 24h），中间埋入一个 2.85% 的瞬间尖峰和一个 0.01% 的瞬间低谷
        List<RawPoint> large = new ArrayList<>();
        for (int i = 0; i < 5000; i++) {
            double v = (i == 2345) ? 2.85 : (i == 3456) ? 0.01 : 0.18 + (i % 7) * 0.01;
            large.add(new RawPoint(T0.plusSeconds(i * 15L), v, String.valueOf(v), 0, false));
        }
        SampledRaw s2 = HistorySampler.sampleAnalogRaw(large);
        assertThat(s2.downsampled()).isTrue();
        assertThat(s2.rawCount()).isEqualTo(5000);
        assertThat(s2.points().size()).isLessThanOrEqualTo(HistorySampler.BUCKET_COUNT * 2);
        // 尖峰与低谷必须 100% 留存且保持时间升序
        assertThat(s2.points()).anySatisfy(p -> assertThat(p.value()).isEqualTo(2.85));
        assertThat(s2.points()).anySatisfy(p -> assertThat(p.value()).isEqualTo(0.01));
        for (int i = 1; i < s2.points().size(); i++) {
            assertThat(s2.points().get(i).time()).isAfterOrEqualTo(s2.points().get(i - 1).time());
        }
    }

    @Test
    void 超过15分钟静默或故障状态位正确标注断弧并置空故障假零值() {
        List<RawPoint> pts = List.of(
                new RawPoint(T0, 0.20, "0.20", 0, false),
                new RawPoint(T0.plusMinutes(1), 0.0, "0", Codes.ST_SENSOR_FAULT, false),
                new RawPoint(T0.plusMinutes(2), 0.22, "0.22", 0, false),
                new RawPoint(T0.plusMinutes(30), 0.25, "0.25", 0, false));
        SampledRaw r = HistorySampler.sampleAnalogRaw(pts);
        assertThat(r.points().get(0).gapAfter()).isFalse();
        assertThat(r.points().get(1).value()).isNull(); // 传感器故障假零值置空
        assertThat(r.points().get(1).gapAfter()).isTrue();
        assertThat(r.points().get(2).gapAfter()).isTrue(); // 后续静默 28 分钟
        assertThat(r.points().get(3).gapAfter()).isFalse();
    }

    @Test
    void 开关量跳变压缩只留首尾与变化点_且持续30分钟状态不变绝不误标成断线() {
        List<RawPoint> sw = new ArrayList<>();
        // 连续 30 分钟每分钟一条正常“有风”读数（无任何断线）
        for (int m = 0; m < 30; m++) sw.add(new RawPoint(T0.plusMinutes(m), 1.0, "1", 0, false));
        // 第 30～31 分钟变“无风”
        sw.add(new RawPoint(T0.plusMinutes(30), 0.0, "0", 0, false));
        sw.add(new RawPoint(T0.plusMinutes(31), 0.0, "0", 0, false));
        // 第 32～46 分钟恢复“有风”
        for (int m = 32; m <= 46; m++) sw.add(new RawPoint(T0.plusMinutes(m), 1.0, "1", 0, false));

        SampledRaw r = HistorySampler.compressSwitchRaw(sw);
        assertThat(r.downsampled()).isTrue();
        assertThat(r.points()).extracting(RawPoint::time).containsExactly(
                T0, T0.plusMinutes(30), T0.plusMinutes(32), T0.plusMinutes(46));
        assertThat(r.points()).noneMatch(RawPoint::gapAfter);

        // 真正存在 25 分钟原始静默停传时，仍需准确保留断弧前后两点并标 gapAfter=true
        List<RawPoint> withGap = List.of(
                new RawPoint(T0, 1.0, "1", 0, false),
                new RawPoint(T0.plusMinutes(1), 1.0, "1", 0, false),
                new RawPoint(T0.plusMinutes(26), 1.0, "1", 0, false),
                new RawPoint(T0.plusMinutes(27), 1.0, "1", 0, false));
        SampledRaw rg = HistorySampler.compressSwitchRaw(withGap);
        assertThat(rg.points()).extracting(RawPoint::time).containsExactly(
                T0, T0.plusMinutes(1), T0.plusMinutes(26), T0.plusMinutes(27));
        assertThat(rg.points().get(0).gapAfter()).isFalse();
        assertThat(rg.points().get(1).gapAfter()).isTrue();
        assertThat(rg.points().get(2).gapAfter()).isFalse();
    }

    @Test
    void 玉华5分钟统计自适应回调5分钟_且厂家修好后不误移() {
        // 典型玉华偏移行：标称 10:05~10:10，但 maxTime/minTime 都在 10:00~10:05
        LocalDateTime slot = LocalDateTime.of(2026, 12, 13, 10, 5, 0);
        StatPoint shifted = new StatPoint(slot, slot.plusMinutes(5), 0.19, 0.17, 0.16,
                LocalDateTime.of(2026, 12, 13, 10, 2, 15),
                LocalDateTime.of(2026, 12, 13, 10, 0, 41), false, null, false);
        // 厂家修好后的正常行：maxTime/minTime 都在 10:10~10:15
        LocalDateTime slot2 = LocalDateTime.of(2026, 12, 13, 10, 10, 0);
        StatPoint normal = new StatPoint(slot2, slot2.plusMinutes(5), 0.21, 0.18, 0.17,
                LocalDateTime.of(2026, 12, 13, 10, 12, 10),
                LocalDateTime.of(2026, 12, 13, 10, 10, 30), false, null, false);

        List<StatPoint> out = HistorySampler.normalizeStats(HistorySampler.YUHUA_MINE, List.of(shifted, normal));
        assertThat(out).hasSize(2);
        assertThat(out.get(0).time()).isEqualTo(LocalDateTime.of(2026, 12, 13, 10, 0, 0));
        assertThat(out.get(0).shifted()).isTrue();
        assertThat(out.get(0).originalSlotStart()).isEqualTo(slot);

        assertThat(out.get(1).time()).isEqualTo(slot2);
        assertThat(out.get(1).shifted()).isFalse();
    }

    @Test
    void 新疆100万秒极值时刻修正() {
        LocalDateTime slot = LocalDateTime.of(2026, 12, 13, 10, 0, 0);
        LocalDateTime earlyByMillion = slot.plusSeconds(120).minusSeconds(1_000_000L);
        StatPoint xjRow = new StatPoint(slot, slot.plusMinutes(5), 12.5, 11.2, 10.1,
                earlyByMillion, earlyByMillion, false, null, false);
        List<StatPoint> out = HistorySampler.normalizeStats("652201028630", List.of(xjRow));
        assertThat(out.get(0).maxTime()).isEqualTo(slot.plusSeconds(120));
    }
}
