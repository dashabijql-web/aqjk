package com.xkjt.aqjk.local;

import static org.assertj.core.api.Assertions.assertThat;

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
            assertThat(jobs.archiveAudit(now)).isEqualTo(1);
            List<String> left = db.jdbc().queryForList("SELECT username FROM sys_audit_log", String.class);
            assertThat(left).containsExactly("recent");
            Path arch;
            try (var files = Files.list(dir.resolve("audit-archive"))) {
                arch = files.findFirst().orElseThrow();
            }
            try (InputStream in = new GZIPInputStream(Files.newInputStream(arch))) {
                String csv = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                assertThat(csv).contains("old", "\"很久以前, 带逗号\"", "时间,事件");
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
}
