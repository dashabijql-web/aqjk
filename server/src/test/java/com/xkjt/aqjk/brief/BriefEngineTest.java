package com.xkjt.aqjk.brief;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.brief.BriefModels.AnomalyFact;
import com.xkjt.aqjk.brief.BriefModels.BriefContent;
import com.xkjt.aqjk.brief.BriefModels.BriefFinding;
import com.xkjt.aqjk.brief.BriefModels.BriefWatchItem;
import com.xkjt.aqjk.brief.BriefModels.FactsPacket;
import com.xkjt.aqjk.brief.BriefModels.FanDualStopFact;
import com.xkjt.aqjk.brief.BriefModels.GasOverFact;
import com.xkjt.aqjk.brief.BriefModels.MineStatFact;
import com.xkjt.aqjk.brief.BriefValidator.ValidationResult;
import com.xkjt.aqjk.local.LocalDb;

import tools.jackson.databind.json.JsonMapper;

/**
 * E 每日安全简报四层防幻觉校验器、大模型重试降级、权限裁剪与持久化测试。
 */
class BriefEngineTest {

    @TempDir Path dir;

    private static FactsPacket sampleFacts() {
        return new FactsPacket(
                "2026-12-13", "2026-12-14 07:30:00",
                128, 110, 120,
                96, 88, 92,
                0, 2,
                List.of(new GasOverFact("620823009201", "新安", "62082300920101MN000401", "一采区轨道上山回风",
                        "CO", 185.0, "ppm", 12, 2, "放炮炮烟扩散")),
                List.of(
                        new MineStatFact("620823009201", "新安", "sg", 42, 30, 18, 2, 40.0),
                        new MineStatFact("620823009203", "张双楼", "xz", 15, 14, 10, 0, 7.1)),
                List.of(new MineStatFact("620823009201", "新安", "sg", 42, 30, 18, 2, 40.0)),
                List.of(new AnomalyFact("620823009203", "张双楼", "62082300920301MN000401", "24采区回风1一氧化碳",
                        "FREQUENT_BREAK", "频繁断线", "HIGH", "24 小时频繁断线 23 次", 23.0, "次")),
                List.of(), "三库数据采集链路完整，按首页合并口径汇总。");
    }

    @Test
    void 确定性模板直出100_通过四层防幻觉校验() {
        FactsPacket facts = sampleFacts();
        BriefContent tpl = BriefTemplateWriter.write(facts);
        ValidationResult vr = BriefValidator.validate(facts, tpl);
        assertThat(vr.valid()).as("模板输出违规: " + vr.violations()).isTrue();
        assertThat(tpl.aiGenerated()).isFalse();
        assertThat(tpl.attribution()).isEqualTo(BriefTemplateWriter.ATTRIBUTION_TEMPLATE);
    }

    @Test
    void 四层防幻觉校验精准拦截编造数字_张冠李戴_未涉及矿名与合规禁词() {
        FactsPacket facts = sampleFacts();

        // 1) 编造数字（999 不在事实包中）
        BriefContent fakeNum = new BriefContent("2026-12-13", "2026-12-13安全简报：报警999次",
                "全集团累计报警128次。", List.of(new BriefFinding("620823009201", "新安", null, "CO超限", "新安CO峰值185ppm。", "HIGH", "mine")),
                List.of(), "", "", true, "AI 生成，仅供参考", "qwen", List.of());
        assertThat(BriefValidator.validate(facts, fakeNum).violations()).anyMatch(v -> v.contains("999"));

        // 2) 张冠李戴（185ppm 是新安的峰值，却被写在了张双楼同一句中）
        BriefContent crossMine = new BriefContent("2026-12-13", "2026-12-13安全简报：报警128次",
                "张双楼昨日CO峰值达到185ppm。", List.of(new BriefFinding("620823009203", "张双楼", null, "CO超限", "报警15次。", "HIGH", "mine")),
                List.of(), "", "", true, "AI 生成，仅供参考", "qwen", List.of());
        assertThat(BriefValidator.validate(facts, crossMine).violations()).anyMatch(v -> v.contains("185") && v.contains("新安"));

        // 3) 提及事实包外的矿名（哈密能源未出现在 sampleFacts 中）
        BriefContent ghostMine = new BriefContent("2026-12-13", "2026-12-13安全简报：报警128次",
                "哈密能源昨日运行平稳。", List.of(new BriefFinding(null, "全范围", null, "汇总", "报警128次。", "LOW", "alarms")),
                List.of(), "", "", true, "AI 生成，仅供参考", "qwen", List.of());
        assertThat(BriefValidator.validate(facts, ghostMine).violations()).anyMatch(v -> v.contains("哈密能源"));

        // 4) 命中禁词（"瞒报"、"安全无忧"）
        BriefContent banned = new BriefContent("2026-12-13", "2026-12-13安全简报：报警128次",
                "新安疑似瞒报，其余矿井安全无忧。", List.of(new BriefFinding("620823009201", "新安", null, "汇总", "报警42次。", "MEDIUM", "mine")),
                List.of(), "", "", true, "AI 生成，仅供参考", "qwen", List.of());
        ValidationResult vr = BriefValidator.validate(facts, banned);
        assertThat(vr.valid()).isFalse();
        assertThat(vr.violations()).anyMatch(v -> v.contains("瞒报"));
        assertThat(vr.violations()).anyMatch(v -> v.contains("安全无忧"));
    }

    @Test
    void 模型首轮违规自动回馈重试并在次轮通过_持续违规则降级返回空() {
        FactsPacket facts = sampleFacts();
        JsonMapper mapper = JsonMapper.builder().build();
        BriefLlmClient client = new BriefLlmClient(new BriefProperties(true, "http://127.0.0.1:9", "", "qwen-test", 10, 2), mapper);

        AtomicInteger calls = new AtomicInteger();
        String badJson = """
                {"headline":"2026-12-13安全简报：报警888次","overview":"今日安全无忧。","findings":[{"mine":"620823009201","mineName":"新安","title":"超限","detail":"新安CO峰值185ppm","severity":"HIGH","jumpTarget":"mine"}],"watchItems":[]}
                """;
        String goodJson = """
                {"headline":"2026-12-13安全简报：气体超限2次，报警128次","overview":"2026-12-13全范围累计报警128次，设备故障96次，CO超限2次。","findings":[{"mine":"620823009201","mineName":"新安","sensor":"62082300920101MN000401","title":"新安CO超限","detail":"新安一采区轨道上山回风CO超限2次，峰值185ppm，持续12分钟","severity":"HIGH","jumpTarget":"history"}],"watchItems":[{"mine":"620823009203","mineName":"张双楼","text":"关注张双楼24采区回风1一氧化碳频繁断线23次"}]}
                """;

        Optional<BriefContent> ok = client.generateValidated(facts, (sys, user) -> {
            int n = calls.incrementAndGet();
            if (n == 1) return badJson;
            assertThat(user).contains("888").contains("安全无忧");
            return goodJson;
        });
        assertThat(calls.get()).isEqualTo(2);
        assertThat(ok).isPresent();
        assertThat(ok.get().aiGenerated()).isTrue();
        assertThat(ok.get().attribution()).isEqualTo(BriefTemplateWriter.ATTRIBUTION_AI);

        // 连续 3 次全部违规 → 返回空供调用方降级为模板
        AtomicInteger failCalls = new AtomicInteger();
        Optional<BriefContent> fallback = client.generateValidated(facts, (sys, user) -> {
            failCalls.incrementAndGet();
            return badJson;
        });
        assertThat(failCalls.get()).isEqualTo(3);
        assertThat(fallback).isEmpty();
    }

    @Test
    void 受限账号裁剪事实包绝不泄露其他矿信息_且SQLite存取一致() {
        FactsPacket all = sampleFacts();
        FactsPacket zhangOnly = BriefService.filterFacts(all, Set.of("620823009203"));
        assertThat(zhangOnly.alarmTotal()).isEqualTo(15);
        assertThat(zhangOnly.coOverCount()).isZero();
        BriefContent zhangBrief = BriefTemplateWriter.write(zhangOnly);
        assertThat(zhangBrief.plainText()).contains("张双楼").doesNotContain("新安").doesNotContain("185");

        try (LocalDb localDb = LocalDb.open(dir.resolve("brief.db"))) {
            BriefStore store = new BriefStore(localDb, JsonMapper.builder().build());
            BriefContent full = BriefTemplateWriter.write(all);
            store.save(all, full, 1000L);
            assertThat(store.exists("2026-12-13")).isTrue();
            assertThat(store.findByDate("2026-12-13")).isPresent()
                    .get().satisfies(sb -> assertThat(sb.brief().headline()).isEqualTo(full.headline()));
        }
    }

    @Test
    void 风机同停写入每日简报并100_通过防幻觉校验与权限隔离_兼容旧版JSON反序列化() {
        FactsPacket withFans = new FactsPacket(
                "2026-12-15", "2026-12-16 07:30:00",
                48, 40, 44,
                20, 18, 19,
                0, 1,
                List.of(new GasOverFact("620823009201", "新安", "62082300920101MN000401", "一采区回风",
                        "CO", 45.0, "ppm", 5, 1, null)),
                List.of(
                        new MineStatFact("652923019551", "天山俄矿", "xj", 12, 10, 4, 0, 20.0),
                        new MineStatFact("620823009201", "新安", "sg", 36, 30, 16, 1, 20.0)),
                List.of(),
                List.of(),
                List.of(),
                "三库数据采集正常，已自动合并短时反复报警并过滤单台风机正常切换。",
                2, 0,
                List.of(new FanDualStopFact("652923019551", "天山俄矿", "65292301955101KG1001018D01",
                        "72103材料道", "局扇同停", 21, 2, "12:54")));

        BriefContent brief = BriefTemplateWriter.write(withFans);
        ValidationResult vr = BriefValidator.validate(withFans, brief);
        assertThat(vr.valid()).as("含风机同停简报违规: " + vr.violations()).isTrue();
        assertThat(brief.headline()).contains("风机同停2次");
        assertThat(brief.overview()).contains("局扇同停2次");
        assertThat(brief.findings()).anyMatch(f -> f.title().contains("天山俄矿局扇同停") && "history".equals(f.jumpTarget()));
        assertThat(brief.watchItems()).anyMatch(w -> w.text().contains("天山俄矿") && w.text().contains("局扇同停"));

        // 单矿受限账号（只看新安）裁剪后绝不泄露天山俄矿同停
        FactsPacket xinanOnly = BriefService.filterFacts(withFans, Set.of("620823009201"));
        assertThat(xinanOnly.pairLocalFanCount()).isZero();
        assertThat(xinanOnly.fanDualStops()).isEmpty();
        BriefContent xinanBrief = BriefTemplateWriter.write(xinanOnly);
        assertThat(xinanBrief.plainText()).contains("未发生主备风机同停").doesNotContain("天山俄矿");

        // 兼容旧版未含 fanDualStops 字段的 JSON 落盘记录反序列化
        JsonMapper mapper = JsonMapper.builder().build();
        String legacyJson = """
                {"reportDate":"2026-12-13","generatedAt":"2026-12-14 07:30:00","alarmTotal":10,"alarmPrevDay":8,"alarm7dAvg":9,
                 "faultTotal":2,"faultPrevDay":2,"fault7dAvg":2,"ch4OverCount":0,"coOverCount":0,
                 "gasOvers":[],"mineStats":[],"surgeMines":[],"topAnomalies":[],"missingMines":[],"dbHealthNote":"ok"}
                """;
        FactsPacket parsed = mapper.readValue(legacyJson, FactsPacket.class);
        assertThat(parsed.pairLocalFanCount()).isZero();
        assertThat(parsed.pairMainFanCount()).isZero();
        BriefContent legacyRendered = BriefTemplateWriter.write(parsed);
        assertThat(BriefValidator.validate(parsed, legacyRendered).valid()).isTrue();
    }
}
