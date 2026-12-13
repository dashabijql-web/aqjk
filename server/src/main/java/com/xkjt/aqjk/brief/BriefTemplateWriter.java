package com.xkjt.aqjk.brief;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.xkjt.aqjk.brief.BriefModels.AnomalyFact;
import com.xkjt.aqjk.brief.BriefModels.BriefContent;
import com.xkjt.aqjk.brief.BriefModels.BriefFinding;
import com.xkjt.aqjk.brief.BriefModels.BriefWatchItem;
import com.xkjt.aqjk.brief.BriefModels.FactsPacket;
import com.xkjt.aqjk.brief.BriefModels.GasOverFact;
import com.xkjt.aqjk.brief.BriefModels.MineStatFact;

/**
 * 确定性每日安全简报模板撰写器：
 * 在内网大模型（E0）尚未开通或 AI 输出经重试仍未通过四层防幻觉校验时自动兜底，
 * 同时为单矿/片区受限账号按其授权范围即时渲染专属简报（零越权、100% 通过 {@link BriefValidator}）。
 */
public final class BriefTemplateWriter {

    public static final String ATTRIBUTION_TEMPLATE = "按已收记录汇总";
    public static final String ATTRIBUTION_AI = "AI 生成，仅供参考";

    private BriefTemplateWriter() {}

    public static BriefContent write(FactsPacket facts) {
        int gasTotal = facts.ch4OverCount() + facts.coOverCount();
        String headline = buildHeadline(facts, gasTotal);

        int alarmDiff = facts.alarmTotal() - facts.alarmPrevDay();
        String diffText = alarmDiff == 0 ? "与前日持平"
                : (alarmDiff > 0 ? "较前日增加" + alarmDiff + "次" : "较前日减少" + Math.abs(alarmDiff) + "次");
        String overview = String.format("%s全范围累计报警%d次（%s，7日均值%d次），设备故障%d次；井下甲烷超限%d次、CO超限%d次。",
                facts.reportDate(), facts.alarmTotal(), diffText, facts.alarm7dAvg(),
                facts.faultTotal(), facts.ch4OverCount(), facts.coOverCount());

        List<BriefFinding> findings = new ArrayList<>();
        // 1) 优先列出气体超限事实（最多 2 条）
        if (facts.gasOvers() != null) {
            for (GasOverFact g : facts.gasOvers()) {
                if (findings.size() >= 2) break;
                String peakStr = g.peakValue() == Math.floor(g.peakValue())
                        ? String.valueOf((long) g.peakValue()) : String.format("%.2f", g.peakValue());
                String reasonPart = (g.reason() != null && !g.reason().isBlank()) ? "，矿报原因：" + truncate(g.reason(), 16) : "";
                String detail = String.format("%s%s%s超限%d次，峰值%s%s，持续约%d分钟%s",
                        g.mineName(), truncate(g.address(), 14), g.gasName(), g.count(), peakStr, g.unit(),
                        Math.max(1, g.durationMinutes()), reasonPart);
                findings.add(new BriefFinding(g.mine(), g.mineName(), g.sensor(),
                        g.mineName() + g.gasName() + "超限", truncate(detail, 78), "HIGH", "history"));
            }
        }

        // 2) 报警排名靠前或较前日激增的矿井
        if (facts.mineStats() != null && findings.size() < 4) {
            List<MineStatFact> ranked = facts.mineStats().stream()
                    .filter(m -> m.alarmCount() > 0)
                    .sorted(Comparator.comparingInt(MineStatFact::alarmCount).reversed())
                    .toList();
            if (!ranked.isEmpty()) {
                MineStatFact top = ranked.get(0);
                String detail = String.format("%s昨日报警%d次（前日%d次），设备故障%d次，建议复核高频测点趋势",
                        top.mineName(), top.alarmCount(), top.prevAlarmCount(), top.faultCount());
                findings.add(new BriefFinding(top.mine(), top.mineName(), null,
                        top.mineName() + "报警量居前", truncate(detail, 78),
                        top.surgePct() >= 30 ? "HIGH" : "MEDIUM", "mine"));
            }
        }

        // 3) 异常发现 Top 条目补充
        if (facts.topAnomalies() != null && findings.size() < 4) {
            for (AnomalyFact a : facts.topAnomalies()) {
                if (findings.size() >= 4) break;
                String detail = String.format("%s%s检出%s（%s）",
                        a.mineName(), truncate(a.address(), 14), a.ruleName(), truncate(a.title(), 26));
                findings.add(new BriefFinding(a.mine(), a.mineName(), a.sensor(),
                        a.mineName() + a.ruleName(), truncate(detail, 78), a.severity(),
                        a.sensor() != null ? "history" : "mine"));
            }
        }

        // 兜底：若昨日无任何气体超限、激增或异常线索，仍保留 1 条客观汇总条目满足 1~4 条结构约束
        if (findings.isEmpty()) {
            findings.add(new BriefFinding(null, "全范围", null, "昨日运行平稳",
                    String.format("%s统计周期内未检出井下甲烷或CO超限，累计报警%d次、故障%d次",
                            facts.reportDate(), facts.alarmTotal(), facts.faultTotal()),
                    "LOW", "alarms"));
        }

        // 今日关注项（1~2 条）
        List<BriefWatchItem> watch = new ArrayList<>();
        if (facts.gasOvers() != null && !facts.gasOvers().isEmpty()) {
            GasOverFact g = facts.gasOvers().get(0);
            watch.add(new BriefWatchItem(g.mine(), g.mineName(), g.sensor(),
                    String.format("重点跟踪%s%s%s回落与复核趋势", g.mineName(), truncate(g.address(), 12), g.gasName())));
        } else if (facts.topAnomalies() != null && !facts.topAnomalies().isEmpty()) {
            AnomalyFact a = facts.topAnomalies().get(0);
            watch.add(new BriefWatchItem(a.mine(), a.mineName(), a.sensor(),
                    String.format("建议核查%s%s%s线索并确认传感器工况", a.mineName(), truncate(a.address(), 12), a.ruleName())));
        } else {
            watch.add(new BriefWatchItem(null, "全范围", null, "持续关注分站通信质量与重点掘进面气体波动"));
        }

        String dataNote = buildDataNote(facts);
        String plainText = buildPlainText(headline, overview, findings, watch, dataNote, ATTRIBUTION_TEMPLATE);

        return new BriefContent(facts.reportDate(), headline, overview, List.copyOf(findings), List.copyOf(watch),
                dataNote, plainText, false, ATTRIBUTION_TEMPLATE, null,
                facts.missingMines() == null ? List.of() : List.copyOf(facts.missingMines()));
    }

    private static String buildHeadline(FactsPacket f, int gasTotal) {
        if (gasTotal > 0) {
            return truncate(String.format("%s安全简报：气体超限%d次，报警%d次", f.reportDate(), gasTotal, f.alarmTotal()), 35);
        }
        return truncate(String.format("%s安全简报：报警%d次，故障%d次", f.reportDate(), f.alarmTotal(), f.faultTotal()), 35);
    }

    private static String buildDataNote(FactsPacket f) {
        if (f.missingMines() != null && !f.missingMines().isEmpty()) {
            return "注：统计期间" + String.join("、", f.missingMines()) + "数据存在缺失，已按实际收到记录汇总。";
        }
        return f.dbHealthNote() != null && !f.dbHealthNote().isBlank() ? f.dbHealthNote() : "三库数据采集链路完整，按首页合并口径汇总。";
    }

    public static String buildPlainText(String headline, String overview, List<BriefFinding> findings,
            List<BriefWatchItem> watch, String dataNote, String attribution) {
        StringBuilder sb = new StringBuilder();
        sb.append("【").append(headline).append("】\n");
        sb.append(overview).append("\n\n重点事项：\n");
        for (int i = 0; i < findings.size(); i++) {
            sb.append(i + 1).append(". ").append(findings.get(i).detail()).append("\n");
        }
        if (watch != null && !watch.isEmpty()) {
            sb.append("\n今日关注：\n");
            for (BriefWatchItem w : watch) sb.append("· ").append(w.text()).append("\n");
        }
        if (dataNote != null && !dataNote.isBlank()) sb.append("\n").append(dataNote);
        sb.append("\n（").append(attribution).append("）");
        return sb.toString();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
