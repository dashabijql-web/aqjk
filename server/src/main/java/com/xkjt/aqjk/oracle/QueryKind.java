package com.xkjt.aqjk.oracle;

/** 查询分哪一档，决定单条查询限时（见 {@link OracleProperties}）。 */
public enum QueryKind {
    /** 实时表、分站表：每 10 秒采一次，3 秒 */
    REALTIME,
    /** 增量：报警、5 分钟统计、表名单，8 秒 */
    INCREMENTAL,
    /** 在线历史查询（页面上点出来的），15 秒；走 {@link OracleDb#online}，每库同时最多 3 条 */
    HISTORY
}
