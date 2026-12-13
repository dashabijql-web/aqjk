package com.xkjt.aqjk.local;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.AuditLog;
import com.xkjt.aqjk.auth.AuditLog.Level;
import com.xkjt.aqjk.auth.AuthProperties;
import com.xkjt.aqjk.auth.LoginGuard;
import com.xkjt.aqjk.auth.RememberMeTokens;

/**
 * 每天凌晨 3:10 做一遍（第八轮第 5 题）：
 * <ol>
 * <li>审计满 180 天的先归档成压缩 CSV（{@code data/audit-archive/audit-到哪天.csv.gz}，至少留 1 年，文件不自动删），再从库里清掉。
 *     先写临时文件、写完改名，再设成只读；CSV 里 = + - @ 开头的格子前面加 '，免得在 Excel 里当公式执行（第十轮 7-3）</li>
 * <li>本机 SQLite 整库备份（{@code data/backup/aqjk-日期.db}，留 backupKeepDays 天）</li>
 * <li>清 2 天前的登录尝试、过期的锁、过期的记住我令牌</li>
 * </ol>
 * 出错不影响服务：记日志，归档、备份失败再记一条高危审计（命令行 audit --level=HIGH 能看到）。
 */
@Component
public class DailyJobs {

    private static final Logger log = LoggerFactory.getLogger(DailyJobs.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final int AUDIT_KEEP_DAYS = 180; // 和 sys_audit_log 的删除触发器一致

    private final LocalDb db;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final LoginGuard guard;
    private final RememberMeTokens tokens;
    private final AuthProperties props;

    public DailyJobs(LocalDb db, AuditLog audit, LoginGuard guard, RememberMeTokens tokens, AuthProperties props) {
        this.db = db;
        this.jdbc = db.jdbc();
        this.audit = audit;
        this.guard = guard;
        this.tokens = tokens;
        this.props = props;
    }

    @Scheduled(cron = "0 10 3 * * *", zone = "Asia/Shanghai")
    public void run() {
        long now = System.currentTimeMillis();
        try {
            int n = archiveAudit(now);
            if (n > 0) audit.log("AUDIT_ARCHIVED", Level.INFO, null, null, null, "满 " + AUDIT_KEEP_DAYS + " 天的审计归档并清理 " + n + " 条", "SYSTEM");
        } catch (Exception e) {
            log.error("审计归档失败", e);
            audit.log("AUDIT_ARCHIVE_FAIL", Level.HIGH, null, null, null, "审计归档失败：" + e, "SYSTEM");
        }
        try {
            backup(LocalDate.now(ZONE));
        } catch (Exception e) {
            log.error("本机数据库备份失败", e);
            audit.log("DB_BACKUP_FAIL", Level.HIGH, null, null, null, "本机数据库备份失败：" + e, "SYSTEM");
        }
        try {
            int a = guard.prune(now);
            int b = tokens.prune(now, props.rememberMeDays() * 86_400_000L);
            log.info("每日清理：登录记录 / 锁 {} 条，过期记住我 {} 条", a, b);
        } catch (Exception e) {
            log.error("每日清理失败", e);
            audit.log("DAILY_PRUNE_FAIL", Level.WARN, null, null, null, "每日清理失败：" + e, "SYSTEM");
        }
    }

    private Path dataDir() {
        return db.file().getParent();
    }

    /** 满 180 天的审计写进压缩 CSV 再删。返回条数。 */
    int archiveAudit(long now) throws IOException {
        long cutoff = now - AUDIT_KEEP_DAYS * 86_400_000L - 60_000; // 多留 1 分钟，免得和触发器的"现在"差几毫秒
        List<String[]> rows = jdbc.query(
                "SELECT id, at, event, level, username, ip, uri, detail, actor FROM sys_audit_log WHERE at < ? ORDER BY id",
                (rs, i) -> new String[] { rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9) }, cutoff);
        if (rows.isEmpty()) return 0;
        Path dir = Files.createDirectories(dataDir().resolve("audit-archive"));
        String day = DateTimeFormatter.BASIC_ISO_DATE.format(Instant.ofEpochMilli(cutoff).atZone(ZONE));
        Path f = dir.resolve("audit-" + day + "-" + System.currentTimeMillis() % 100000 + ".csv.gz");
        Path tmp = dir.resolve(f.getFileName() + ".tmp");
        DateTimeFormatter t = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZONE);
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(tmp)), StandardCharsets.UTF_8))) {
            w.write('﻿'); // Excel 打开不乱码
            w.write("id,时间,事件,级别,账号,IP,地址,说明,来源\n");
            for (String[] r : rows) {
                r[1] = t.format(Instant.ofEpochMilli(Long.parseLong(r[1])));
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < r.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(csv(r[i]));
                }
                w.write(sb.append('\n').toString());
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        // 写完整了再改名（写到一半崩了不会留下一个坏的 .csv.gz），改完设只读；文件没落好就不删库里的
        Files.move(tmp, f, StandardCopyOption.ATOMIC_MOVE);
        if (!f.toFile().setReadOnly()) log.warn("审计归档文件设不成只读：{}", f);
        long maxId = Long.parseLong(rows.get(rows.size() - 1)[0]);
        return jdbc.update("DELETE FROM sys_audit_log WHERE at < ? AND id <= ?", cutoff, maxId);
    }

    static String csv(String s) {
        if (s == null || s.isEmpty()) return "";
        // Excel 把 = + - @ 开头（含开头是制表、回车的）当公式：前面加个单引号，显示成文字
        char c = s.charAt(0);
        if (c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r') s = "'" + s;
        return s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    /**
     * 整库备份（VACUUM INTO：一致的快照，备份时服务照常读写），删掉超过保留天数的旧备份。
     * 先写临时文件再原子改名，确保同日重跑失败时保留原有完整副本，并记录备份耗时与体积（3.12e）。
     */
    Path backup(LocalDate day) throws IOException {
        long t0 = System.nanoTime();
        Path dir = Files.createDirectories(dataDir().resolve("backup"));
        Path f = dir.resolve("aqjk-" + DateTimeFormatter.BASIC_ISO_DATE.format(day) + ".db");
        Path tmp = dir.resolve(f.getFileName() + ".tmp");
        Files.deleteIfExists(tmp);
        try {
            jdbc.execute("VACUUM INTO '" + tmp.toAbsolutePath().toString().replace('\\', '/').replace("'", "''") + "'");
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        LocalDate oldest = day.minusDays(props.backupKeepDays());
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "aqjk-*.db")) {
            for (Path p : ds) {
                String d = p.getFileName().toString().replaceAll("\\D", "");
                if (d.length() == 8 && LocalDate.parse(d, DateTimeFormatter.BASIC_ISO_DATE).isBefore(oldest)) Files.deleteIfExists(p);
            }
        }
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        long sizeKb = Math.max(1, Files.size(f) / 1024L);
        log.info("本机数据库已备份：{}（{} KB，耗时 {} 毫秒）", f, sizeKb, elapsedMs);
        return f;
    }
}
