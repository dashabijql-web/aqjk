package com.xkjt.aqjk.oracle;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.config.DbSettings.Conn;

/**
 * 三个 Oracle 库（xj 新疆库、sg 陕甘库、tg 托管库）的取数入口，各一个 {@link OracleDb}。
 * 每个库里都有别的矿的旧数据，取数一律按 {@link #mines(String)} 给的矿编码过滤。
 *
 * <p>启动后、年末 23:55 与元旦 00:00:05、每天 00:01 / 00:05 / 00:15（解析程序换天建表前后）各查一次表名单。
 * {@code aqjk.oracle.enabled=false}（后端测试）时一个库都不连。
 */
@Component
public class OracleDbs implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(OracleDbs.class);

    private final Map<String, OracleDb> dbs;
    private final Map<String, List<Mine>> minesByDb;

    public OracleDbs(DbSettings settings, AqjkProperties props, OracleProperties op) {
        Map<String, OracleDb> m = new LinkedHashMap<>();
        if (op.enabled()) {
            for (Conn c : settings.all().values()) m.put(c.key(), new OracleDb(c, op));
        } else {
            log.info("aqjk.oracle.enabled=false：不连 Oracle");
        }
        this.dbs = Collections.unmodifiableMap(m);

        Map<String, List<Mine>> byDb = new LinkedHashMap<>();
        for (Mine mine : props.mines() == null ? List.<Mine>of() : props.mines())
            byDb.computeIfAbsent(mine.db(), k -> new ArrayList<>()).add(mine);
        byDb.replaceAll((k, v) -> List.copyOf(v));
        this.minesByDb = Collections.unmodifiableMap(byDb);
    }

    /** 排在采集器（screen.ScreenCache，@Order(10)）前面：先把查表名单放进各库的采集线程。 */
    @EventListener(ApplicationReadyEvent.class)
    @Order(0)
    public void start() {
        dbs.values().forEach(db -> db.refreshTablesAsync("启动"));
    }

    // 解析程序通常在 12 月 31 日白天建表。提前取一次，零点后再取一次，仍保留日常三次刷新。
    @Scheduled(cron = "0 55 23 31 12 *", zone = "Asia/Shanghai")
    @Scheduled(cron = "5 0 0 1 1 *", zone = "Asia/Shanghai")
    @Scheduled(cron = "0 1,5,15 0 * * *", zone = "Asia/Shanghai")
    public void dailyRefresh() {
        dbs.values().forEach(db -> db.refreshTablesAsync("每天换表"));
    }

    /** A9 每五分钟记录 JVM 内存与各库上一周期的单条查询耗时，无查询参数，不触发 GC、不额外查库。 */
    @Scheduled(fixedDelay = 300_000, initialDelay = 60_000)
    public void performance() {
        if (dbs.isEmpty()) return;
        var memory = ManagementFactory.getMemoryMXBean();
        var heap = memory.getHeapMemoryUsage();
        var runtime = ManagementFactory.getRuntimeMXBean();
        log.info("A9 JVM startMs={} uptimeMs={} heapBytes={} committedBytes={} maxBytes={} nonHeapBytes={}",
                runtime.getStartTime(), runtime.getUptime(), heap.getUsed(), heap.getCommitted(), heap.getMax(),
                memory.getNonHeapMemoryUsage().getUsed());
        for (var db : dbs.values()) {
            db.timings.drain().forEach((name, t) ->
                    log.info("A9 SQL db={} query={} count={} errors={} avgUs={} maxUs={}", db.key(), name, t.count(),
                            t.errors(), t.totalMicros() / t.count(), t.maxMicros()));
        }
    }

    /** 库的键（xj / sg / tg）→ 库；没配或没启用时抛 IllegalArgumentException。 */
    public OracleDb get(String key) {
        OracleDb db = dbs.get(key);
        if (db == null) throw new IllegalArgumentException("没有这个库：" + key);
        return db;
    }

    public Collection<OracleDb> all() {
        return dbs.values();
    }

    /** 这个库里要展示的矿（按 application.yml 的 aqjk.mines，按 db 分）。 */
    public List<Mine> mines(String dbKey) {
        return minesByDb.getOrDefault(dbKey, List.of());
    }

    public List<OracleDb.Health> health() {
        return dbs.values().stream().map(OracleDb::health).toList();
    }

    @Override
    public void destroy() {
        dbs.values().forEach(OracleDb::close);
    }
}
