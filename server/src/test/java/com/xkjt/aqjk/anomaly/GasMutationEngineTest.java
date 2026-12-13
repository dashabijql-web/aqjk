package com.xkjt.aqjk.anomaly;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.anomaly.GasMutationEngine.MaskWindow;
import com.xkjt.aqjk.anomaly.GasMutationEngine.MutationHit;
import com.xkjt.aqjk.anomaly.GasMutationEngine.MutationType;
import com.xkjt.aqjk.anomaly.GasMutationEngine.RawSample;
import com.xkjt.aqjk.anomaly.GasMutationEngine.SensorContext;
import com.xkjt.aqjk.anomaly.GasMutationEngine.StatSample;
import com.xkjt.aqjk.screen.SensorKind;

/**
 * F0 专利规避三类气体突变试算引擎单元测试（验证 A/B/C 三类识别、标校屏蔽、未达报警门限边界、统计不可靠矿标记与无 Pettitt 纯规则特性）。
 */
class GasMutationEngineTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 13, 0, 0, 0);

    @Test
    void A类_亚报警瞬时跃升命中_标校屏蔽期内与超报警门限不重复命中() {
        SensorContext ch4 = new SensorContext("652923021494", "65292302149401MN000101", "0001", "1101采面回风", SensorKind.CH4, 1.0);
        List<RawSample> raw = new ArrayList<>();
        // 前 20 分钟稳定在 0.10~0.12%（IQR 极小）
        for (int i = 0; i < 20; i++) raw.add(new RawSample(T0.plusMinutes(i), 0.10 + (i % 2) * 0.01, 0));
        // 第 21 分钟瞬时跳升至 0.42%（增量 +0.31 ≥ 0.20 且 < 1.0 报警值）→ 应命中 A 类
        raw.add(new RawSample(T0.plusMinutes(21), 0.42, 0));
        raw.add(new RawSample(T0.plusMinutes(22), 0.15, 0));
        // 第 60 分钟在标校屏蔽窗口内跃升至 0.60% → 不应命中
        raw.add(new RawSample(T0.plusMinutes(59), 0.12, 0));
        raw.add(new RawSample(T0.plusMinutes(60), 0.60, 0));
        // 第 100 分钟直接升至 1.15%（已达报警门限 1.0%）→ 由正式报警管，不计突变
        raw.add(new RawSample(T0.plusMinutes(99), 0.12, 0));
        raw.add(new RawSample(T0.plusMinutes(100), 1.15, 0));

        List<MaskWindow> masks = List.of(new MaskWindow(T0.plusMinutes(45), T0.plusMinutes(75)));
        List<MutationHit> hits = GasMutationEngine.detectTypeA(ch4, raw, masks);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).type()).isEqualTo(MutationType.A_JUMP);
        assertThat(hits.get(0).eventTime()).isEqualTo(T0.plusMinutes(21));
        assertThat(hits.get(0).peakVal()).isEqualTo(0.42);
        assertThat(hits.get(0).statUnreliable()).isFalse();
    }

    @Test
    void B类_5分钟统计亚报警尖峰命中_且郭家河标为统计不可靠() {
        SensorContext coReliable = new SensorContext("652923021494", "65292302149401MN000401", "0004", "72104轨道联络巷CO", SensorKind.CO, 120.0);
        List<StatSample> stats = List.of(
                new StatSample(T0, 1.0, 0.5, 0.0),
                new StatSample(T0.plusMinutes(5), 18.0, 4.0, 0.0), // 尖峰 +17.5 ppm，未达 120 报警值
                new StatSample(T0.plusMinutes(10), 1.2, 0.6, 0.0));
        List<MutationHit> hits = GasMutationEngine.detectTypeB(coReliable, stats, List.of());
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).type()).isEqualTo(MutationType.B_SPIKE);
        assertThat(hits.get(0).statUnreliable()).isFalse();

        // 同样本放在郭家河（统计不可靠矿）必须打标 statUnreliable=true
        SensorContext gjh = new SensorContext("610301006605", "61030100660501MN000401", "0004", "1312回风CO", SensorKind.CO, 24.0);
        List<MutationHit> gjhHits = GasMutationEngine.detectTypeB(gjh, stats, List.of());
        assertThat(gjhHits).hasSize(1);
        assertThat(gjhHits.get(0).statUnreliable()).isTrue();
    }

    @Test
    void C类_双窗截尾中位数法捕获持续2小时基线换台阶_单小时回落不误报() {
        SensorContext ch4 = new SensorContext("652923021507", "65292302150701MN000101", "0001", "110503上隅角甲烷", SensorKind.CH4, 1.0);
        List<StatSample> stats = new ArrayList<>();
        // 前 6 小时（00:00~05:55）基线稳定在 0.12%
        for (int h = 0; h < 6; h++) {
            for (int m = 0; m < 60; m += 5) {
                stats.add(new StatSample(T0.plusHours(h).plusMinutes(m), 0.13, 0.12, 0.11));
            }
        }
        // 第 6、7 小时持续抬升到 0.24%（抬升 +0.12% ≥ 0.05% 且连续 2 小时未回落）→ 命中 C 类
        for (int h = 6; h < 8; h++) {
            for (int m = 0; m < 60; m += 5) {
                stats.add(new StatSample(T0.plusHours(h).plusMinutes(m), 0.26, 0.24, 0.22));
            }
        }
        List<MutationHit> hits = GasMutationEngine.detectTypeC(ch4, stats, List.of());
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).type()).isEqualTo(MutationType.C_STEP);
        assertThat(hits.get(0).eventTime()).isEqualTo(T0.plusHours(6));
        assertThat(hits.get(0).detail()).doesNotContain("遮挡", "造假", "隐瞒");

        // 若第 7 小时马上回落到 0.12%（仅持续 1 小时）：不应误判为换台阶
        List<StatSample> transientStats = new ArrayList<>();
        for (int h = 0; h < 8; h++) {
            double v = (h == 6) ? 0.24 : 0.12;
            for (int m = 0; m < 60; m += 5) {
                transientStats.add(new StatSample(T0.plusHours(h).plusMinutes(m), v + 0.01, v, v - 0.01));
            }
        }
        assertThat(GasMutationEngine.detectTypeC(ch4, transientStats, List.of())).isEmpty();
    }
}
