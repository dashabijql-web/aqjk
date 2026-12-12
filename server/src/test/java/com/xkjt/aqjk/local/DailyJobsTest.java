package com.xkjt.aqjk.local;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.auth.AuditLog;
import com.xkjt.aqjk.auth.AuthProperties;
import com.xkjt.aqjk.auth.LoginGuard;
import com.xkjt.aqjk.auth.RememberMeTokens;

class DailyJobsTest {

    @TempDir Path dir;

    @Test
    void 审计满180天先归档再清_备份留30天() throws Exception {
        AuthProperties p = new AuthProperties("x", Duration.ofMinutes(30), 7, 15, 5, 15, 20, 90, 3, 10, 300, false, 30);
        try (LocalDb db = LocalDb.open(dir.resolve("aqjk.db"))) {
            AuditLog audit = new AuditLog(db);
            DailyJobs jobs = new DailyJobs(db, audit, new LoginGuard(db, audit, p), new RememberMeTokens(db), p);
            long now = System.currentTimeMillis();
            db.jdbc().update("INSERT INTO sys_audit_log (at, event, username, detail) VALUES (?, 'LOGIN_OK', 'old', '很久以前, 带逗号')", now - 200L * 86_400_000L);
            db.jdbc().update("INSERT INTO sys_audit_log (at, event, username) VALUES (?, 'LOGIN_OK', 'recent')", now - 10L * 86_400_000L);
            db.jdbc().update("INSERT INTO sys_audit_log (at, event, username, detail) VALUES (?, 'LOGIN_FAIL', '=cmd|calc', '@SUM(1)')", now - 200L * 86_400_000L);
            assertThat(jobs.archiveAudit(now)).isEqualTo(2);
            List<String> left = db.jdbc().queryForList("SELECT username FROM sys_audit_log", String.class);
            assertThat(left).containsExactly("recent");
            Path arch;
            try (var files = Files.list(dir.resolve("audit-archive"))) {
                List<Path> all = files.toList();
                assertThat(all).as("没留下临时文件").hasSize(1).allMatch(x -> x.toString().endsWith(".csv.gz"));
                arch = all.get(0);
            }
            assertThat(Files.isWritable(arch)).as("归档设成只读").isFalse();
            try (InputStream in = new GZIPInputStream(Files.newInputStream(arch))) {
                String csv = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                assertThat(csv).contains("old", "\"很久以前, 带逗号\"", "时间,事件", "'=cmd|calc", "'@SUM(1)");
            }
            Files.createDirectories(dir.resolve("backup"));
            Files.writeString(dir.resolve("backup/aqjk-20250101.db"), "旧备份");
            Path b = jobs.backup(LocalDate.of(2026, 12, 10));
            assertThat(b).exists();
            assertThat(dir.resolve("backup/aqjk-20250101.db")).doesNotExist();
            try (LocalDb copy = LocalDb.open(b)) {
                assertThat(copy.jdbc().queryForObject("SELECT COUNT(*) FROM sys_audit_log", Integer.class)).isEqualTo(1);
            }
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void 每日任务记录耗时_同日重跑失败保留原备份(CapturedOutput output) throws Exception {
        AuthProperties p = new AuthProperties("x", Duration.ofMinutes(30), 7, 15, 5, 15, 20, 90, 3, 10, 300, false, 30);
        try (LocalDb db = LocalDb.open(dir.resolve("aqjk.db"))) {
            AuditLog audit = new AuditLog(db);
            var jobs = new DailyJobs(db, audit, new LoginGuard(db, audit, p), new RememberMeTokens(db), p);
            jobs.run();
            assertThat(output.getAll()).containsPattern("本机数据库已备份 file=aqjk-[0-9]{8}[.]db bytes=[1-9][0-9]* elapsedMs=[0-9]+");
            LocalDate day = LocalDate.of(2026, 12, 10);
            Path copy = jobs.backup(day);
            db.jdbc().execute("CREATE TABLE backup_probe(id INTEGER)");
            jobs.backup(day);
            byte[] before = Files.readAllBytes(copy);
            db.tx().executeWithoutResult(tx -> assertThatThrownBy(() -> jobs.backup(day))
                    .hasMessageContaining("VACUUM"));
            assertThat(Files.readAllBytes(copy)).isEqualTo(before);
            try (var files = Files.list(copy.getParent())) {
                assertThat(files).noneMatch(f -> f.toString().endsWith(".partial"));
            }
            try (var restored = LocalDb.open(copy)) {
                assertThat(restored.jdbc().queryForObject("PRAGMA integrity_check",String.class)).isEqualTo("ok");
                assertThat(restored.jdbc().queryForObject("SELECT count(*) FROM backup_probe",Integer.class)).isZero();
            }
        }
    }

    @Test
    void CSV转义() {
        assertThat(DailyJobs.csv("=1+1")).isEqualTo("'=1+1");
        assertThat(DailyJobs.csv("-2")).isEqualTo("'-2");
        assertThat(DailyJobs.csv("a\rb")).isEqualTo("\"a\rb\"");
        assertThat(DailyJobs.csv("普通")).isEqualTo("普通");
        assertThat(DailyJobs.csv(null)).isEmpty();
    }
}
