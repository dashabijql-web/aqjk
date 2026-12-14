package com.xkjt.aqjk.drill;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.xkjt.aqjk.screen.Codes;

/**
 * 测点历史曲线纯算法工具（无 I/O，便于穷举单测）：
 * <ul>
 * <li><b>Min-Max 分桶抽稀</b>：原始读数 ≤ 2000 点原样返回；超过 2000 点按时间均分 800 桶，每桶保留最小、最大两点并维持时间序，
 *     最多 1600 点且绝不丢失尖峰（第六轮评审第 4 题）。</li>
 * <li><b>开关量跳变压缩</b>：只保留首尾与状态/读数跳变点，配合前端阶梯线绘制。</li>
 * <li><b>玉华 5 分钟统计偏移修正</b>：仅当 maxTime 与 minTime 均落在 [start-5m, start) 时回调 5 分钟并标注原始时段。</li>
 * <li><b>新疆 100 万秒极值时刻修正</b>：与 StatDetector 同口径。</li>
 * <li><b>断线/静默断弧标注</b>：两点间隔超过 15 分钟或状态位故障时打断弧标记，前端插 null 不画斜线。</li>
 * </ul>
 */
public final class HistorySampler {

    public static final int RAW_LIMIT = 2000;
    public static final int BUCKET_COUNT = 800;
    public static final Duration GAP_BREAK = Duration.ofMinutes(15);
    public static final String YUHUA_MINE = "141026014453";
    static final long MILLION = 1_000_000L;

    private HistorySampler() {}

    /** 原始读数点（24 小时以内或开关量）。 */
    public record RawPoint(LocalDateTime time, Double value, String rawValue, int status, boolean gapAfter) {}

    /** 5 分钟统计点（>24 小时且 ≤30 天模拟量）。 */
    public record StatPoint(LocalDateTime time, LocalDateTime endTime, Double max, Double avg, Double min,
            LocalDateTime maxTime, LocalDateTime minTime, boolean shifted, LocalDateTime originalSlotStart, boolean gapAfter) {}

    /** 抽稀结果。 */
    public record SampledRaw(List<RawPoint> points, int rawCount, boolean downsampled) {}

    /**
     * 模拟量原始读数 Min-Max 分桶抽稀，并标注 >15 分钟断弧。
     */
    public static SampledRaw sampleAnalogRaw(List<RawPoint> sorted) {
        if (sorted == null || sorted.isEmpty()) return new SampledRaw(List.of(), 0, false);
        int rawCount = sorted.size();
        List<RawPoint> base;
        boolean downsampled = false;
        if (rawCount <= RAW_LIMIT) {
            base = sorted;
        } else {
            downsampled = true;
            base = minMaxBucket(sorted, BUCKET_COUNT);
        }
        return new SampledRaw(markRawGaps(base), rawCount, downsampled);
    }

    /**
     * 开关量原始读数跳变压缩：先在完整原始序列上标注真实断线/超 15 分钟停传断弧，
     * 再压缩连续相同状态（仅保留首尾、状态/读数跳变点、真实断弧前后点），
     * 既优化前端渲染与列表阅读，又绝不把“正常持续不变超过 15 分钟”误标成断线。
     */
    public static SampledRaw compressSwitchRaw(List<RawPoint> sorted) {
        if (sorted == null || sorted.isEmpty()) return new SampledRaw(List.of(), 0, false);
        int rawCount = sorted.size();
        List<RawPoint> marked = markRawGaps(sorted);
        List<RawPoint> kept = new ArrayList<>();
        RawPoint prev = null;
        for (int i = 0; i < marked.size(); i++) {
            RawPoint cur = marked.get(i);
            boolean first = (i == 0);
            boolean last = (i == marked.size() - 1);
            boolean changed = prev != null && (!safeEq(prev.rawValue(), cur.rawValue()) || prev.status() != cur.status());
            boolean afterRawGap = prev != null && prev.gapAfter();
            boolean beforeRawGap = cur.gapAfter();
            if (first || last || changed || afterRawGap || beforeRawGap) {
                kept.add(cur);
            }
            prev = cur;
        }
        return new SampledRaw(kept, rawCount, kept.size() < rawCount);
    }

    /**
     * 5 分钟统计数据规整：玉华 +5 分钟偏移自适应修正、新疆 100 万秒极值修正、按时段排序去重、标注 >15 分钟断弧。
     */
    public static List<StatPoint> normalizeStats(String mineCode, List<StatPoint> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        boolean yuhua = YUHUA_MINE.equals(mineCode);
        List<StatPoint> fixed = new ArrayList<>(raw.size());
        for (StatPoint s : raw) {
            LocalDateTime start = s.time();
            LocalDateTime end = s.endTime() != null ? s.endTime() : start.plusMinutes(5);
            LocalDateTime maxT = fixMillion(start, s.maxTime());
            LocalDateTime minT = fixMillion(start, s.minTime());
            boolean shifted = false;
            LocalDateTime orig = null;
            if (yuhua && shouldShiftYuhua(start, maxT, minT)) {
                orig = start;
                start = start.minusMinutes(5);
                end = end.minusMinutes(5);
                shifted = true;
            }
            fixed.add(new StatPoint(start, end, s.max(), s.avg(), s.min(), maxT, minT, shifted, orig, false));
        }
        fixed.sort(Comparator.comparing(StatPoint::time));
        // 同一时段（张双楼/郭家河重复行）合并保留最极端值
        List<StatPoint> dedup = new ArrayList<>(fixed.size());
        for (StatPoint cur : fixed) {
            if (!dedup.isEmpty() && dedup.get(dedup.size() - 1).time().equals(cur.time())) {
                StatPoint prev = dedup.get(dedup.size() - 1);
                Double max = maxVal(prev.max(), cur.max());
                Double min = minVal(prev.min(), cur.min());
                Double avg = prev.avg() != null ? prev.avg() : cur.avg();
                LocalDateTime maxT = (cur.max() != null && (prev.max() == null || cur.max() > prev.max())) ? cur.maxTime() : prev.maxTime();
                LocalDateTime minT = (cur.min() != null && (prev.min() == null || cur.min() < prev.min())) ? cur.minTime() : prev.minTime();
                dedup.set(dedup.size() - 1, new StatPoint(prev.time(), prev.endTime(), max, avg, min, maxT, minT,
                        prev.shifted() || cur.shifted(), prev.originalSlotStart() != null ? prev.originalSlotStart() : cur.originalSlotStart(), false));
            } else {
                dedup.add(cur);
            }
        }
        // 超过 15 分钟的统计空档标断弧
        List<StatPoint> out = new ArrayList<>(dedup.size());
        for (int i = 0; i < dedup.size(); i++) {
            StatPoint cur = dedup.get(i);
            boolean gap = i + 1 < dedup.size() && Duration.between(cur.time(), dedup.get(i + 1).time()).compareTo(GAP_BREAK) > 0;
            out.add(new StatPoint(cur.time(), cur.endTime(), cur.max(), cur.avg(), cur.min(), cur.maxTime(), cur.minTime(),
                    cur.shifted(), cur.originalSlotStart(), gap));
        }
        return out;
    }

    /** 玉华 5 分钟统计仅当极值时刻全落在前一个 5 分钟 [start-5m, start) 内才回调 5 分钟；厂家修好后自然不命中。 */
    static boolean shouldShiftYuhua(LocalDateTime start, LocalDateTime maxTime, LocalDateTime minTime) {
        if (start == null || (maxTime == null && minTime == null)) return false;
        LocalDateTime winStart = start.minusMinutes(5);
        boolean maxOk = maxTime == null || (!maxTime.isBefore(winStart) && maxTime.isBefore(start));
        boolean minOk = minTime == null || (!minTime.isBefore(winStart) && minTime.isBefore(start));
        return maxOk && minOk;
    }

    static LocalDateTime fixMillion(LocalDateTime start, LocalDateTime extreme) {
        if (start == null || extreme == null) return extreme;
        long diff = Duration.between(extreme, start).getSeconds();
        if (diff >= MILLION - 300 && diff <= MILLION) return extreme.plusSeconds(MILLION);
        return extreme;
    }

    static List<RawPoint> minMaxBucket(List<RawPoint> sorted, int buckets) {
        LocalDateTime first = sorted.get(0).time();
        LocalDateTime last = sorted.get(sorted.size() - 1).time();
        long spanMs = Math.max(1L, Duration.between(first, last).toMillis());

        @SuppressWarnings("unchecked")
        List<RawPoint>[] groups = new List[buckets];
        for (RawPoint p : sorted) {
            long offset = Duration.between(first, p.time()).toMillis();
            int idx = (int) Math.min(buckets - 1, Math.max(0, (offset * buckets) / (spanMs + 1)));
            if (groups[idx] == null) groups[idx] = new ArrayList<>(4);
            groups[idx].add(p);
        }

        List<RawPoint> out = new ArrayList<>(buckets * 2);
        for (List<RawPoint> g : groups) {
            if (g == null || g.isEmpty()) continue;
            if (g.size() <= 2) {
                out.addAll(g);
                continue;
            }
            int minIdx = -1, maxIdx = -1;
            double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < g.size(); i++) {
                Double v = g.get(i).value();
                if (v == null) continue;
                if (v < minV) { minV = v; minIdx = i; }
                if (v > maxV) { maxV = v; maxIdx = i; }
            }
            if (minIdx < 0) {
                out.add(g.get(0));
                if (g.size() > 1) out.add(g.get(g.size() - 1));
            } else if (minIdx == maxIdx) {
                out.add(g.get(minIdx));
            } else if (minIdx < maxIdx) {
                out.add(g.get(minIdx));
                out.add(g.get(maxIdx));
            } else {
                out.add(g.get(maxIdx));
                out.add(g.get(minIdx));
            }
        }
        return out;
    }

    private static List<RawPoint> markRawGaps(List<RawPoint> pts) {
        List<RawPoint> out = new ArrayList<>(pts.size());
        for (int i = 0; i < pts.size(); i++) {
            RawPoint cur = pts.get(i);
            boolean faulty = (cur.status() & Codes.ST_NOT_REAL) != 0;
            boolean silence = i + 1 < pts.size() && Duration.between(cur.time(), pts.get(i + 1).time()).compareTo(GAP_BREAK) > 0;
            out.add(new RawPoint(cur.time(), faulty ? null : cur.value(), cur.rawValue(), cur.status(), faulty || silence));
        }
        return out;
    }

    private static boolean safeEq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static Double maxVal(Double a, Double b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.max(a, b);
    }

    private static Double minVal(Double a, Double b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.min(a, b);
    }
}
