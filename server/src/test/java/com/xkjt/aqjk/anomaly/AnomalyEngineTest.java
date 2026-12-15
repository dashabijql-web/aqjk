package com.xkjt.aqjk.anomaly;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.anomaly.AnomalyEngine.Finding;
import com.xkjt.aqjk.anomaly.AnomalyEngine.RuleCode;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.SensorKind;
import com.xkjt.aqjk.screen.SensorRules;

/** F 纯规则异常发现引擎 5 条规则与 SQLite 持久化单测。 */
class AnomalyEngineTest {

    private static final String XINAN = "620823009201";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 14, 0, 0);

    @TempDir Path dir;

    private static SensorRules rules() {
        return new SensorRules(new AqjkProperties.Rules(
                List.of("0001", "0011", "0043"), Map.of(), List.of("0004"), List.of("管道", "管路", "埋管"),
                new AqjkProperties.LocalFan("1004", List.of("局扇"), List.of("压风机")), 30,
                List.of("0012"), List.of("0003"), List.of("电机"), List.of("1001"), List.of("1010"),
                List.of("馈电"), 10));
    }

    private static MineFacts facts(boolean offline, LocalDateTime lastSeen, List<Sensor> sensors, List<AlarmEvent> events) {
        List<KindCount> kinds = Arrays.stream(SensorKind.values()).map(k -> new KindCount(k, 1, 1)).toList();
        return new MineFacts(XINAN, "新安", "新安煤矿", "sg", true, true, lastSeen, lastSeen, offline,
                sensors.size(), offline ? 0 : sensors.size(), 1, kinds, null, null, List.of(), List.of(),
                events, List.of(), List.of(), List.of(), sensors, List.of());
    }

    @Test
    void 全部5条确定性规则正确检出_且甲烷零基线不误判死数() {
        String sDead = XINAN + "01MN000101";
        String sZero = XINAN + "01MN000102";
        String sStale = XINAN + "01MN000401";
        String sFan = XINAN + "01KG100101";
        String sPairCh4 = XINAN + "01MN000103";

        AnomalyProperties props = new AnomalyProperties(true, 120, 5, 5, 120,
                List.of(new AnomalyProperties.FanGasPair(XINAN, sFan, sPairCh4, 0.15, 15)), 30);
        AnomalyEngine engine = new AnomalyEngine(props, rules());

        // T = 11:00：死数测点报 0.37%，正常零基线甲烷报 0.00%，局扇刚停、关联甲烷 0.10%
        LocalDateTime t1 = NOW.minusHours(3);
        engine.evaluateMine(facts(false, t1, List.of(
                new Sensor(sDead, XINAN, "ST1", "0001", "死数点", 1.0, "%CH4", 0.37, null, null, 0, t1, null, null, null, null, null, null, "MN"),
                new Sensor(sZero, XINAN, "ST1", "0001", "正常零点", 1.0, "%CH4", 0.00, null, null, 0, t1, null, null, null, null, null, null, "MN")),
                List.of()), t1);

        // T = 12:30：死数测点依旧报 0.37%（第 2 次刷新）
        LocalDateTime t2 = NOW.minusMinutes(90);
        engine.evaluateMine(facts(false, t2, List.of(
                new Sensor(sDead, XINAN, "ST1", "0001", "死数点", 1.0, "%CH4", 0.37, null, null, 0, t2, null, null, null, null, null, null, "MN"),
                new Sensor(sZero, XINAN, "ST1", "0001", "正常零点", 1.0, "%CH4", 0.00, null, null, 0, t2, null, null, null, null, null, null, "MN")),
                List.of()), t2);

        // T = 13:50：局扇停机，关联甲烷基线 0.12%
        LocalDateTime tFanStop = NOW.minusMinutes(10);
        engine.evaluateMine(facts(false, tFanStop, List.of(
                new Sensor(sFan, XINAN, "ST1", "1001", "1#局扇", null, "", null, "0", "001", 1, tFanStop, "开", "停", null, null, null, null, "KG"),
                new Sensor(sPairCh4, XINAN, "ST1", "0001", "迎头甲烷", 1.0, "%CH4", 0.12, null, null, 0, tFanStop, null, null, null, null, null, null, "MN")),
                List.of()), tFanStop);

        // T = 14:00：死数满 3 小时且 3 次刷新、单点停传 4 小时、局扇停 10 分钟关联甲烷升至 0.35% (+0.23%)、6 次断线、6 次超限
        List<AlarmEvent> events = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            events.add(new AlarmEvent("B" + i, XINAN, sStale, "0004", SensorKind.CO, "004", NOW.minusHours(i + 1), NOW.minusHours(i + 1).plusMinutes(2), true, "频断CO", "ppm", null, 24.0));
            events.add(new AlarmEvent("O" + i, XINAN, sFan, "1001", null, "001", NOW.minusHours(i + 1), NOW.minusHours(i + 1).plusMinutes(3), true, "1#局扇", "", null, null));
        }

        List<Finding> findings = engine.evaluateMine(facts(false, NOW, List.of(
                new Sensor(sDead, XINAN, "ST1", "0001", "死数点", 1.0, "%CH4", 0.37, null, null, 0, NOW, null, null, null, null, null, null, "MN"),
                new Sensor(sZero, XINAN, "ST1", "0001", "正常零点", 1.0, "%CH4", 0.00, null, null, 0, NOW, null, null, null, null, null, null, "MN"),
                new Sensor(sStale, XINAN, "ST1", "0004", "停传CO点", 24.0, "ppm", 0.0, null, null, 0, NOW.minusHours(4), null, null, null, null, null, null, "MN"),
                new Sensor(sFan, XINAN, "ST1", "1001", "1#局扇", null, "", null, "0", "001", 1, NOW, "开", "停", null, null, null, null, "KG"),
                new Sensor(sPairCh4, XINAN, "ST1", "0001", "迎头甲烷", 1.0, "%CH4", 0.35, null, null, 0, NOW, null, null, null, null, null, null, "MN")),
                events), NOW);

        assertThat(findings).extracting(Finding::rule).containsExactlyInAnyOrder(
                RuleCode.DEAD_VALUE,
                RuleCode.UPLOAD_BLACKOUT,
                RuleCode.FREQUENT_BREAK,
                RuleCode.REPEATED_OVER,
                RuleCode.FAN_STOP_GAS_RISE);
        // 正常 0.00 甲烷点绝不能被误报死数
        assertThat(findings).noneMatch(f -> sZero.equals(f.sensorCode()));

        // 验证 SQLite 持久化与重新同步清理
        try (LocalDb localDb = LocalDb.open(dir.resolve("anom.db"))) {
            AnomalyStore store = new AnomalyStore(localDb);
            store.syncMineFindings(XINAN, findings, 1000L);
            assertThat(store.listActive(List.of(XINAN), null, null, 20)).hasSize(5);
            assertThat(store.listActive(List.of(XINAN), "DEAD_VALUE", null, 20)).hasSize(1);
            // 全部恢复后再同步应清空活跃列表
            store.syncMineFindings(XINAN, List.of(), 2000L);
            assertThat(store.listActive(List.of(XINAN), null, null, 20)).isEmpty();
        }
    }
}
