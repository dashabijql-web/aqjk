package com.xkjt.aqjk.anomaly;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.anomaly.GasMutationEngine.MaskWindow;
import com.xkjt.aqjk.anomaly.GasMutationEngine.MutationHit;
import com.xkjt.aqjk.anomaly.GasMutationEngine.MutationType;
import com.xkjt.aqjk.anomaly.GasMutationEngine.RawSample;
import com.xkjt.aqjk.anomaly.GasMutationEngine.SensorContext;
import com.xkjt.aqjk.anomaly.GasMutationEngine.StatSample;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.SensorKind;

/**
 * F0 气体突变试算引擎单元测试（验证 A/B 两类识别、标校屏蔽、未达报警门限边界、统计不可靠矿标记）。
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

        // 若紧邻的 5 分钟统计段已经达报警门限（≥120 ppm），不重复算作亚报警尖峰
        List<StatSample> nearAlarmStats = List.of(
                new StatSample(T0, 1.0, 0.5, 0.0),
                new StatSample(T0.plusMinutes(5), 18.0, 4.0, 0.0),
                new StatSample(T0.plusMinutes(10), 1.2, 0.6, 0.0),
                new StatSample(T0.plusMinutes(15), 135.0, 48.0, 2.0));
        assertThat(GasMutationEngine.detectTypeB(coReliable, nearAlarmStats, List.of())).isEmpty();
    }

    @Test
    void A类_跳变后紧接着进入正式超限报警的上升沿不重复计为突变() {
        SensorContext co = new SensorContext("620823009201", "62082300920101MN000401", "0004", "一采区轨道上山回风CO", SensorKind.CO, 24.0);
        List<RawSample> raw = new ArrayList<>();
        for (int i = 0; i < 20; i++) raw.add(new RawSample(T0.plusMinutes(i), 0.0, 0));
        raw.add(new RawSample(T0.plusMinutes(20), 4.0, 0));
        // 第 21 分钟上升途中 4 -> 18 ppm（虽未到 24，但 1 分钟后立刻冲到 45 ppm 超限报警）
        raw.add(new RawSample(T0.plusMinutes(21), 18.0, 0));
        raw.add(new RawSample(T0.plusMinutes(22), 45.0, 1)); // ST_OVER=1
        raw.add(new RawSample(T0.plusMinutes(23), 76.0, 1));
        assertThat(GasMutationEngine.detectTypeA(co, raw, List.of())).isEmpty();
    }

    @Test
    void 历史库残留C类与失效旧样本查询过滤并在重算窗内自动清理(@TempDir Path dir) {
        try (LocalDb db = LocalDb.open(dir.resolve("aqjk.db"))) {
            AnomalyStore store = new AnomalyStore(db);
            db.jdbc().update("""
                    INSERT INTO gas_mutation_hit (hit_uid, mine_code, sensor_code, sensor_type, address,
                      gas_kind, mutation_type, event_time, baseline_val, peak_val, delta_val, alarm_limit,
                      stat_unreliable, detail, created_at)
                    VALUES ('C|S1|2026-12-14 21:00:00', '620823009202', 'S1', '0004', '2513CO',
                      'CO', 'C_STEP', '2026-12-14 21:00:00', 0.0, 20.0, 20.0, 24.0, 0, '旧C类', 1)""");
            db.jdbc().update("""
                    INSERT INTO gas_mutation_hit (hit_uid, mine_code, sensor_code, sensor_type, address,
                      gas_kind, mutation_type, event_time, baseline_val, peak_val, delta_val, alarm_limit,
                      stat_unreliable, detail, created_at)
                    VALUES ('A|S2|2026-12-14 22:35:07', '620823009201', 'S2', '0004', '一采区CO',
                      'CO', 'A_JUMP', '2026-12-14 22:35:07', 4.0, 18.0, 14.0, 24.0, 0, '上升沿旧样本', 1)""");
            // 未扫描前查询也不返回 C_STEP，不会因枚举下线报错
            assertThat(store.listMutations("620823009202", null, 50)).isEmpty();
            // 写入新一轮 A/B 批次后，旧 C_STEP 记录与重算窗内已失效的 A 上升沿均被清理
            MutationHit bHit = new MutationHit("B|S1|2026-12-14 04:15:00", "620823009202", "S1", "0004", "2513CO",
                    SensorKind.CO, MutationType.B_SPIKE, LocalDateTime.of(2026, 12, 14, 4, 15, 0), 1.0, 10.0, 9.0, 24.0, false, "统计尖峰");
            store.saveMutationBatch("2026-12-12 23:00:00", "2026-12-14 23:00:00", GasMutationEngine.RULE_VERSION,
                    List.of(bHit), List.of("620823009201", "620823009202"), 2L);
            assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM gas_mutation_hit WHERE mutation_type = 'C_STEP'", Integer.class))
                    .isEqualTo(0);
            assertThat(store.listMutations("620823009201", null, 50)).isEmpty();
            assertThat(store.listMutations("620823009202", null, 50)).hasSize(1);
        }
    }
}
