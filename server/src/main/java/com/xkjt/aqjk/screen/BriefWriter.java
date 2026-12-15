package com.xkjt.aqjk.screen;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.xkjt.aqjk.screen.BriefFacts.MineDay;
import com.xkjt.aqjk.screen.BriefFacts.Packet;

/** 只允许选择、编排程序已经核过的整句。测点、矿名、峰值、单位和跳转目标一起绑定。 */
final class BriefWriter {
    record Point(String mineCode, String sensorCode, String text) {}
    record Text(String overview, List<Point> points, List<String> attention) {
        int size() {
            return overview.length() + points.stream().mapToInt(p -> p.text().length()).sum()
                    + attention.stream().mapToInt(String::length).sum();
        }
    }
    record Menu(Packet facts, String overview, List<Point> options, List<String> attention) {}
    private static final List<String> BANNED = List.of("事故", "违规", "瞒报", "无需处置", "安全无忧", "正常", "安全", "无需处理", "无风险");

    static Menu prepare(List<MineDay> rows) {
        var facts = BriefFacts.combine(rows);
        var mines = rows.stream().collect(Collectors.toMap(MineDay::code, Function.identity()));
        var points = new ArrayList<Point>();
        String fanOverview = facts.fanStops().isEmpty() ? "未发生主备风机同停" : "主备风机同停" + facts.fanStops().size() + "次";
        var overview = "报警" + facts.alarms().total() + "次，故障" + facts.faults().total() + "次；" + fanOverview + "。";
        // 同一测点的其余气体明细仍在 facts 中，优先给不同矿和不同测点留位置。
        var seen = new HashSet<String>();
        for (var g : facts.gas()) {
            if (!seen.add(g.mineCode() + "/" + g.sensorCode()) || seen.size() > 5) continue;
            String peak = g.peak() == null ? "未收到峰值" : "峰值" + number(g.peak()) + g.unit();
            String duration = g.seconds() == null ? g.state() : g.seconds() < 60 ? "持续不足1分钟" : "持续约" + g.minutes() + "分钟";
            String lead = g.mine() + g.start().substring(11,16) + "出现" + g.gas() + "超限，" + peak + "，" + duration;
            String streak = g.consecutiveDays() > 1 ? "，该点已连续" + (g.atLeast() ? "至少" : "") + g.consecutiveDays() + "天有记录" : "";
            add(points, g.mineCode(), g.sensorCode(), lead + (lead.length() + streak.length() < 65 ? streak : "") + "。");
        }
        for (var r : facts.reviews()) {
            String place = mines.get(r.mineCode()).name();
            String at = r.address().length() > 16 ? "相关测点" : r.address();
            add(points, r.mineCode(), r.sensorCode(), place + "，" + at + "，" + r.evidence() + "，请结合上传记录复核。");
        }
        for (var h : facts.highlights()) {
            var m = mines.get(h.code());
            add(points, h.code(), "", h.name() + "记录报警" + h.alarms() + "次，" + diff(h.alarms()-h.previous())
                    + "，同期记录故障" + m.faults().get(0) + "次。可在单矿页核实具体测点和起止时刻。");
        }
        for (var f : facts.fanStops()) {
            add(points, f.mineCode(), "", f.mine() + "发生" + (f.kind().contains("LOCAL") ? "局扇" : "主扇") + "同停，" + f.address()
                    + "，" + f.start().substring(11, 16) + "开始" + (f.minutes() == null ? "，请核查" : "，累计" + f.minutes() + "分钟，请核查") + "。" );
        }
        for (var h : facts.highlights().stream().limit(3).toList()) {
            var m = mines.get(h.code());
            double avg = m.faults().subList(1,8).stream().mapToInt(i -> i).average().orElseThrow();
            add(points, h.code(), "", h.name() + "前七天日均故障" + number(Math.round(avg*10)/10d) + "次，本日"
                    + diff(m.faults().get(0)-m.faults().get(1)) + "。请对照分站记录查看涉及的设备和时段。");
            add(points, h.code(), "", h.name() + "甲烷和一氧化碳超限明细共" + m.gas().size()
                    + "条。同一测点在短时间内反复超限时，明细条数与合并次数可能不同。");
        }
        var first = facts.highlights().get(0);
        add(points, first.code(), "", first.name() + "的报警记录按开始时刻归入当天。核对跨日记录时，请同时查看前一天开始、当天仍在持续的报警。");
        // 日常使用矿名。名称本身含禁词或过长时，用授权范围内的固定称谓保留可核验的事实。
        if (points.size() < 4) {
            String label = rows.size() == 1 ? "本矿" : "报警记录最多的矿井";
            var m = mines.get(first.code());
            add(points, first.code(), "", label + "已收报警" + first.alarms() + "次，故障" + m.faults().get(0) + "次。可打开单矿页核实涉及的测点和起止时刻。");
            add(points, first.code(), "", label + "前一天记录报警" + first.previous() + "次。对照两天的记录时，请一并检查上传中断和事后补传的时段。");
            add(points, first.code(), "", label + "甲烷和一氧化碳超限明细共" + m.gas().size() + "条。核实时请逐条查看开始时间、峰值和对应的报警上限。");
            add(points, first.code(), "", label + "的报警次数按开始时刻归入当天。跨日持续的记录可从前一天的报警明细中查看。");
        }
        var guidance = facts.gas().isEmpty() ? "今天交接班时，请核对各矿最近一次上传时间，遇到数据中断可先查看分站和相关测点的时间记录。"
                : "今天交接班时，请回看气体超限前后的测点曲线，逐条核对矿方填写的原因、处置记录和实际结束时间。";
        var comparison = "按已收记录，本日报警" + diff(facts.alarms().change()) + "，前七天日均" + number(facts.alarms().priorWeekAverage())
                + "次，故障" + diff(facts.faults().change()) + "，前七天日均" + number(facts.faults().priorWeekAverage()) + "次。";
        return new Menu(facts, overview, List.copyOf(points), List.of(comparison, guidance,
                "核对反复出现的记录时，请展开报警明细，确认每一次的开始和结束时刻，并与矿方反馈逐项比对。"));
    }

    private static String number(double v) { return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString(); }
    private static String diff(int d) { return d == 0 ? "与前一天持平" : "较前一天" + (d > 0 ? "增加" : "减少") + Math.abs(d) + "次"; }
    private static boolean allowed(String s) {
        return s != null && !s.isBlank() && s.chars().noneMatch(Character::isISOControl) && BANNED.stream().noneMatch(s::contains);
    }
    private static void add(List<Point> out, String mine, String sensor, String text) {
        var p = new Point(mine, sensor, text);
        if (allowed(text) && text.length() <= 65 && !out.contains(p)) out.add(p);
    }

    static Text template(Menu menu) {
        var options = menu.options();
        var notes = menu.attention().subList(0, 2);
        // 先保留最前面的气体记录，再优先选择能完整展示比较口径和关注事项的组合。
        for (int i = 0; i < options.size(); i++) {
            for (int j = i + 1; j < options.size(); j++) {
                for (int k = j + 1; k < options.size(); k++) {
                    var three = List.of(options.get(i), options.get(j), options.get(k));
                    var candidate = new Text(menu.overview(), three, notes);
                    if (check(menu, candidate) == null) return candidate;
                    for (int n = k + 1; n < options.size(); n++) {
                        var four = new ArrayList<>(three);
                        four.add(options.get(n));
                        var more = new Text(menu.overview(), four, notes);
                        if (check(menu, more) == null) return more;
                    }
                }
            }
        }
        throw new IllegalStateException("可用简报句子不足");
    }

    static String check(Menu menu, Text out) {
        if (out == null || !menu.overview().equals(out.overview()) || out.overview().length() > 35 || !allowed(out.overview()))
            return "总览须原样使用提供的总览，最多35字";
        if (out.points() == null || out.points().size() < 2 || out.points().size() > 4 || new HashSet<>(out.points()).size() != out.points().size())
            return "请选2至4条不重复要点";
        for (var p : out.points()) if (p == null || !menu.options().contains(p) || !allowed(p.text()) || p.text().length() > 65)
            return "要点与事实不符，矿、测点、峰值、数字和原句必须一同选取";
        if (out.attention() == null || out.attention().isEmpty() || out.attention().size() > 2
                || new HashSet<>(out.attention()).size() != out.attention().size()
                || out.attention().stream().anyMatch(s -> !allowed(s) || !menu.attention().contains(s))
                || out.attention().stream().allMatch(menu.attention().get(0)::equals)) return "请选择1至2句，至少有一句今天要核对的内容";
        if (out.size() > 400 || out.size() < 220 || out.size() > 350) return "正文应为220至350字";
        return null;
    }
}
