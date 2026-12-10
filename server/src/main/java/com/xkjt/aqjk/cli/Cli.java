package com.xkjt.aqjk.cli;

import java.io.Console;
import java.io.FileOutputStream;
import java.io.FileDescriptor;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.config.YamlMapFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import com.xkjt.aqjk.auth.AuditLog;
import com.xkjt.aqjk.auth.LoginGuard;
import com.xkjt.aqjk.auth.Passwords;
import com.xkjt.aqjk.auth.RememberMeTokens;
import com.xkjt.aqjk.auth.Role;
import com.xkjt.aqjk.auth.UserAccount;
import com.xkjt.aqjk.auth.UserRepo;
import com.xkjt.aqjk.auth.AuditLog.Level;
import com.xkjt.aqjk.auth.AuthProperties;
import com.xkjt.aqjk.local.LocalDb;

/**
 * 服务器本机的账号管理命令（第八轮第 6 题：第二阶段不做网页上的账号管理）。在服务目录里运行，直接改本机 SQLite，
 * 服务开着也能用（改密、停用、踢下线、改范围，服务里已登录的会话 10 秒内失效）。每个改动都记审计（actor = CLI_LOCAL）。
 * 随机密码只在终端显示这一次，不写进任何文件。
 *
 * <pre>
 *   java -jar aqjk.jar init-accounts            第一次部署后建 3 个账号（已有账号就拒绝）
 *   java -jar aqjk.jar user list
 *   java -jar aqjk.jar user create 账号 --role=VIEWER|OPERATOR [--all | --mines=编码,编码 | --region=xj,sg,xz,tg]
 *                                       [--name=显示名] [--dept=部门] [--max-sessions=N] [--generic]
 *   java -jar aqjk.jar user scope 账号 (--all | --mines=... | --region=...)
 *   java -jar aqjk.jar user passwd 账号         重置成随机密码（个人账号下次登录要自己改）
 *   java -jar aqjk.jar user unlock 账号         解除输错锁定
 *   java -jar aqjk.jar user disable|enable 账号
 *   java -jar aqjk.jar user kick 账号           踢下线（所有电脑，含记住我）
 *   java -jar aqjk.jar audit [条数]             最近的审计（默认 50 条）
 * </pre>
 * 选项：{@code --db=文件} 指定 SQLite（默认读 config/application.yml 的 aqjk.auth.db-file，没有就 data/aqjk.db）；
 * {@code --utf8} 用 UTF-8 输出（从 ssh 远程运行、中文乱码时加）；{@code --yes} 不问直接做。
 */
public final class Cli {

    private static final Set<String> COMMANDS = Set.of("init-accounts", "user", "audit", "help");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));
    private static final String ACTOR = "CLI_LOCAL";

    private PrintStream out = System.out;
    private final Map<String, String> opts = new LinkedHashMap<>();
    private final List<String> args = new ArrayList<>();

    /** 第一个参数是这几个命令之一时，main 交给命令行处理，不起服务。 */
    public static boolean handles(String[] argv) {
        return argv.length > 0 && COMMANDS.contains(argv[0]);
    }

    public static int run(String[] argv) {
        // 命令行不起 Spring，日志用 logback 默认设置（INFO 全打到终端）：只留 WARN 以上，免得连接池的日志混在输出里
        if (org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) instanceof ch.qos.logback.classic.Logger root)
            root.setLevel(ch.qos.logback.classic.Level.WARN);
        return new Cli().exec(argv);
    }

    int exec(String[] argv) {
        for (String a : argv) {
            if (a.startsWith("--")) {
                int eq = a.indexOf('=');
                opts.put(eq < 0 ? a.substring(2) : a.substring(2, eq), eq < 0 ? "" : a.substring(eq + 1));
            } else {
                args.add(a);
            }
        }
        if (opts.containsKey("utf8")) out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        String cmd = args.isEmpty() ? "help" : args.get(0);
        if (cmd.equals("help")) {
            help();
            return 0;
        }
        Config cfg = Config.load();
        Path dbFile = Path.of(opts.getOrDefault("db", cfg.dbFile));
        try (LocalDb db = LocalDb.open(dbFile)) {
            out.println("本机数据库：" + db.file());
            Ctx c = new Ctx(db, cfg);
            return switch (cmd) {
                case "init-accounts" -> initAccounts(c);
                case "user" -> user(c);
                case "audit" -> audit(c);
                default -> { help(); yield 2; }
            };
        } catch (IllegalArgumentException | IllegalStateException e) {
            out.println("没做：" + e.getMessage());
            return 2;
        }
    }

    /** 这次命令用到的东西。 */
    private static final class Ctx {
        final LocalDb db;
        final Config cfg;
        final UserRepo users;
        final AuditLog audit;
        final RememberMeTokens tokens;
        final AuthProperties props = defaults();

        Ctx(LocalDb db, Config cfg) {
            this.db = db;
            this.cfg = cfg;
            this.users = new UserRepo(db);
            this.audit = new AuditLog(db);
            this.tokens = new RememberMeTokens(db);
        }

        LoginGuard guard() {
            return new LoginGuard(db, audit, props);
        }
    }

    private static AuthProperties defaults() {
        return new AuthProperties("data/aqjk.db", java.time.Duration.ofMinutes(30), 7, 15, 5, 15, 20, 90, 3, 10, 300, false, 30);
    }

    // ---------- init-accounts ----------

    private int initAccounts(Ctx c) {
        if (c.users.count() > 0) {
            out.println("已经有账号了（" + c.users.count() + " 个），init-accounts 只能在第一次部署时用。要加账号用 user create。");
            return 2;
        }
        out.println("将建 3 个账号：");
        out.println("  sysadmin     管理员（管账号；看不到业务数据和审计；网页上暂不能登录，只用这个命令行）");
        out.println("  sec_auditor  审计员（只看审计；看不到业务数据；网页上暂不能登录）");
        out.println("  xkjt         通用账号（调度：全部矿、能导出、不能管账号；不能自己改密码；最多 20 处同时登录；正式上线双轨 7 天后停用）");
        if (!confirm("确认建这 3 个账号？")) return 1;
        long now = System.currentTimeMillis();
        String pAdmin = Passwords.random(14, "sysadmin"), pAudit = Passwords.random(14, "sec_auditor"), pXkjt = Passwords.random(14, "xkjt");
        c.db.tx().executeWithoutResult(s -> {
            c.users.create(new UserRepo.NewUser("sysadmin", "系统管理员", "", Passwords.hash(pAdmin), Role.ADMIN, false, List.of(),
                    1, true, false, "init-accounts 建"), ACTOR, now);
            c.users.create(new UserRepo.NewUser("sec_auditor", "安全审计员", "", Passwords.hash(pAudit), Role.AUDITOR, false, List.of(),
                    1, true, false, "init-accounts 建"), ACTOR, now);
            c.users.create(new UserRepo.NewUser("xkjt", "集团通用账号", "", Passwords.hash(pXkjt), Role.OPERATOR, true, List.of(),
                    20, false, false, "演示期通用账号；正式上线给实名个人账号，双轨 7 天后停用"), ACTOR, now);
        });
        c.audit.log("USER_CREATE", Level.INFO, "sysadmin", null, null, "init-accounts：ADMIN", ACTOR);
        c.audit.log("USER_CREATE", Level.INFO, "sec_auditor", null, null, "init-accounts：AUDITOR", ACTOR);
        c.audit.log("USER_CREATE", Level.INFO, "xkjt", null, null, "init-accounts：OPERATOR，全部矿，通用账号", ACTOR);
        out.println();
        out.println("建好了。密码只显示这一次，请当场抄下、分渠道交给使用的人（账号和密码别放在同一条消息里）：");
        out.println("  sysadmin     " + pAdmin);
        out.println("  sec_auditor  " + pAudit);
        out.println("  xkjt         " + pXkjt);
        return 0;
    }

    // ---------- user ----------

    private int user(Ctx c) {
        String sub = args.size() > 1 ? args.get(1) : "list";
        if (sub.equals("list")) return list(c);
        if (args.size() < 3) throw new IllegalArgumentException("要写账号名：user " + sub + " 账号");
        String name = UserRepo.normalize(args.get(2));
        long now = System.currentTimeMillis();
        if (sub.equals("create")) return create(c, name, now);
        UserAccount a = c.users.find(name);
        if (a == null) throw new IllegalArgumentException("没有这个账号：" + name);
        switch (sub) {
            case "scope" -> {
                Scope sc = scope(c, true);
                if (!a.role().business()) throw new IllegalArgumentException("管理员、审计员看不到业务数据，不能给矿");
                c.users.setScope(a.id(), sc.all, sc.mines, now);
                int n = c.tokens.deleteUser(name);
                c.audit.log("USER_SCOPE", Level.INFO, name, null, null, sc.describe(c.cfg) + "（作废记住我 " + n + " 处）", ACTOR);
                out.println("改好了：" + name + " 现在能看 " + sc.describe(c.cfg) + "。已登录的 10 秒内要重新登录。");
                warnMines(sc);
            }
            case "passwd" -> {
                String p = Passwords.random(14, name);
                boolean must = a.allowSelfPwd() && a.role().business();
                c.users.setPassword(a.id(), Passwords.hash(p), must, c.props.passwordHistory(), now);
                int n = c.tokens.deleteUser(name);
                c.guard().unlock(name);
                c.audit.log("USER_PASSWD", Level.INFO, name, null, null, "管理员重置密码" + (must ? "（下次登录要自己改）" : "") + "，作废记住我 " + n + " 处", ACTOR);
                out.println("新密码（只显示这一次）：" + p);
                if (must) out.println("这是个人账号，下次登录时要先改成自己的密码。");
                out.println("已登录的会话 10 秒内要重新登录" + (n > 0 ? "，记住我作废 " + n + " 处" : "") + "。");
            }
            case "unlock" -> {
                int n = c.guard().unlock(name);
                c.audit.log("USER_UNLOCK", Level.INFO, name, null, null, "解除锁定（清了 " + n + " 条）", ACTOR);
                out.println(n > 0 ? "解锁了：" + name : name + " 本来就没锁");
            }
            case "disable" -> {
                if (!confirm("停用 " + name + "？停用后所有电脑上的登录 10 秒内失效、记住我作废。")) return 1;
                c.users.setEnabled(a.id(), false, now);
                int n = c.tokens.deleteUser(name);
                c.audit.log("USER_DISABLE", Level.WARN, name, null, null, "停用，作废记住我 " + n + " 处", ACTOR);
                out.println("停用了：" + name);
            }
            case "enable" -> {
                c.users.setEnabled(a.id(), true, now);
                c.audit.log("USER_ENABLE", Level.INFO, name, null, null, "启用", ACTOR);
                out.println("启用了：" + name);
            }
            case "kick" -> {
                c.users.bumpTokenVersion(a.id(), now);
                int n = c.tokens.deleteUser(name);
                c.audit.log("USER_KICK", Level.WARN, name, null, null, "踢下线，作废记住我 " + n + " 处", ACTOR);
                out.println("踢下线了：" + name + "（10 秒内生效，记住我作废 " + n + " 处）");
            }
            default -> throw new IllegalArgumentException("不认识的子命令：user " + sub + "（help 看用法）");
        }
        return 0;
    }

    private int create(Ctx c, String name, long now) {
        if (c.users.find(name) != null) throw new IllegalArgumentException("账号已存在：" + name);
        if (!name.matches("[a-z][a-z0-9_.-]{1,31}")) throw new IllegalArgumentException("账号名用小写字母开头，字母、数字、_ . -，2～32 位");
        String r = opts.getOrDefault("role", "VIEWER").toUpperCase(Locale.ROOT);
        Role role;
        try {
            role = Role.valueOf(r);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("--role 只能是 VIEWER、OPERATOR、ADMIN、AUDITOR");
        }
        boolean generic = opts.containsKey("generic");
        Scope sc = role.business() ? scope(c, true) : new Scope(false, Set.of());
        int max = Integer.parseInt(opts.getOrDefault("max-sessions", generic ? "20" : role.business() ? "2" : "1"));
        String p = Passwords.random(14, name);
        boolean must = role.business() && !generic;
        c.users.create(new UserRepo.NewUser(name, opts.getOrDefault("name", ""), opts.getOrDefault("dept", ""), Passwords.hash(p), role,
                sc.all, sc.mines, max, !generic, must, opts.getOrDefault("remark", "")), ACTOR, now);
        c.audit.log("USER_CREATE", Level.INFO, name, null, null, role + "，" + sc.describe(c.cfg) + (generic ? "，通用账号" : "") + "，最多 " + max + " 处", ACTOR);
        out.println("建好了：" + name + "（" + role.label() + "，" + sc.describe(c.cfg) + "，最多 " + max + " 处同时登录）");
        out.println("初始密码（只显示这一次）：" + p);
        if (must) out.println("个人账号第一次登录时要先改成自己的密码。");
        warnMines(sc);
        return 0;
    }

    private void warnMines(Scope sc) {
        if (!sc.all)
            out.println("注意：首页接真实数据（A4 /api/screen）之前，页面上是全部矿的演示数据，只看部分矿的账号先别发给矿上（第八轮：单矿页做好再开矿上账号）。");
    }

    private record Scope(boolean all, Set<String> mines) {
        String describe(Config cfg) {
            if (all) return "全部矿";
            if (mines.isEmpty()) return "不看业务数据";
            List<String> names = new ArrayList<>();
            for (String m : mines) names.add(cfg.mineNames.getOrDefault(m, m));
            return "矿 " + String.join("、", names);
        }
    }

    private Scope scope(Ctx c, boolean required) {
        if (opts.containsKey("all")) return new Scope(true, Set.of());
        Set<String> mines = new LinkedHashSet<>();
        if (opts.containsKey("region")) {
            for (String r : opts.get("region").split(",")) {
                List<String> list = c.cfg.regions.get(r.trim());
                if (list == null) throw new IllegalArgumentException("没有这个片区：" + r + "（可用 " + c.cfg.regions.keySet() + "）");
                mines.addAll(list);
            }
        }
        if (opts.containsKey("mines")) {
            for (String m : opts.get("mines").split(",")) {
                String given = m.trim();
                String code = c.cfg.mineNames.containsKey(given) ? given
                        : c.cfg.mineNames.entrySet().stream().filter(e -> e.getValue().equals(given)).map(Map.Entry::getKey).findFirst().orElse(null);
                if (code == null) throw new IllegalArgumentException("没有这个矿：" + given);
                mines.add(code);
            }
        }
        if (mines.isEmpty() && required) throw new IllegalArgumentException("要说清能看哪些矿：--all、--region=xj,sg,xz,tg 或 --mines=矿编码或矿名,…");
        return new Scope(false, mines);
    }

    private int list(Ctx c) {
        List<UserAccount> all = c.users.list();
        if (all.isEmpty()) {
            out.println("还没有账号（第一次部署先运行 init-accounts）");
            return 0;
        }
        long now = System.currentTimeMillis();
        out.printf("%-14s %-8s %-6s %-6s %-5s %-19s %-15s %s%n", "账号", "角色", "状态", "处数", "记住", "上次登录", "IP", "能看");
        for (UserAccount a : all) {
            String st = !a.enabled() ? "停用" : a.expired(now) ? "到期" : a.passwordExpired(now, c.props.passwordMaxAgeDays()) ? "待改密" : "正常";
            Scope sc = new Scope(a.allMines(), a.mines());
            out.printf("%-14s %-8s %-6s %-6s %-5s %-19s %-15s %s%s%n", a.username(), a.role().label(), st, a.maxSessions(),
                    c.tokens.countUser(a.username()), a.lastLoginAt() == null ? "-" : TIME.format(Instant.ofEpochMilli(a.lastLoginAt())),
                    a.lastLoginIp() == null ? "-" : a.lastLoginIp(), a.role().business() ? sc.describe(c.cfg) : "不看业务数据",
                    a.allowSelfPwd() ? "" : "（通用账号）");
        }
        return 0;
    }

    // ---------- audit ----------

    private int audit(Ctx c) {
        int n = args.size() > 1 ? Integer.parseInt(args.get(1)) : 50;
        List<AuditLog.Entry> list = new ArrayList<>(c.audit.recent(n));
        java.util.Collections.reverse(list);
        for (AuditLog.Entry e : list) {
            out.printf("%s %-4s %-18s %-12s %-15s %s%s%n", TIME.format(Instant.ofEpochMilli(e.at())), e.level(), e.event(),
                    e.username() == null ? "-" : e.username(), e.ip() == null ? "-" : e.ip(), e.detail(),
                    "CLI_LOCAL".equals(e.actor()) ? "（命令行）" : "");
        }
        return 0;
    }

    // ---------- 工具 ----------

    private boolean confirm(String q) {
        if (opts.containsKey("yes")) return true;
        Console con = System.console();
        if (con == null) {
            out.println(q + " 没有交互终端，要确认请加 --yes");
            return false;
        }
        String a = con.readLine("%s 输入 yes 继续：", q);
        boolean ok = a != null && a.trim().equalsIgnoreCase("yes");
        if (!ok) out.println("没做。");
        return ok;
    }

    private void help() {
        out.println("""
                账号管理（在服务目录里运行，直接改本机 SQLite；服务开着也能用）：
                  java -jar aqjk.jar init-accounts            第一次部署后建 sysadmin、sec_auditor、xkjt 3 个账号
                  java -jar aqjk.jar user list
                  java -jar aqjk.jar user create 账号 --role=VIEWER|OPERATOR [--all | --region=xj,sg,xz,tg | --mines=编码或矿名,…]
                                                      [--name=显示名] [--dept=部门] [--max-sessions=N] [--generic]
                  java -jar aqjk.jar user scope 账号 (--all | --region=… | --mines=…)
                  java -jar aqjk.jar user passwd 账号         重置成随机密码（个人账号下次登录要自己改）
                  java -jar aqjk.jar user unlock 账号         解除输错锁定
                  java -jar aqjk.jar user disable|enable 账号
                  java -jar aqjk.jar user kick 账号           踢下线（所有电脑，含记住我）
                  java -jar aqjk.jar audit [条数]             最近的审计
                选项：--db=文件  --utf8（ssh 远程运行中文乱码时加）  --yes（不问直接做）
                密码只在终端显示一次，不写进任何文件。""");
    }

    /** 从 jar 里的 application.yml 和服务目录的 config/application.yml 读矿和数据库文件位置（不起 Spring）。 */
    static final class Config {
        String dbFile = "data/aqjk.db";
        final Map<String, String> mineNames = new LinkedHashMap<>(); // 编码 → 矿名
        final Map<String, List<String>> regions = new LinkedHashMap<>(); // 片区 → 编码

        @SuppressWarnings("unchecked")
        static Config load() {
            Config c = new Config();
            List<Map<String, Object>> mines = null;
            for (Resource r : new Resource[] { new ClassPathResource("application.yml"), new FileSystemResource("config/application.yml") }) {
                if (!r.exists()) continue;
                YamlMapFactoryBean y = new YamlMapFactoryBean();
                y.setResources(r);
                Map<String, Object> root = y.getObject();
                if (root == null || !(root.get("aqjk") instanceof Map<?, ?> aqjk)) continue;
                if (aqjk.get("mines") instanceof List<?> l) mines = (List<Map<String, Object>>) l;
                if (aqjk.get("auth") instanceof Map<?, ?> auth && auth.get("db-file") != null) c.dbFile = auth.get("db-file").toString();
            }
            if (mines != null) {
                for (Map<String, Object> m : mines) {
                    String code = String.valueOf(m.get("code")), region = String.valueOf(m.get("region"));
                    c.mineNames.put(code, String.valueOf(m.get("name")));
                    c.regions.computeIfAbsent(region, k -> new ArrayList<>()).add(code);
                }
            }
            return c;
        }
    }

    // 供测试用：不经 System.exit
    static int runForTest(PrintStream out, String... argv) {
        Cli c = new Cli();
        c.out = out;
        return c.exec(argv);
    }

}
