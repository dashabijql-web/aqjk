package com.xkjt.aqjk.brief;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.xkjt.aqjk.brief.BriefModels.AnomalyFact;
import com.xkjt.aqjk.brief.BriefModels.BriefContent;
import com.xkjt.aqjk.brief.BriefModels.BriefFinding;
import com.xkjt.aqjk.brief.BriefModels.BriefWatchItem;
import com.xkjt.aqjk.brief.BriefModels.FactsPacket;
import com.xkjt.aqjk.brief.BriefModels.FanDualStopFact;
import com.xkjt.aqjk.brief.BriefModels.GasOverFact;
import com.xkjt.aqjk.brief.BriefModels.MineStatFact;

/**
 * 每日安全简报四层防幻觉校验器（第六轮评审 E 模块硬门禁）：
 * <ol>
 * <li><b>第 1 层 · 数值白名单</b>：从事实包抽取合法数值集合（含整型、浮点标准化与日期数字），正文/标题中出现的任何数字若不在白名单立即驳回；</li>
 * <li><b>第 2 层 · 实体与同句绑定</b>：提及的矿名必须属于事实包中已知矿井；气体峰值数字必须与其所属矿名出现在同一句中，杜绝张冠李戴；</li>
 * <li><b>第 3 层 · 结构、字数与禁词</b>：总字数 ≤ 400 字、标题 ≤ 35 字、重点条目 1～4 条；严禁出现合规禁用词（事故/违规/瞒报/无需处置/安全无忧/无风险等）；</li>
 * <li><b>第 4 层 · 失败回馈与模板降级</b>：由调用方将精确违规列表回传给模型重试（最多 2 次），仍不通过则自动降级 {@link BriefTemplateWriter}。</li>
 * </ol>
 */
public final class BriefValidator {

    public static final int MAX_HEADLINE_LEN = 35;
    public static final int MAX_FINDING_LEN = 80;
    public static final int MAX_TOTAL_LEN = 400;

    /** 煤矿安全监管合规禁词表：AI 严禁下事故定性或"完全安全/无需处置"类保证。 */
    public static final List<String> BANNED_WORDS = List.of(
            "事故", "违规", "瞒报", "造假", "遮挡", "无需处置", "安全无忧", "绝对安全", "完全正常", "无风险");

    /** 已知全集团 11 矿简称，用于检测幻觉编造的未涉及矿名或跨矿串峰。 */
    private static final Set<String> KNOWN_MINES = Set.of(
            "哈密能源", "天山俄矿", "夏阔坦", "赛尔六矿", "红山能源",
            "郭家河", "新安", "百贯沟", "张双楼", "森泰", "玉华");

    private static final Pattern NUM_PAT = Pattern.compile("\\d+(?:\\.\\d+)?");
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("[。；！？\\n]+");

    private BriefValidator() {}

    public record ValidationResult(boolean valid, List<String> violations) {
        public static ValidationResult ok() { return new ValidationResult(true, List.of()); }
    }

    public static ValidationResult validate(FactsPacket facts, BriefContent brief) {
        List<String> errors = new ArrayList<>();
        if (brief == null) return new ValidationResult(false, List.of("简报对象为空"));

        // ---- 第 3 层：结构、字数与禁词检查 ----
        if (brief.headline() == null || brief.headline().isBlank()) {
            errors.add("标题不能为空");
        } else if (brief.headline().length() > MAX_HEADLINE_LEN) {
            errors.add("标题超长（" + brief.headline().length() + " 字，上限 " + MAX_HEADLINE_LEN + " 字）");
        }
        List<BriefFinding> findings = brief.findings() == null ? List.of() : brief.findings();
        if (findings.isEmpty() || findings.size() > 4) {
            errors.add("重点条目数量须在 1～4 条之间（当前 " + findings.size() + " 条）");
        }
        StringBuilder fullText = new StringBuilder();
        if (brief.headline() != null) fullText.append(brief.headline()).append('。');
        if (brief.overview() != null) fullText.append(brief.overview()).append('。');
        for (int i = 0; i < findings.size(); i++) {
            BriefFinding f = findings.get(i);
            if (f.detail() != null && f.detail().length() > MAX_FINDING_LEN) {
                errors.add("第 " + (i + 1) + " 条重点描述超长（" + f.detail().length() + " 字，上限 " + MAX_FINDING_LEN + " 字）");
            }
            if (f.detail() != null) fullText.append(f.detail()).append('。');
        }
        List<BriefWatchItem> watch = brief.watchItems() == null ? List.of() : brief.watchItems();
        if (watch.size() > 3) {
            errors.add("关注项不能超过 3 条（当前 " + watch.size() + " 条）");
        }
        for (BriefWatchItem w : watch) {
            if (w.text() != null) fullText.append(w.text()).append('。');
        }

        String text = fullText.toString();
        if (text.length() > MAX_TOTAL_LEN) {
            errors.add("简报总字数超上限（" + text.length() + " 字，上限 " + MAX_TOTAL_LEN + " 字）");
        }
        for (String banned : BANNED_WORDS) {
            if (text.contains(banned)) errors.add("命中禁词「" + banned + "」");
        }

        // ---- 第 1 层：数值白名单校验 ----
        Set<String> allowedNums = buildAllowedNumbers(facts);
        Matcher nm = NUM_PAT.matcher(text);
        while (nm.find()) {
            String raw = nm.group();
            String norm = normalizeNum(raw);
            if (!allowedNums.contains(norm)) {
                errors.add("出现事实包中不存在的数字「" + raw + "」");
            }
        }

        // ---- 第 2 层：实体归属与气体峰值同句绑定校验 ----
        Set<String> presentMines = new HashSet<>();
        if (facts.mineStats() != null) for (MineStatFact ms : facts.mineStats()) presentMines.add(ms.mineName());
        if (facts.gasOvers() != null) for (GasOverFact go : facts.gasOvers()) presentMines.add(go.mineName());
        if (facts.fanDualStops() != null) for (FanDualStopFact fd : facts.fanDualStops()) presentMines.add(fd.mineName());
        if (facts.topAnomalies() != null) for (AnomalyFact af : facts.topAnomalies()) presentMines.add(af.mineName());
        if (facts.missingMines() != null) presentMines.addAll(facts.missingMines());

        for (String known : KNOWN_MINES) {
            if (text.contains(known) && !presentMines.contains(known)) {
                errors.add("提及了事实包范围之外的矿井「" + known + "」");
            }
        }
        // 若某个气体超限峰值在全矿范围内唯一属于某矿，则出现该峰值的句子必须包含该矿名，防止张冠李戴
        Map<String, Set<String>> peakOwners = new HashMap<>();
        if (facts.gasOvers() != null) {
            for (GasOverFact go : facts.gasOvers()) {
                if (go.peakValue() <= 0) continue;
                peakOwners.computeIfAbsent(normalizeNum(String.valueOf(go.peakValue())), k -> new HashSet<>()).add(go.mineName());
            }
        }
        for (String sentence : SENTENCE_SPLIT.split(text)) {
            if (sentence.isBlank()) continue;
            Matcher sm = NUM_PAT.matcher(sentence);
            while (sm.find()) {
                String norm = normalizeNum(sm.group());
                Set<String> owners = peakOwners.get(norm);
                if (owners != null && !owners.isEmpty()) {
                    // 仅当该数不是常见计数（比如 ≤10 的小整数）时强制同句绑定矿名
                    boolean isSmallInt = !norm.contains(".") && Integer.parseInt(norm) <= 10;
                    if (!isSmallInt && owners.stream().noneMatch(sentence::contains)) {
                        errors.add("峰值「" + sm.group() + "」未与其所属矿井" + owners + "出现在同一句中");
                    }
                }
            }
        }

        return errors.isEmpty() ? ValidationResult.ok() : new ValidationResult(false, List.copyOf(errors));
    }

    /** 从事实包构造完整合法数值白名单（含常规统计维度数字如 7 天、24 小时、日期、序号 1~4）。 */
    static Set<String> buildAllowedNumbers(FactsPacket f) {
        Set<String> set = new HashSet<>();
        // 固定合法辅助数：0, 1~5（条目序号/Top5）、7（7日均值）、24（24小时）、30（激增30%口径）
        for (int n : new int[]{0, 1, 2, 3, 4, 5, 7, 24, 30}) addNum(set, n);
        // 报告日期中的年月日数字
        if (f.reportDate() != null) {
            Matcher dm = NUM_PAT.matcher(f.reportDate());
            while (dm.find()) set.add(normalizeNum(dm.group()));
        }
        addNum(set, f.alarmTotal());
        addNum(set, f.alarmPrevDay());
        addNum(set, f.alarm7dAvg());
        addNum(set, Math.abs(f.alarmTotal() - f.alarmPrevDay()));
        addNum(set, f.faultTotal());
        addNum(set, f.faultPrevDay());
        addNum(set, f.fault7dAvg());
        addNum(set, Math.abs(f.faultTotal() - f.faultPrevDay()));
        addNum(set, f.ch4OverCount());
        addNum(set, f.coOverCount());
        addNum(set, f.ch4OverCount() + f.coOverCount());
        addNum(set, f.pairLocalFanCount());
        addNum(set, f.pairMainFanCount());
        addNum(set, f.pairLocalFanCount() + f.pairMainFanCount());
        if (f.fanDualStops() != null) {
            for (FanDualStopFact fd : f.fanDualStops()) {
                addNum(set, fd.durationMinutes());
                addNum(set, fd.count());
                addNumsFromText(set, fd.address());
                addNumsFromText(set, fd.latestTime());
            }
        }
        if (f.mineStats() != null) {
            addNum(set, f.mineStats().size());
            for (MineStatFact m : f.mineStats()) {
                addNum(set, m.alarmCount());
                addNum(set, m.prevAlarmCount());
                addNum(set, m.faultCount());
                addNum(set, m.gasOverCount());
                addNum(set, Math.round(Math.abs(m.surgePct())));
            }
        }
        if (f.gasOvers() != null) {
            for (GasOverFact g : f.gasOvers()) {
                addNum(set, g.peakValue());
                addNum(set, g.durationMinutes());
                addNum(set, g.count());
                addNumsFromText(set, g.address());
            }
        }
        if (f.topAnomalies() != null) {
            for (AnomalyFact a : f.topAnomalies()) {
                if (a.metricValue() != null) {
                    addNum(set, a.metricValue());
                    addNum(set, Math.round(a.metricValue()));
                }
                addNumsFromText(set, a.address());
                addNumsFromText(set, a.title());
            }
        }
        if (f.missingMines() != null) addNum(set, f.missingMines().size());
        return set;
    }

    private static void addNumsFromText(Set<String> set, String text) {
        if (text == null) return;
        Matcher m = NUM_PAT.matcher(text);
        while (m.find()) set.add(normalizeNum(m.group()));
    }

    private static void addNum(Set<String> set, double v) {
        if (!Double.isFinite(v)) return;
        set.add(normalizeNum(BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()));
        set.add(normalizeNum(String.format("%.2f", v)));
        set.add(normalizeNum(String.format("%.1f", v)));
        set.add(String.valueOf(Math.round(v)));
    }

    static String normalizeNum(String raw) {
        try {
            BigDecimal bd = new BigDecimal(raw).stripTrailingZeros();
            return bd.compareTo(BigDecimal.ZERO) == 0 ? "0" : bd.toPlainString();
        } catch (NumberFormatException e) {
            return raw;
        }
    }
}
