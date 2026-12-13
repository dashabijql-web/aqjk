package com.xkjt.aqjk.anomaly;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.SensorKind;

/**
 * F0 测点气体突变试算引擎（纯统计规则，严格规避专利 CN118013433A Pettitt 变点算法）。
 *
 * <p><b>专利规避与可解释性说明</b>：
 * 本引擎不使用任何秩和检验（Pettitt / Mann-Whitney U 统计量）或黑盒模型，全部采用可复算、可解释的确定性阈值与滑窗统计：
 * <ol>
 * <li><b>A 类（亚报警阶跃跳变 A_JUMP）</b>：排除标校（007）及故障/断线（004/005/006/008）前后 15 分钟窗口后，
 *     相邻 5 分钟内有效原始读数（status==0）瞬时跃升达矿安〔2023〕26 号基准（甲烷 ≥ 0.20%、CO ≥ 5 ppm）、
 *     未触及报警门限且超出该测点滚动四分位距（IQR）3 倍以上。</li>
 * <li><b>B 类（亚报警瞬时尖峰 B_SPIKE）</b>：基于 5 分钟统计表 MAX_VALUE，在排除标校/故障窗口且未触及报警门限前提下，
 *     当段最大值较前后相邻段均值的较高者跃升 ≥ 0.20% CH4 或 ≥ 5 ppm CO，且前后相邻段平稳（差值 &lt; 0.6 倍门限）。</li>
 * <li><b>C 类（持续基线换台阶 C_STEP，双窗截尾中位数法）</b>：按小时聚合有效 5 分钟均值，比较前 6 小时基线中位数与随后连续 2 小时均值；
 *     仅当连续 2 小时均朝同一方向偏移 ≥ 0.05% CH4（或 ≥ 5 ppm CO）且超出前 6 小时基线 MAD×2.5 波动带且未回落时命中。</li>
 * </ol>
 *
 * <p><b>输出边界</b>：所有结果仅进入试算表 {@code gas_mutation_hit}，绝不进入正式报警统计或声音播报；文案仅客观陈述数值变化，
 * 严禁出现"遮挡、造假、隐瞒"等主观定性表述；对郭家河、新安、张双楼三座 5 分钟统计存在已知缺陷的矿井统一标注 {@code statUnreliable=true}。
 */
public final class GasMutationEngine {

    public static final String RULE_VERSION = "F0-v1-non-pettitt";
    public static final Set<String> STAT_UNRELIABLE_MINES = Set.of(
            "610301006605", // 郭家河
            "620823009201", // 新安
            "620823009203"  // 张双楼
    );

    public static final double CH4_JUMP_DELTA = 0.20;
    public static final double CO_JUMP_DELTA = 5.0;
    public static final double CH4_STEP_DELTA = 0.05;
    public static final double CO_STEP_DELTA = 5.0;
    public static final Duration MASK_PAD = Duration.ofMinutes(15);

    private GasMutationEngine() {}

    public enum MutationType { A_JUMP, B_SPIKE, C_STEP }

    /** 屏蔽窗口（标校、断线、故障前后各扩展 15 分钟）。 */
    public record MaskWindow(LocalDateTime from, LocalDateTime to) {
        public boolean covers(LocalDateTime t) {
            return t != null && !t.isBefore(from) && !t.isAfter(to);
        }
    }

    /** 原始读数输入（A 类）。 */
    public record RawSample(LocalDateTime time, double value, int status) {}

    /** 5 分钟统计输入（B/C 类）。 */
    public record StatSample(LocalDateTime slotStart, double max, double avg, double min) {}

    /** 测点上下文。 */
    public record SensorContext(String mineCode, String sensorCode, String sensorType, String address,
            SensorKind gasKind, Double alarmLimit) {
        double effectiveLimit() {
            if (alarmLimit != null && alarmLimit > 0) return alarmLimit;
            return gasKind == SensorKind.CH4 ? 1.0 : 24.0;
        }
        String unit() {
            return gasKind == SensorKind.CH4 ? "%CH4" : "ppm";
        }
        boolean statUnreliable() {
            return STAT_UNRELIABLE_MINES.contains(mineCode);
        }
    }

    /** 试算命中条目（与本地库 gas_mutation_hit 一一对应）。 */
    public record MutationHit(String hitUid, String mineCode, String sensorCode, String sensorType, String address,
            SensorKind gasKind, MutationType type, LocalDateTime eventTime, double baselineVal, double peakVal,
            double deltaVal, Double alarmLimit, boolean statUnreliable, String detail) {}

    /** A 类：亚报警原始读数瞬时跳变（矿安〔2023〕26 号基准 + 自适应 IQR 波动过滤）。 */
    public static List<MutationHit> detectTypeA(SensorContext ctx, List<RawSample> raw, List<MaskWindow> masks) {
        if (ctx.gasKind() != SensorKind.CH4 && ctx.gasKind() != SensorKind.CO) return List.of();
        if (raw == null || raw.size() < 4) return List.of();
        List<RawSample> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparing(RawSample::time));

        double minDelta = ctx.gasKind() == SensorKind.CH4 ? CH4_JUMP_DELTA : CO_JUMP_DELTA;
        double limit = ctx.effectiveLimit();
        List<MutationHit> hits = new ArrayList<>();
        LocalDateTime lastHitAt = null;

        for (int i = 1; i < sorted.size(); i++) {
            RawSample prev = sorted.get(i - 1);
            RawSample cur = sorted.get(i);
            if (prev.status() != 0 || cur.status() != 0) continue;
            if ((prev.status() & Codes.ST_NOT_REAL) != 0 || (cur.status() & Codes.ST_NOT_REAL) != 0) continue;
            if (Duration.between(prev.time(), cur.time()).toMinutes() > 5) continue;
            if (cur.value() >= limit) continue; // 达报警值由正式报警链路处置，不重复计突变
            double delta = cur.value() - prev.value();
            if (delta < minDelta) continue;
            if (isMasked(cur.time(), masks) || isMasked(prev.time(), masks)) continue;
            if (lastHitAt != null && Duration.between(lastHitAt, cur.time()).toMinutes() < 30) continue;

            // 自适应波动门槛：计算前最多 30 个正常点的四分位距 IQR，跳变必须 ≥ 3 × IQR
            double iqr = trailingIqr(sorted, i, 30);
            if (delta < Math.max(minDelta, 3.0 * iqr)) continue;

            lastHitAt = cur.time();
            String uid = "A|" + ctx.sensorCode() + "|" + DbTime.fmt(cur.time());
            String detail = String.format("读数在 %d 秒内由 %.2f%s 跃升至 %.2f%s（增量 +%.2f%s，未达报警值 %.2f%s）",
                    Math.max(1, Duration.between(prev.time(), cur.time()).getSeconds()),
                    prev.value(), ctx.unit(), cur.value(), ctx.unit(), delta, ctx.unit(), limit, ctx.unit());
            hits.add(new MutationHit(uid, ctx.mineCode(), ctx.sensorCode(), ctx.sensorType(), ctx.address(),
                    ctx.gasKind(), MutationType.A_JUMP, cur.time(), prev.value(), cur.value(), delta,
                    ctx.alarmLimit(), false, detail));
        }
        return hits;
    }

    /** B 类：5 分钟统计亚报警瞬时尖峰（捕获每分钟采样间隔之间的瞬时波动）。 */
    public static List<MutationHit> detectTypeB(SensorContext ctx, List<StatSample> stats, List<MaskWindow> masks) {
        if (ctx.gasKind() != SensorKind.CH4 && ctx.gasKind() != SensorKind.CO) return List.of();
        if (stats == null || stats.size() < 3) return List.of();
        List<StatSample> sorted = new ArrayList<>(stats);
        sorted.sort(Comparator.comparing(StatSample::slotStart));

        double minSpike = ctx.gasKind() == SensorKind.CH4 ? CH4_JUMP_DELTA : CO_JUMP_DELTA;
        double limit = ctx.effectiveLimit();
        List<MutationHit> hits = new ArrayList<>();
        LocalDateTime lastHitAt = null;

        for (int i = 1; i + 1 < sorted.size(); i++) {
            StatSample prev = sorted.get(i - 1);
            StatSample cur = sorted.get(i);
            StatSample next = sorted.get(i + 1);
            if (Duration.between(prev.slotStart(), cur.slotStart()).toMinutes() > 15
                    || Duration.between(cur.slotStart(), next.slotStart()).toMinutes() > 15) continue;
            if (cur.max() >= limit) continue;
            double neighborHigh = Math.max(prev.avg(), next.avg());
            double delta = cur.max() - neighborHigh;
            if (delta < minSpike) continue;
            // 前后相邻 5 分钟本身保持相对平稳，才算"瞬时尖峰"
            if (Math.abs(prev.avg() - next.avg()) > minSpike * 0.6) continue;
            if (isMasked(cur.slotStart(), masks)) continue;
            if (lastHitAt != null && Duration.between(lastHitAt, cur.slotStart()).toMinutes() < 30) continue;

            lastHitAt = cur.slotStart();
            String uid = "B|" + ctx.sensorCode() + "|" + DbTime.fmt(cur.slotStart());
            String detail = String.format("5 分钟统计峰值 %.2f%s 较相邻基线 %.2f%s 瞬时抬升 +%.2f%s（未达报警值 %.2f%s）",
                    cur.max(), ctx.unit(), neighborHigh, ctx.unit(), delta, ctx.unit(), limit, ctx.unit());
            hits.add(new MutationHit(uid, ctx.mineCode(), ctx.sensorCode(), ctx.sensorType(), ctx.address(),
                    ctx.gasKind(), MutationType.B_SPIKE, cur.slotStart(), neighborHigh, cur.max(), delta,
                    ctx.alarmLimit(), ctx.statUnreliable(), detail));
        }
        return hits;
    }

    /** C 类：双窗截尾中位数基线换台阶检测（非 Pettitt 算法：6 小时前窗 vs 连续 2 小时后窗）。 */
    public static List<MutationHit> detectTypeC(SensorContext ctx, List<StatSample> stats, List<MaskWindow> masks) {
        if (ctx.gasKind() != SensorKind.CH4 && ctx.gasKind() != SensorKind.CO) return List.of();
        if (stats == null || stats.size() < 24) return List.of();

        // 按自然小时汇总有效 5 分钟均值
        TreeMap<LocalDateTime, List<Double>> hourly = new TreeMap<>();
        for (StatSample s : stats) {
            if (isMasked(s.slotStart(), masks)) continue;
            LocalDateTime hr = s.slotStart().withMinute(0).withSecond(0).withNano(0);
            hourly.computeIfAbsent(hr, k -> new ArrayList<>()).add(s.avg());
        }
        List<LocalDateTime> hours = new ArrayList<>(hourly.keySet());
        if (hours.size() < 8) return List.of();

        double minStep = ctx.gasKind() == SensorKind.CH4 ? CH4_STEP_DELTA : CO_STEP_DELTA;
        List<MutationHit> hits = new ArrayList<>();
        LocalDateTime lastHitHr = null;

        for (int i = 6; i + 1 < hours.size(); i++) {
            LocalDateTime h1 = hours.get(i);
            LocalDateTime h2 = hours.get(i + 1);
            if (!h2.equals(h1.plusHours(1))) continue;
            if (Duration.between(hours.get(i - 6), h1).toHours() > 8) continue;
            if (lastHitHr != null && Duration.between(lastHitHr, h1).toHours() < 6) continue;

            double[] preVals = new double[6];
            for (int k = 0; k < 6; k++) preVals[k] = trimmedMean(hourly.get(hours.get(i - 6 + k)));
            double preMedian = median(preVals);
            double preMad = mad(preVals, preMedian);

            double post1 = trimmedMean(hourly.get(h1));
            double post2 = trimmedMean(hourly.get(h2));
            double d1 = post1 - preMedian;
            double d2 = post2 - preMedian;
            double threshold = Math.max(minStep, 2.5 * preMad);

            // 连续两个小时均同向偏移并稳定超出波动带，防止单小时偶发抖动误判
            boolean sameDir = (d1 > 0 && d2 > 0) || (d1 < 0 && d2 < 0);
            if (!sameDir || Math.abs(d1) < threshold || Math.abs(d2) < threshold) continue;

            lastHitHr = h1;
            double postAvg = (post1 + post2) / 2.0;
            double delta = postAvg - preMedian;
            String uid = "C|" + ctx.sensorCode() + "|" + DbTime.fmt(h1);
            String dirWord = delta > 0 ? "抬升" : "下降";
            String detail = String.format("基线均值由前 6 小时 %.2f%s %s至 %.2f%s（变化 %+.2f%s，持续 ≥2 小时）",
                    preMedian, ctx.unit(), dirWord, postAvg, ctx.unit(), delta, ctx.unit());
            hits.add(new MutationHit(uid, ctx.mineCode(), ctx.sensorCode(), ctx.sensorType(), ctx.address(),
                    ctx.gasKind(), MutationType.C_STEP, h1, preMedian, postAvg, delta,
                    ctx.alarmLimit(), ctx.statUnreliable(), detail));
        }
        return hits;
    }

    private static boolean isMasked(LocalDateTime t, List<MaskWindow> masks) {
        if (masks == null || masks.isEmpty()) return false;
        for (MaskWindow m : masks) if (m.covers(t)) return true;
        return false;
    }

    private static double trailingIqr(List<RawSample> sorted, int endExclusive, int maxCount) {
        List<Double> vals = new ArrayList<>(maxCount);
        for (int i = Math.max(0, endExclusive - maxCount); i < endExclusive; i++) {
            RawSample r = sorted.get(i);
            if (r.status() == 0) vals.add(r.value());
        }
        if (vals.size() < 4) return 0.0;
        double[] arr = vals.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        double q1 = arr[arr.length / 4];
        double q3 = arr[(arr.length * 3) / 4];
        return Math.max(0.0, q3 - q1);
    }

    static double trimmedMean(List<Double> values) {
        if (values == null || values.isEmpty()) return 0.0;
        double[] arr = values.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        if (arr.length <= 2) {
            double s = 0;
            for (double v : arr) s += v;
            return s / arr.length;
        }
        int trim = Math.max(1, arr.length / 10);
        if (trim * 2 >= arr.length) trim = 0;
        double s = 0;
        for (int i = trim; i < arr.length - trim; i++) s += arr[i];
        return s / (arr.length - 2 * trim);
    }

    static double median(double[] values) {
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        int mid = copy.length / 2;
        return copy.length % 2 == 1 ? copy[mid] : (copy[mid - 1] + copy[mid]) / 2.0;
    }

    static double mad(double[] values, double med) {
        double[] dev = new double[values.length];
        for (int i = 0; i < values.length; i++) dev[i] = Math.abs(values[i] - med);
        return median(dev);
    }
}
