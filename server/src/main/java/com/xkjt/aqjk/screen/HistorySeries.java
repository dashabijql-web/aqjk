package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

import com.xkjt.aqjk.oracle.DbTime;

/** 历史原表、统计和开关量统一成时间序列。抽稀只用于绘图，不影响明细。 */
final class HistorySeries {
    record Sample(LocalDateTime time, Double value, Double min, Double avg, Integer status, String text, boolean conflict, LocalDateTime reported) {
        Sample(LocalDateTime time, Double value, Double min, Double avg, Integer status, String text, boolean conflict) {
            this(time, value, min, avg, status, text, conflict, null);
        }
        boolean missing() {
            return conflict || value == null || status != null && (status & (Codes.ST_NOT_REAL | Codes.ST_OVER_RANGE)) != 0;
        }
        boolean calibrated() { return status != null && (status & Codes.ST_CALIBRATE) != 0; }
    }

    private final TreeMap<LocalDateTime, Sample> data = new TreeMap<>();
    private int duplicates;
    private int invalid;

    void add(Sample s) {
        if (s.time() == null) {
            invalid++;
            return;
        }
        data.merge(s.time(), s, (a, b) -> {
            duplicates++;
            return a.equals(b) ? a : new Sample(a.time(), null, null, null, null, null, true);
        });
    }

    HistoryView.Series build(LocalDateTime start, LocalDateTime end, boolean analog, boolean stats) {
        List<HistoryView.Row> rows = new ArrayList<>();
        Sample last = null;
        int segment = 0;
        int conflicts = 0;
        for (var s : data.values()) {
            if (s.time().isBefore(start) || !s.time().isBefore(end)) continue;
            if (s.conflict()) conflicts++;
            boolean gap = last != null && (s.time().isAfter(last.time().plusMinutes(15)) || last.missing() || s.missing());
            if (gap) segment++;
            boolean same = !analog && last != null && !gap && Objects.equals(last.value(), s.value())
                    && Objects.equals(last.status(), s.status());
            last = s;
            String at = DbTime.fmt(s.time());
            if (same) {
                var r = rows.get(rows.size() - 1);
                rows.set(rows.size() - 1, r.through(at));
            } else {
                rows.add(new HistoryView.Row(at, analog ? null : at, s.value(), s.min(), s.avg(), s.status(), s.text(),
                        s.missing(), s.calibrated(), s.conflict(), segment, s.reported() == null ? null : DbTime.fmt(s.reported())));
            }
        }
        List<Integer> plot = analog && rows.size() > 2000 ? extrema(rows, start, end) : null;
        return new HistoryView.Series(stats ? "STATS" : analog ? "RAW" : "SWITCH", rows, plot, duplicates, conflicts, invalid);
    }

    /** 每段取上界最大的时刻、下界最小的时刻，按原始下标返回。缺数区间由 segment 保留。 */
    static List<Integer> extrema(List<HistoryView.Row> rows, LocalDateTime start, LocalDateTime end) {
        long span = Duration.between(start, end).toSeconds();
        int bucket = -1, lo = -1, hi = -1;
        List<Integer> indices = new ArrayList<>(1600);
        for (int i = 0; i < rows.size(); i++) {
            var r = rows.get(i);
            if (r.missing()) continue;
            int b = (int) (Duration.between(start, DbTime.parse(r.time())).toSeconds() * 800 / span);
            if (b != bucket) {
                append(indices, lo, hi);
                lo = hi = i;
                bucket = b;
            } else {
                if (bottom(r) < bottom(rows.get(lo))) lo = i;
                if (r.value() >= rows.get(hi).value()) hi = i;
            }
        }
        append(indices, lo, hi);
        return indices;
    }

    private static double bottom(HistoryView.Row r) { return r.min() != null ? r.min() : r.value(); }

    private static void append(List<Integer> out, int lo, int hi) {
        if (lo < 0) return;
        out.add(Math.min(lo, hi));
        if (lo != hi) out.add(Math.max(lo, hi));
    }
}
