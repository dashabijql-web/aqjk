package com.xkjt.aqjk.oracle;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 三个 Oracle 库的取数设置（application.yml 的 aqjk.oracle.*，A2）。默认值就是改版计划 A2 定的，一般不用改。
 *
 * @param enabled             false 时不连 Oracle（后端测试用；正式、开发都是 true）
 * @param poolMin             每库连接池至少留几个连接
 * @param poolMax             每库连接池最多几个连接（采集 1 个 + 在线查询 onlineConcurrency 个，要放得下）
 * @param connectTimeout      建连接、从池里等连接最多多久
 * @param realtimeTimeout     单条查询限时：实时表、分站表（每 10 秒采一次）
 * @param incrementalTimeout  单条查询限时：增量（报警、5 分钟统计、表名单）
 * @param historyTimeout      单条查询限时：在线历史查询（页面上点出来的）
 * @param socketReadTimeout   驱动层兜底：一次网络读等这么久就断开这个连接（防止 cancel 没送到时线程一直卡着）
 * @param onlineConcurrency   每库同时最多几条在线历史查询
 * @param onlineQueueWait     在线查询排队超过这么久就拒绝（页面提示"查询的人太多"）
 * @param fetchSize           每次网络往返取多少行（驱动默认 10 行，实时表几千行要往返几百次）
 * @param maxRows             一条查询最多多少行，超过算出错（防止漏了条件扫出几百万行）
 * @param missingTableCooldown 遇到 ORA-00942（表不存在）重新查表名单，两次之间至少隔多久
 * @param tablesRetry         表名单没载入成功（库连不上）时多久再试
 * @param slowQuery           超过这么久的查询记一条 WARN 日志（A9 挂机测试看）
 */
@ConfigurationProperties("aqjk.oracle")
public record OracleProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("2") int poolMin,
        @DefaultValue("5") int poolMax,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("3s") Duration realtimeTimeout,
        @DefaultValue("8s") Duration incrementalTimeout,
        @DefaultValue("15s") Duration historyTimeout,
        @DefaultValue("20s") Duration socketReadTimeout,
        @DefaultValue("3") int onlineConcurrency,
        @DefaultValue("3s") Duration onlineQueueWait,
        @DefaultValue("500") int fetchSize,
        @DefaultValue("500000") int maxRows,
        @DefaultValue("60s") Duration missingTableCooldown,
        @DefaultValue("60s") Duration tablesRetry,
        @DefaultValue("2s") Duration slowQuery) {

    public OracleProperties {
        if (poolMax < onlineConcurrency + 1)
            throw new IllegalArgumentException("aqjk.oracle.pool-max（" + poolMax + "）至少要比 online-concurrency（"
                    + onlineConcurrency + "）多 1：采集线程要占一个连接");
        if (poolMin > poolMax) throw new IllegalArgumentException("aqjk.oracle.pool-min 不能大于 pool-max");
        if (socketReadTimeout.compareTo(historyTimeout) <= 0)
            throw new IllegalArgumentException("aqjk.oracle.socket-read-timeout 要比 history-timeout 长（它是兜底的）");
    }

    /** 默认值（测试、命令行用）。 */
    public static OracleProperties defaults() {
        return new OracleProperties(true, 2, 5, Duration.ofSeconds(5), Duration.ofSeconds(3), Duration.ofSeconds(8),
                Duration.ofSeconds(15), Duration.ofSeconds(20), 3, Duration.ofSeconds(3), 500, 500_000,
                Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofSeconds(2));
    }

    Duration timeoutOf(QueryKind kind) {
        return switch (kind) {
            case REALTIME -> realtimeTimeout;
            case INCREMENTAL -> incrementalTimeout;
            case HISTORY -> historyTimeout;
        };
    }
}
