package com.xkjt.aqjk.oracle;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.xkjt.aqjk.config.DbSettings.Conn;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;

/**
 * 一个 Oracle 库（新疆库 / 陕甘库 / 托管库）的只读取数入口（A2）。三个库各一个，互不影响：一个库连不上、查得慢，
 * 只影响它自己的连接池、采集线程和状态。
 *
 * <ul>
 * <li><b>只读</b>：每借一次连接先 {@code SET TRANSACTION READ ONLY}，用完 rollback。新驱动的 {@code setReadOnly(true)}
 *     不会真的挡住写（只是个标记），而这几个库的账号权限很大，所以显式开只读事务；SQL 本身再由 {@link SqlGuard} 挡一道。</li>
 * <li><b>限时</b>：每条查询按 {@link QueryKind} 设 {@code setQueryTimeout}（实时 3 秒、增量 8 秒、历史 15 秒，到点驱动向库发 cancel）；
 *     驱动层再设 20 秒网络读超时兜底（cancel 没送到时这个连接直接断开、换新的）。</li>
 * <li><b>采集串行</b>：{@link #collector()} 是这个库专用的一个线程，定时采集都放这里排队，同一时刻每库最多一条采集 SQL。</li>
 * <li><b>在线查询限流</b>：{@link #online} 每库同时最多 3 条，排队超过 3 秒拒绝（{@link DbException.Kind#BUSY}）。</li>
 * <li><b>表名白名单</b>：{@link #tables()}，见 {@link TableCatalog}。</li>
 * </ul>
 */
public final class OracleDb implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(OracleDb.class);

    /** 查询回调：拿到只读连接，查完返回结果。 */
    @FunctionalInterface
    public interface Work<T> {
        T run(ReadSession s) throws SQLException;
    }

    /** 这个库此刻的状态（A5 用来判断"连接中断"；页面、日志也看这个）。 */
    public record Health(String key, String name, Instant lastOk, Instant lastFail, String lastError, int failsInRow,
            Instant tablesLoadedAt, int tableCount, List<String> tablesMissingNow, int activeConnections, int idleConnections,
            int onlineWaiting) {}

    private final String key;
    private final String name;
    private final DataSource ds;
    private final OracleProperties p;
    private final TableCatalog tables;
    private final Semaphore online;
    private final ScheduledExecutorService collector;
    private final AtomicBoolean retryPending = new AtomicBoolean();

    private final Object healthLock = new Object();
    private Instant lastOk;
    private Instant lastFail;
    private String lastError;
    private int failsInRow;

    /** 正式用：按连接配置建连接池。建池时不连库（库连不上服务也照样起来），连接在后台慢慢补上。 */
    public OracleDb(Conn conn, OracleProperties p) {
        this(conn.key(), conn.name(), conn.schema(), new HikariDataSource(hikari(conn, p)), p);
    }

    /** 测试用：自己给连接来源。 */
    OracleDb(String key, String name, String schema, DataSource ds, OracleProperties p) {
        this.key = key;
        this.name = name;
        this.ds = ds;
        this.p = p;
        this.tables = new TableCatalog(key, schema);
        this.online = new Semaphore(p.onlineConcurrency(), true);
        this.collector = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "collect-" + key);
            t.setDaemon(true);
            return t;
        });
    }

    static HikariConfig hikari(Conn conn, OracleProperties p) {
        HikariConfig c = new HikariConfig();
        c.setPoolName("oracle-" + conn.key());
        c.setDriverClassName("oracle.jdbc.OracleDriver");
        c.setJdbcUrl(conn.url());
        c.setUsername(conn.username());
        c.setPassword(conn.password());
        c.setMinimumIdle(p.poolMin());
        c.setMaximumPoolSize(p.poolMax());
        c.setConnectionTimeout(p.connectTimeout().toMillis());
        c.setValidationTimeout(Math.min(3000, p.connectTimeout().toMillis() - 250));
        // 库连不上也照样启动：A5 要求一个库断了其余两个照常，服务本身更不能因为一个库起不来
        c.setInitializationFailTimeout(-1);
        // 只读事务要在关了自动提交时才撑得住整个回调；setReadOnly 只是个标记，真正挡写的是 SET TRANSACTION READ ONLY
        c.setAutoCommit(false);
        c.setReadOnly(true);
        // 连接空着时每 2 分钟探一下（中间有防火墙会悄悄掐掉长连接），30 分钟换新
        c.setKeepaliveTime(Duration.ofMinutes(2).toMillis());
        c.setIdleTimeout(Duration.ofMinutes(10).toMillis());
        c.setMaxLifetime(Duration.ofMinutes(30).toMillis());
        // ojdbc 19.x 的连接属性（名字从驱动的 OracleConnection 常量核对过）
        c.addDataSourceProperty("oracle.net.CONNECT_TIMEOUT", String.valueOf(p.connectTimeout().toMillis()));
        c.addDataSourceProperty("oracle.jdbc.ReadTimeout", String.valueOf(p.socketReadTimeout().toMillis()));
        c.addDataSourceProperty("defaultRowPrefetch", String.valueOf(p.fetchSize()));
        c.addDataSourceProperty("oracle.jdbc.defaultConnectionValidation", "SOCKET");
        // 库上 v$session 里能看出是谁连的
        c.addDataSourceProperty("v$session.program", "aqjk-api");
        return c;
    }

    public String key() {
        return key;
    }

    public String name() {
        return name;
    }

    /** 这一档查询的单条限时（秒），给 {@link ReadSession#withTimeout} 用。 */
    public int timeoutSeconds(QueryKind kind) {
        return (int) Math.max(1, p.timeoutOf(kind).toSeconds());
    }

    public TableCatalog tables() {
        return tables;
    }

    /** 这个库专用的采集线程（定时采集一律放这里，串行）。要定时跑就用 {@link #scheduleCollect}，别直接往里放会抛异常的任务。 */
    public ScheduledExecutorService collector() {
        return collector;
    }

    /**
     * 在采集线程上定时跑：上一轮跑完隔 delay 再跑下一轮。任务抛的异常在这里接住、记日志——
     * 不接的话 ScheduledExecutorService 会悄悄停掉以后所有轮次。
     */
    public void scheduleCollect(String label, Duration initialDelay, Duration delay, Runnable task) {
        collector.scheduleWithFixedDelay(() -> {
            try {
                task.run();
            } catch (DbException e) {
                log.warn("{} 采集「{}」失败：{}", name, label, e.getMessage());
            } catch (RuntimeException e) {
                log.error("{} 采集「{}」出错", name, label, e);
            }
        }, initialDelay.toMillis(), delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * 借一个只读连接查一次：开只读事务 → 跑回调 → rollback → 还连接。出错统一成 {@link DbException}、记进状态。
     *
     * @param label 写日志用的名字（"实时表""表名单"……），慢查询日志、出错日志里看得到
     */
    public <T> T read(QueryKind kind, String label, Work<T> work) {
        long t0 = System.nanoTime();
        int timeout = (int) Math.max(1, p.timeoutOf(kind).toSeconds());
        try (Connection c = ds.getConnection()) {
            try {
                try (Statement st = c.createStatement()) {
                    st.setQueryTimeout(timeout);
                    st.execute("SET TRANSACTION READ ONLY");
                }
                T r = work.run(new ReadSession(key, c, timeout, p.fetchSize(), p.maxRows()));
                ok();
                return r;
            } finally {
                rollbackQuietly(c);
            }
        } catch (SQLException e) {
            DbException de = translate(e, label);
            fail(de);
            throw de;
        } catch (DbException e) {
            fail(e);
            throw e;
        } finally {
            long ms = (System.nanoTime() - t0) / 1_000_000;
            if (ms >= p.slowQuery().toMillis()) log.warn("{} 慢查询「{}」{} 毫秒", name, label, ms);
            else if (log.isDebugEnabled()) log.debug("{} 查询「{}」{} 毫秒", name, label, ms);
        }
    }

    /** 在线历史查询（页面上点出来的）：每库同时最多 onlineConcurrency 条，排队超过 onlineQueueWait 就拒绝。 */
    public <T> T online(String label, Work<T> work) {
        boolean got;
        try {
            got = online.tryAcquire(p.onlineQueueWait().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DbException(key, DbException.Kind.BUSY, name + "：查询被打断");
        }
        if (!got) throw new DbException(key, DbException.Kind.BUSY, name + "查询的人太多，请稍后再试");
        try {
            return read(QueryKind.HISTORY, label, work);
        } finally {
            online.release();
        }
    }

    /** 在采集线程上重新查表名单（启动、每天 00:01/05/15、ORA-00942 时）。 */
    public void refreshTablesAsync(String why) {
        collector.execute(() -> refreshTables(why));
    }

    /** 当场查表名单（采集线程、测试里调）。失败而名单还没载入过时，过 tablesRetry 再试。 */
    void refreshTables(String why) {
        try {
            List<String> raw = read(QueryKind.INCREMENTAL, "表名单",
                    s -> s.list(TableCatalog.LIST_SQL, rs -> rs.getString(1), tables.schema()));
            int n = tables.replace(raw, Instant.now());
            log.info("{} 表名单已载入（{}）：{} 张", name, why, n);
            if (!tables.missingNow().isEmpty())
                log.error("{} 看不到这些表：{}（解析程序没建表，或者只读账号没授权；每年 12-31 解析程序建好下一年的日表后要给只读账号补授权）",
                        name, tables.missingNow());
        } catch (DbException e) {
            log.warn("{} 表名单载入失败（{}）：{}", name, why, e.getMessage());
            if (!tables.loaded() && retryPending.compareAndSet(false, true)) {
                collector.schedule(() -> {
                    retryPending.set(false);
                    refreshTables("重试");
                }, p.tablesRetry().toMillis(), TimeUnit.MILLISECONDS);
            }
        }
    }

    public Health health() {
        int active = -1, idle = -1;
        if (ds instanceof HikariDataSource h) {
            HikariPoolMXBean mx = h.getHikariPoolMXBean();
            if (mx != null) {
                active = mx.getActiveConnections();
                idle = mx.getIdleConnections();
            }
        }
        synchronized (healthLock) {
            return new Health(key, name, lastOk, lastFail, lastError, failsInRow, tables.loadedAt(), tables.size(),
                    tables.missingNow(), active, idle, online.getQueueLength());
        }
    }

    private DbException translate(SQLException e, String label) {
        String msg = name + "「" + label + "」：" + oneLine(e);
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException s && s.getErrorCode() == 942) {
                if (tables.claimForcedRefresh(Instant.now(), p.missingTableCooldown())) refreshTablesAsync("ORA-00942");
                return new DbException(key, DbException.Kind.MISSING_TABLE, msg, e);
            }
        }
        if (e instanceof SQLTimeoutException || e.getErrorCode() == 1013)
            return new DbException(key, DbException.Kind.TIMEOUT, msg, e);
        String state = e.getSQLState();
        if (e instanceof SQLTransientConnectionException || (state != null && state.startsWith("08")) || e.getErrorCode() == 17002)
            return new DbException(key, DbException.Kind.UNAVAILABLE, msg, e);
        return new DbException(key, DbException.Kind.SQL, msg, e);
    }

    private static String oneLine(SQLException e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return m.replaceAll("\\s+", " ").trim();
    }

    private void ok() {
        synchronized (healthLock) {
            lastOk = Instant.now();
            failsInRow = 0;
        }
    }

    private void fail(DbException e) {
        if (e.kind() == DbException.Kind.BUSY) return; // 排队满了不是库的毛病
        synchronized (healthLock) {
            lastFail = Instant.now();
            lastError = e.getMessage();
            failsInRow++;
        }
    }

    private static void rollbackQuietly(Connection c) {
        try {
            c.rollback();
        } catch (SQLException ignore) {
            // 连接已经断了：Hikari 会把它扔掉
        }
    }

    @Override
    public void close() {
        collector.shutdownNow();
        if (ds instanceof AutoCloseable a) {
            try {
                a.close();
            } catch (Exception e) {
                log.warn("{} 连接池关闭出错", name, e);
            }
        }
    }
}
