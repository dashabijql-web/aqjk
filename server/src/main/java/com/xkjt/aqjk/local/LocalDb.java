package com.xkjt.aqjk.local;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * 本机 SQLite（账号、记住我令牌、登录记录、审计；以后的简报、异常记录也放这里）。
 * 服务和命令行（{@code java -jar aqjk.jar user ...}）都用这一个类打开，设置和表结构一样。
 *
 * <p>只开 <b>一个连接</b>：写入天然排队，不会出 SQLITE_BUSY（第八轮评审第 8 题"SQLite 写锁"）；
 * 量很小（登录、记住我续签、10 秒一次的账号状态检查），一个连接够用。另一个进程（命令行）同时写时，
 * 靠 busy_timeout 等 5 秒。注意：一个连接时不能在一条查询的回调里再查库（会等自己），要分两步。
 */
public final class LocalDb implements AutoCloseable {

    private final HikariDataSource ds;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Path file;

    private LocalDb(Path file) {
        this.file = file.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.file.getParent());
        } catch (IOException e) {
            throw new UncheckedIOException("建不了本机数据目录：" + this.file.getParent(), e);
        }
        HikariConfig c = new HikariConfig();
        c.setPoolName("local-sqlite");
        c.setDriverClassName("org.sqlite.JDBC");
        c.setJdbcUrl("jdbc:sqlite:" + this.file);
        c.setMaximumPoolSize(1);
        c.setMinimumIdle(1);
        c.setConnectionTimeout(10_000);
        // sqlite-jdbc 认这些连接属性，每个新连接都设上
        c.addDataSourceProperty("foreign_keys", "true");
        c.addDataSourceProperty("journal_mode", "WAL");
        c.addDataSourceProperty("synchronous", "NORMAL");
        c.addDataSourceProperty("busy_timeout", "5000");
        this.ds = new HikariDataSource(c);
        this.jdbc = new JdbcTemplate(ds);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        LocalSchema.apply(jdbc, tx);
    }

    /** 打开（没有就建）并把表结构升到最新。 */
    public static LocalDb open(Path file) {
        return new LocalDb(file);
    }

    public DataSource dataSource() { return ds; }

    public JdbcTemplate jdbc() { return jdbc; }

    /** 几条写入要么都成、要么都不成时用。 */
    public TransactionTemplate tx() { return tx; }

    public Path file() { return file; }

    @Override
    public void close() {
        ds.close();
    }
}
