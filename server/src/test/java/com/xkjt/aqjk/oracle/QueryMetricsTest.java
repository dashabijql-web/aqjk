package com.xkjt.aqjk.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** A9 挂机查询与 JVM 观测指标单元测试。 */
class QueryMetricsTest {

    @Test
    void 按库和查询标签累计次数耗时慢查询与失败_拉取后清零() {
        QueryMetrics metrics = new QueryMetrics();
        metrics.record("xj", "实时", 120, false, 3000);
        metrics.record("xj", "实时", 3200, false, 3000);
        metrics.record("xj", "实时", 5000, true, 3000);
        metrics.record("sg", "5 分钟统计", 800, false, 3000);

        List<QueryMetrics.SqlSummary> batch1 = metrics.drainSummaries();
        assertThat(batch1).hasSize(2);

        QueryMetrics.SqlSummary sg = batch1.get(0);
        assertThat(sg.db()).isEqualTo("sg");
        assertThat(sg.label()).isEqualTo("5 分钟统计");
        assertThat(sg.count()).isEqualTo(1);
        assertThat(sg.errors()).isZero();
        assertThat(sg.slow()).isZero();
        assertThat(sg.avgMs()).isEqualTo(800);
        assertThat(sg.maxMs()).isEqualTo(800);

        QueryMetrics.SqlSummary xj = batch1.get(1);
        assertThat(xj.db()).isEqualTo("xj");
        assertThat(xj.label()).isEqualTo("实时");
        assertThat(xj.count()).isEqualTo(3);
        assertThat(xj.errors()).isEqualTo(1);
        assertThat(xj.slow()).isEqualTo(2);
        assertThat(xj.avgMs()).isEqualTo((120 + 3200 + 5000) / 3);
        assertThat(xj.maxMs()).isEqualTo(5000);

        // 拉取后清零，无新流量返回空
        assertThat(metrics.drainSummaries()).isEmpty();
    }

    @Test
    void jvm快照读取非负内存与线程数() {
        QueryMetrics.JvmSnapshot jvm = QueryMetrics.jvmSnapshot();
        assertThat(jvm.heapUsedMb()).isGreaterThanOrEqualTo(0);
        assertThat(jvm.heapCommittedMb()).isGreaterThanOrEqualTo(jvm.heapUsedMb());
        assertThat(jvm.nonHeapUsedMb()).isGreaterThanOrEqualTo(0);
        assertThat(jvm.threads()).isGreaterThan(0);
    }
}
