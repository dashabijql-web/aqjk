package com.xkjt.aqjk.oracle;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A9 挂机观测指标：按“库 + 查询项”记录 SQL 次数、耗时、慢查询与失败数，并采集 JVM 堆/非堆内存快照。
 * 内存占用固定（仅按有限查询标签建桶），无锁累计，不影响采集与在线查询延迟。
 */
public final class QueryMetrics {

    public record SqlSummary(String db, String label, long count, long errors, long slow, long avgMs, long maxMs) {}

    public record JvmSnapshot(long heapUsedMb, long heapCommittedMb, long heapMaxMb, long nonHeapUsedMb, int threads) {}

    private static final class Bucket {
        final LongAdder count = new LongAdder();
        final LongAdder errors = new LongAdder();
        final LongAdder slow = new LongAdder();
        final LongAdder totalMs = new LongAdder();
        final AtomicLong maxMs = new AtomicLong();

        void record(long elapsedMs, boolean failed, boolean isSlow) {
            count.increment();
            totalMs.add(elapsedMs);
            if (failed) errors.increment();
            if (isSlow) slow.increment();
            maxMs.accumulateAndGet(elapsedMs, Math::max);
        }

        SqlSummary snapshotAndReset(String db, String label) {
            long c = count.sumThenReset();
            long e = errors.sumThenReset();
            long s = slow.sumThenReset();
            long tot = totalMs.sumThenReset();
            long max = maxMs.getAndSet(0);
            return new SqlSummary(db, label, c, e, s, c == 0 ? 0 : tot / c, max);
        }
    }

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public void record(String db, String label, long elapsedMs, boolean failed, long slowThresholdMs) {
        String key = db + "|" + (label == null || label.isBlank() ? "未命名" : label);
        buckets.computeIfAbsent(key, k -> new Bucket()).record(elapsedMs, failed, elapsedMs >= slowThresholdMs);
    }

    /** 取出当前周期内有流量的各查询项汇总并清零，用于定时输出 A9 SQL 观测日志。 */
    public List<SqlSummary> drainSummaries() {
        return buckets.entrySet().stream()
                .map(e -> {
                    int sep = e.getKey().indexOf('|');
                    String db = sep > 0 ? e.getKey().substring(0, sep) : e.getKey();
                    String label = sep > 0 ? e.getKey().substring(sep + 1) : "";
                    return e.getValue().snapshotAndReset(db, label);
                })
                .filter(s -> s.count() > 0)
                .sorted(Comparator.comparing(SqlSummary::db).thenComparing(SqlSummary::label))
                .toList();
    }

    public static JvmSnapshot jvmSnapshot() {
        MemoryMXBean mx = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mx.getHeapMemoryUsage();
        MemoryUsage nonHeap = mx.getNonHeapMemoryUsage();
        long mb = 1024L * 1024L;
        return new JvmSnapshot(
                heap.getUsed() / mb,
                heap.getCommitted() / mb,
                heap.getMax() > 0 ? heap.getMax() / mb : -1,
                nonHeap.getUsed() / mb,
                ManagementFactory.getThreadMXBean().getThreadCount());
    }
}
