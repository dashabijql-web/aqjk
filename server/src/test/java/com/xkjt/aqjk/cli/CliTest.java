package com.xkjt.aqjk.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.auth.Passwords;
import com.xkjt.aqjk.auth.Role;
import com.xkjt.aqjk.auth.UserAccount;
import com.xkjt.aqjk.auth.UserRepo;
import com.xkjt.aqjk.local.LocalDb;

class CliTest {

    @TempDir Path dir;

    private String run(String... argv) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        String[] all = new String[argv.length + 1];
        System.arraycopy(argv, 0, all, 0, argv.length);
        all[argv.length] = "--db=" + dir.resolve("t.db");
        Cli.runForTest(new PrintStream(b, true, StandardCharsets.UTF_8), all);
        return b.toString(StandardCharsets.UTF_8);
    }

    private static String pwdOf(String out, String user) {
        Matcher m = Pattern.compile("(?m)^\\s+" + user + "\\s+(\\S+)$").matcher(out);
        assertThat(m.find()).as(out).isTrue();
        return m.group(1);
    }

    @Test
    void init_accounts建3个账号_密码只显示一次不落盘() throws Exception {
        String out = run("init-accounts", "--yes");
        String p = pwdOf(out, "xkjt");
        assertThat(p).hasSize(14);
        assertThat(Passwords.check(p, "xkjt", java.util.List.of())).isEmpty();
        try (LocalDb db = LocalDb.open(dir.resolve("t.db"))) {
            UserRepo users = new UserRepo(db);
            UserAccount x = users.find("xkjt");
            assertThat(x.role()).isEqualTo(Role.OPERATOR);
            assertThat(x.allMines()).isTrue();
            assertThat(x.allowSelfPwd()).as("通用账号不能自己改密").isFalse();
            assertThat(x.maxSessions()).isEqualTo(20);
            assertThat(x.expiresAt()).as("用户定：通用账号不自动到期").isNull();
            assertThat(Passwords.matches(p, x.passwordHash())).isTrue();
            assertThat(users.find("sysadmin").role()).isEqualTo(Role.ADMIN);
            assertThat(users.find("sec_auditor").role()).isEqualTo(Role.AUDITOR);
        }
        for (Path f : Files.list(dir).toList()) {
            String raw = new String(Files.readAllBytes(f), StandardCharsets.ISO_8859_1);
            assertThat(raw).as("明文密码不能出现在 " + f).doesNotContain(p);
        }
        assertThat(run("init-accounts", "--yes")).contains("已经有账号了");
    }

    @Test
    void 建矿上账号_改范围_重置密码_停用_审计都有() {
        run("init-accounts", "--yes");
        String out = run("user", "create", "zsl01", "--role=VIEWER", "--mines=张双楼", "--name=张双楼调度");
        assertThat(out).contains("建好了：zsl01", "矿 张双楼", "先别发给矿上");
        out = run("user", "scope", "zsl01", "--region=xj");
        assertThat(out).contains("哈密能源", "红山能源");
        assertThat(run("user", "scope", "sysadmin", "--all")).contains("管理员、审计员看不到业务数据");
        assertThat(run("user", "passwd", "zsl01")).contains("新密码", "下次登录时要先改");
        assertThat(run("user", "disable", "zsl01", "--yes")).contains("停用了");
        assertThat(run("user", "list")).contains("zsl01", "停用", "xkjt", "通用账号");
        String audit = run("audit", "20");
        assertThat(audit).contains("USER_CREATE", "USER_SCOPE", "USER_PASSWD", "USER_DISABLE",
                "（命令行 " + System.getProperty("user.name") + "@");
        assertThat(run("user", "create", "bad", "--role=BOSS", "--all")).contains("--role 只能是");
        assertThat(run("user", "create", "x2", "--role=VIEWER", "--mines=不存在的矿")).contains("没有这个矿");
    }

    @Test
    void 库文件不存在不悄悄建空库() {
        String out = run("user", "list");
        assertThat(out).contains("找不到本机数据库");
        assertThat(dir.resolve("t.db")).doesNotExist();
    }

    @Test
    void 管理员审计员不能是通用账号_通用账号重开要确认() {
        run("init-accounts", "--yes");
        assertThat(run("user", "create", "admin2", "--role=ADMIN", "--generic")).contains("不能是通用账号");
        run("user", "disable", "xkjt", "--yes");
        assertThat(run("user", "enable", "xkjt")).contains("没有交互终端");
        assertThat(run("user", "list")).contains("停用");
        assertThat(run("user", "enable", "xkjt", "--yes")).contains("启用了");
    }

    @Test
    void 审计能按事件级别账号筛() {
        run("init-accounts", "--yes");
        run("user", "create", "zsl01", "--role=VIEWER", "--mines=张双楼");
        run("user", "kick", "zsl01");
        String a = run("audit", "--event=USER_KICK");
        assertThat(a).contains("USER_KICK").doesNotContain("USER_CREATE");
        assertThat(run("audit", "--level=WARN")).contains("USER_KICK").doesNotContain("USER_CREATE");
        assertThat(run("audit", "--user=zsl01")).contains("USER_CREATE", "USER_KICK").doesNotContain("xkjt");
    }

    @Test
    void 改账号和清记住我一起做() {
        run("init-accounts", "--yes");
        run("user", "create", "zsl01", "--role=VIEWER", "--mines=张双楼");
        try (LocalDb db = LocalDb.open(dir.resolve("t.db"))) {
            new com.xkjt.aqjk.auth.RememberMeTokens(db).create("s1", "zsl01", "t1", "10.0.0.1", System.currentTimeMillis());
        }
        assertThat(run("user", "kick", "zsl01")).contains("记住我作废 1 处");
        try (LocalDb db = LocalDb.open(dir.resolve("t.db"))) {
            assertThat(new com.xkjt.aqjk.auth.RememberMeTokens(db).countUser("zsl01")).isZero();
        }
    }

    private String runIn(String stdin, String... argv) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        String[] all = new String[argv.length + 1];
        System.arraycopy(argv, 0, all, 0, argv.length);
        all[argv.length] = "--db=" + dir.resolve("t.db");
        Cli.runForTest(new PrintStream(b, true, StandardCharsets.UTF_8), stdin, all);
        return b.toString(StandardCharsets.UTF_8);
    }

    @Test
    void 指定密码_照规则查_只有通用账号能跳过规则() throws Exception {
        run("init-accounts", "--yes");
        run("user", "create", "zsl01", "--role=VIEWER", "--mines=张双楼");
        // 不跳过规则：弱密码不行，合规的可以（个人账号下次登录照样要自己改）
        assertThat(runIn("xkjt\n", "user", "passwd", "xkjt", "--set", "--stdin")).contains("密码不合要求");
        assertThat(runIn("Zt7%pLm4@Qw9\n", "user", "passwd", "zsl01", "--set", "--stdin")).contains("密码改好了", "下次登录时要先改");
        // --weak：个人账号、管理员不许
        assertThat(runIn("xkjt\n", "user", "passwd", "zsl01", "--set", "--stdin", "--weak", "--yes")).contains("只有通用账号");
        assertThat(runIn("xkjt\n", "user", "passwd", "sysadmin", "--set", "--stdin", "--weak", "--yes")).contains("只有通用账号");
        // 通用账号可以（用户 12-10 定），记高危审计；空的、带控制字符的照样不行
        assertThat(runIn("\n", "user", "passwd", "xkjt", "--set", "--stdin", "--weak", "--yes")).contains("不能是空的");
        assertThat(runIn("xkjt\n", "user", "passwd", "xkjt", "--set", "--stdin", "--weak")).contains("没有交互终端");
        String out = runIn("xkjt\r\n", "user", "passwd", "xkjt", "--set", "--stdin", "--weak", "--yes");
        assertThat(out).contains("密码改好了：xkjt", "没查密码规则").doesNotContain("新密码（只显示这一次）");
        try (LocalDb db = LocalDb.open(dir.resolve("t.db"))) {
            UserAccount x = new UserRepo(db).find("xkjt");
            assertThat(Passwords.matches("xkjt", x.passwordHash())).isTrue();
            assertThat(x.mustChangePwd()).as("通用账号不用改").isFalse();
        }
        assertThat(run("audit", "--level=HIGH")).contains("USER_PASSWD", "跳过了密码规则");
    }
}
