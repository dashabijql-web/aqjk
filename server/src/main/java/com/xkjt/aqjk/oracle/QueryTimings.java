package com.xkjt.aqjk.oracle;

import java.util.LinkedHashMap;
import java.util.Map;

/** 每库一份，按固定业务类别累计单条 SQL 的执行和结果读取耗时。只保留当前统计周期的汇总。 */
final class QueryTimings {
    record Totals(long count, long errors, long totalMicros, long maxMicros) {
        Totals add(long micros, boolean failed) {
            return new Totals(count + 1, errors + (failed ? 1 : 0), totalMicros + micros, Math.max(maxMicros, micros));
        }
    }

    private final Map<String, Totals> groups = new LinkedHashMap<>();

    synchronized void record(String label, long micros, boolean failed) {
        groups.compute(label, (key, t) -> (t == null ? new Totals(0, 0, 0, 0) : t).add(micros, failed));
    }

    synchronized Map<String, Totals> drain() {
        var data = Map.copyOf(groups);
        groups.clear();
        return data;
    }
}
