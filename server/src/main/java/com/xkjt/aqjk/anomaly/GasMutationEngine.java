package com.xkjt.aqjk.anomaly;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.SensorKind;

/**
 * F0 测点气体突变试算引擎（纯统计规则，严格规避专利 CN118013433A Pettitt 变点算法）。
 *
 * <p><b>规则范围（聚焦短时亚报警突变，已下线按小时均值比高低的 C 类基线换台阶）</b>：
 * 全部采用可复算、可解释的确定性阈值与滑窗统计：
 * <ol>
 * <li><b>A 类（亚报警阶跃跳变 A_JUMP）</b>：排除标校（007）及故障/断线（004/005/006/008）前后 15 分钟窗口后，
 *     相邻 5 分钟内有效原始读数（status==0）瞬时跃升达矿安〔2023〕26 号基准（甲烷 ≥ 0.20%、CO ≥ 5 ppm）、
 *     未触及报警门限且超出该测点滚动四分位距（IQR）3 倍以上。</li>
 * <li><b>B 类（亚报警瞬时尖峰 B_SPIKE）</b>：基于 5 分钟统计表 MAX_VALUE，在排除标校/故障窗口且未触及报警门限前提下，
 *     当段最大值较前后相邻段均值的较高者跃升 ≥ 0.20% CH4 或 ≥ 5 ppm CO，且前后相邻段平稳（差值 &lt; 0.6 倍门限）。</li>
 * </ol>
 *
 * <p><b>输出边界</b>：所有结果仅进入试算表 {@code gas_mutation_hit}，绝不进入正式报警统计或声音播报；文案仅客观陈述数值变化，
 * 严禁出现"遮挡、造假、隐瞒"等主观定性表述；对郭家河、新安、张双楼三座 5 分钟统计存在已知缺陷的矿井统一标注 {@code statUnreliable=true}。
 */
public final class GasMutationEngine {

    public static final String RULE_VERSION = "F0-v2-ab";
    public static final Set<String> STAT_UNRELIABLE_MINES = Set.of(
            "610301006605", // 郭家河
            "620823009201", // 新安
            "620823009203"  // 张双楼
    );

    public static final double CH4_JUMP_DELTA = 0.20;
    public static final double CO_JUMP_DELTA = 5.0;
    public static final Duration MASK_PAD = Duration.ofMinutes(15);

    private GasMutationEngine() {}

    public enum MutationType { A_JUMP, B_SPIKE }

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
            if (hasNearbyAlarm(sorted, i, limit)) continue; // 紧邻正式超限（上升沿/回落尾波）归属正式报警，不重复计为亚报警突变
            if (lastHitAt != null && Duration.between(lastHitAt, cur.time()).toMinutes() < 30) continue;

            // 自适应波动门槛：计算前最多 30 个正常点的四分位距 IQR，跳变必须 ≥ 3 × IQR
            double iqr = trailingIqr(sorted, i, 30);
            if (delta < Math.max(minDelta, 3.0 * iqr)) continue;

            lastHitAt = cur.time();
            String uid = "A|" + ctx.sensorCode() + "|" + DbTime.fmt(cur.time());
            String detail = String.format("%d 秒内读数由 %.2f%s 突升至 %.2f%s（升幅 +%.2f%s，未达报警值 %.2f%s）",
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
            if (hasNearbyStatOverLimit(sorted, i, limit)) continue; // 前后 15 分钟内已达报警值则归属正式报警，不计亚报警尖峰
            if (lastHitAt != null && Duration.between(lastHitAt, cur.slotStart()).toMinutes() < 30) continue;

            lastHitAt = cur.slotStart();
            String uid = "B|" + ctx.sensorCode() + "|" + DbTime.fmt(cur.slotStart());
            String detail = String.format("5 分钟内最大值 %.2f%s，较前后时段均值 %.2f%s 高出 +%.2f%s（未达报警值 %.2f%s）",
                    cur.max(), ctx.unit(), neighborHigh, ctx.unit(), delta, ctx.unit(), limit, ctx.unit());
            hits.add(new MutationHit(uid, ctx.mineCode(), ctx.sensorCode(), ctx.sensorType(), ctx.address(),
                    ctx.gasKind(), MutationType.B_SPIKE, cur.slotStart(), neighborHigh, cur.max(), delta,
                    ctx.alarmLimit(), ctx.statUnreliable(), detail));
        }
        return hits;
    }

    private static boolean isMasked(LocalDateTime t, List<MaskWindow> masks) {
        if (masks == null || masks.isEmpty()) return false;
        for (MaskWindow m : masks) if (m.covers(t)) return true;
        return false;
    }

    /** 检查当前跳变前后 [-10m, +15m] 内是否存在真实超限读数或超限状态位，避免把正式报警的上升沿误算成"未报警突变"。 */
    private static boolean hasNearbyAlarm(List<RawSample> sorted, int idx, double limit) {
        LocalDateTime curTime = sorted.get(idx).time();
        LocalDateTime winStart = curTime.minusMinutes(10);
        LocalDateTime winEnd = curTime.plusMinutes(15);
        for (int j = idx - 1; j >= 0; j--) {
            RawSample r = sorted.get(j);
            if (r.time().isBefore(winStart)) break;
            if ((r.status() & Codes.ST_NOT_REAL) != 0) continue;
            if (r.value() >= limit || (r.status() & Codes.ST_OVER) != 0) return true;
        }
        for (int j = idx + 1; j < sorted.size(); j++) {
            RawSample r = sorted.get(j);
            if (r.time().isAfter(winEnd)) break;
            if ((r.status() & Codes.ST_NOT_REAL) != 0) continue;
            if (r.value() >= limit || (r.status() & Codes.ST_OVER) != 0) return true;
        }
        return false;
    }

    /** 检查当前 5 分钟统计段前后 ±15 分钟内是否已有达报警门限的统计峰值。 */
    private static boolean hasNearbyStatOverLimit(List<StatSample> sorted, int idx, double limit) {
        LocalDateTime curTime = sorted.get(idx).slotStart();
        LocalDateTime winStart = curTime.minusMinutes(15);
        LocalDateTime winEnd = curTime.plusMinutes(15);
        for (int j = idx - 1; j >= 0; j--) {
            StatSample s = sorted.get(j);
            if (s.slotStart().isBefore(winStart)) break;
            if (s.max() >= limit) return true;
        }
        for (int j = idx + 1; j < sorted.size(); j++) {
            StatSample s = sorted.get(j);
            if (s.slotStart().isAfter(winEnd)) break;
            if (s.max() >= limit) return true;
        }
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
}
