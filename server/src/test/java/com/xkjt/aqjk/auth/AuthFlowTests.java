package com.xkjt.aqjk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Set;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.xkjt.aqjk.local.LocalDb;

/**
 * 登录和权限的整套流程（真的走 Spring Security 过滤器链，CSRF 照前端的做法：先 GET /api/auth/me 拿 XSRF-TOKEN Cookie，再放进请求头）。
 * 对照第八轮评审第 4～6 题和"用户的决定"。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthFlowTests {

    static final String PASS = "Ab3$kQ9!mZ2w"; // 测试账号统一用这个（不是真密码）
    static final String XINAN = "620823009201", ZHANG = "620823009203";

    @Autowired MockMvc mvc;
    @Autowired LocalDb db;
    @Autowired UserRepo users;
    @Autowired SessionRegistry registry;

    @BeforeEach
    void reset() {
        var j = db.jdbc();
        j.update("DELETE FROM sys_user");
        j.update("DELETE FROM persistent_logins");
        j.update("DELETE FROM sys_login_lock");
        j.update("DELETE FROM sys_login_attempt");
        for (Object p : registry.getAllPrincipals())
            for (SessionInformation si : registry.getAllSessions(p, true)) registry.removeSessionInformation(si.getSessionId());
        long now = System.currentTimeMillis();
        String h = Passwords.hash(PASS);
        users.create(new UserRepo.NewUser("xkjt", "集团通用账号", "", h, Role.OPERATOR, true, List.of(), 20, false, false, ""), "test", now);
        users.create(new UserRepo.NewUser("zhang", "", "", h, Role.VIEWER, false, List.of(ZHANG), 2, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("xinan", "", "", h, Role.VIEWER, false, List.of(XINAN), 2, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("xjpq", "", "", h, Role.VIEWER, false,
                List.of("652201028630", "652923021494", "652923021507", "654226009814", "654226019550"), 2, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("admin1", "", "", h, Role.ADMIN, false, List.of(), 1, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("audit1", "", "", h, Role.AUDITOR, false, List.of(), 1, true, false, ""), "test", now);
        long old = users.create(new UserRepo.NewUser("old", "", "", h, Role.VIEWER, true, List.of(), 2, true, false, ""), "test", now);
        j.update("UPDATE sys_user SET pwd_changed_at = ? WHERE id = ?", now - 100L * 86_400_000L, old);
        long off = users.create(new UserRepo.NewUser("off", "", "", h, Role.VIEWER, true, List.of(), 2, true, false, ""), "test", now);
        users.setEnabled(off, false, now);
    }

    // ---------- 工具 ----------

    static RequestPostProcessor ip(String ip) {
        return r -> {
            r.setRemoteAddr(ip);
            return r;
        };
    }

    record Csrf(Cookie cookie) {
        String token() { return cookie.getValue(); }
    }

    Csrf csrf() throws Exception {
        Cookie c = mvc.perform(get("/api/auth/me")).andReturn().getResponse().getCookie("XSRF-TOKEN");
        assertThat(c).as("GET /api/auth/me 应种下 XSRF-TOKEN").isNotNull();
        return new Csrf(c);
    }

    MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder b, Cookie xsrf) {
        return b.cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue());
    }

    MvcResult login(String user, String pass, boolean remember, String fromIp) throws Exception {
        var b = withCsrf(post("/api/auth/login"), csrf().cookie()).param("username", user).param("password", pass).with(ip(fromIp));
        if (remember) b.param("remember-me", "on");
        return mvc.perform(b).andReturn();
    }

    MvcResult login(String user) throws Exception {
        MvcResult r = login(user, PASS, false, "10.0.0.1");
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return r;
    }

    /** 响应里最后一条同名 Cookie（登录、退出时先删旧令牌再写新令牌，浏览器以最后一条为准）。 */
    static Cookie last(MvcResult r, String name) {
        Cookie found = null;
        for (Cookie c : r.getResponse().getCookies()) if (c.getName().equals(name)) found = c;
        return found;
    }

    static Cookie xsrf(MvcResult r) {
        Cookie c = last(r, "XSRF-TOKEN");
        assertThat(c).isNotNull();
        assertThat(c.getValue()).as("最后一条应是新令牌，不是删除").isNotEmpty();
        return c;
    }

    static MockHttpSession session(MvcResult r) {
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    long auditCount(String event) {
        Long n = db.jdbc().queryForObject("SELECT COUNT(*) FROM sys_audit_log WHERE event = ? AND at > ?", Long.class, event,
                System.currentTimeMillis() - 60_000);
        return n == null ? 0 : n;
    }

    // ---------- 公开 / 要登录 ----------

    @Test
    void 没登录时me回200并种下CSRF() throws Exception {
        MvcResult r = mvc.perform(get("/api/auth/me")).andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false))
                .andExpect(jsonPath("$.idleTimeoutSeconds").value(1800))
                .andReturn();
        Cookie c = r.getResponse().getCookie("XSRF-TOKEN");
        assertThat(c).isNotNull();
        assertThat(c.isHttpOnly()).as("前端要读它").isFalse();
    }

    @Test
    void 登录后才给的文件和接口没登录一律401() throws Exception {
        mvc.perform(get("/assets/app/LayoutA-abc.js")).andExpect(status().isUnauthorized());
        mvc.perform(get("/voice/v1/index.json")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/state")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get("/api/test/mines")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/whatever")).andExpect(status().isUnauthorized());
        // 登录页要用的是公开的
        mvc.perform(get("/geo/china.json")).andExpect(status().isOk());
        mvc.perform(get("/api/health")).andExpect(status().isOk());
    }

    @Test
    void 登录不带CSRF回403() throws Exception {
        mvc.perform(post("/api/auth/login").param("username", "xkjt").param("password", PASS))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF"));
    }

    @Test
    void 登录成功回账号信息且会话能用() throws Exception {
        MvcResult r = login("xkjt");
        assertThat(r.getResponse().getContentAsString()).contains("\"authenticated\":true", "\"role\":\"OPERATOR\"", "\"scope\":\"ALL\"",
                "\"generic\":true").doesNotContain("password", "tokenVersion");
        xsrf(r); // 登录后换了新的 CSRF 令牌
        MockHttpSession s = session(r);
        mvc.perform(get("/api/auth/state").session(s)).andExpect(status().isOk()).andExpect(jsonPath("$.username").value("xkjt"));
        mvc.perform(get("/api/auth/me").session(s)).andExpect(jsonPath("$.user.username").value("xkjt"));
        mvc.perform(get("/assets/app/LayoutA-abc.js").session(s)).andExpect(status().isNotFound()); // 登录了：只是这个文件不存在
        assertThat(auditCount("LOGIN_OK")).isGreaterThanOrEqualTo(1);
        // 登录时用的 CSRF 令牌已经作废，用登录返回的新令牌才能 POST
        Cookie fresh = xsrf(r);
        mvc.perform(withCsrf(post("/api/auth/touch"), fresh).session(s)).andExpect(status().isNoContent());
    }

    // ---------- 输错、锁定 ----------

    @Test
    void 输错5次锁这台电脑15分钟_别的电脑不受影响() throws Exception {
        for (int i = 4; i >= 1; i--) {
            MvcResult r = login("xkjt", "wrong-pass", false, "10.0.0.7");
            assertThat(r.getResponse().getStatus()).isEqualTo(401);
            assertThat(r.getResponse().getContentAsString()).contains("\"code\":\"BAD_CREDENTIALS\"", "\"left\":" + i);
        }
        MvcResult r5 = login("xkjt", "wrong-pass", false, "10.0.0.7");
        assertThat(r5.getResponse().getContentAsString()).contains("\"code\":\"LOCKED\"", "\"retryAfter\":");
        // 锁着时密码对了也不行
        assertThat(login("xkjt", PASS, false, "10.0.0.7").getResponse().getContentAsString()).contains("LOCKED");
        // 领导在另一台电脑上照常登录
        assertThat(login("xkjt", PASS, false, "10.0.0.8").getResponse().getStatus()).isEqualTo(200);
        assertThat(auditCount("LOGIN_LOCKED")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void 账号不存在和密码不对提示一样() throws Exception {
        String a = login("nobody", "wrong-pass", false, "10.0.0.9").getResponse().getContentAsString();
        String b = login("xkjt", "wrong-pass", false, "10.0.0.9").getResponse().getContentAsString();
        assertThat(a).contains("\"code\":\"BAD_CREDENTIALS\"", "\"left\":4");
        assertThat(b).contains("\"code\":\"BAD_CREDENTIALS\"", "\"left\":4");
    }

    @Test
    void 同一账号15分钟各处合计错20次整个账号锁() throws Exception {
        for (int k = 1; k <= 4; k++)
            for (int i = 0; i < 5; i++) login("zhang", "wrong-pass", false, "10.1.0." + k);
        assertThat(auditCount("ACCOUNT_LOCKED")).isGreaterThanOrEqualTo(1);
        assertThat(login("zhang", PASS, false, "10.1.0.99").getResponse().getContentAsString()).contains("LOCKED");
    }

    @Test
    void 密码对了才告诉账号状态() throws Exception {
        assertThat(login("off", "wrong-pass", false, "10.0.1.1").getResponse().getContentAsString()).contains("BAD_CREDENTIALS");
        assertThat(login("off", PASS, false, "10.0.1.1").getResponse().getContentAsString()).contains("\"code\":\"DISABLED\"");
        assertThat(login("admin1", PASS, false, "10.0.1.1").getResponse().getContentAsString()).contains("\"code\":\"CLI_ONLY\"");
        assertThat(login("audit1", PASS, false, "10.0.1.1").getResponse().getContentAsString()).contains("\"code\":\"CLI_ONLY\"");
        assertThat(login("old", PASS, false, "10.0.1.1").getResponse().getContentAsString()).contains("\"code\":\"PWD_EXPIRED\"");
    }

    // ---------- 改密码 ----------

    @Test
    void 个人账号到期改密码_规则和最近3次() throws Exception {
        Cookie x = csrf().cookie();
        mvc.perform(withCsrf(post("/api/auth/password"), x).param("username", "old").param("oldPassword", PASS).param("newPassword", "abc"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));
        mvc.perform(withCsrf(post("/api/auth/password"), x).param("username", "old").param("oldPassword", PASS).param("newPassword", PASS))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("最近用过")));
        String np = "Zt7%pLm4@Qw9";
        mvc.perform(withCsrf(post("/api/auth/password"), x).param("username", "old").param("oldPassword", PASS).param("newPassword", np))
                .andExpect(status().isOk());
        assertThat(login("old", np, false, "10.0.2.1").getResponse().getStatus()).isEqualTo(200);
        assertThat(login("old", PASS, false, "10.0.2.2").getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void 通用账号不能自己改密码() throws Exception {
        Cookie x = csrf().cookie();
        mvc.perform(withCsrf(post("/api/auth/password"), x).param("username", "xkjt").param("oldPassword", PASS).param("newPassword", "Zt7%pLm4@Qw9"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_ALLOWED"));
    }

    // ---------- 记住我 ----------

    static Cookie remember(MvcResult r) {
        return last(r, AqjkRememberMeServices.COOKIE);
    }

    @Test
    void 记住我_没会话也能自动登录且令牌每次换() throws Exception {
        MvcResult r = login("xkjt", PASS, true, "10.0.3.1");
        Cookie c1 = remember(r);
        assertThat(c1).isNotNull();
        assertThat(c1.getMaxAge()).isEqualTo(7 * 86_400);
        assertThat(c1.isHttpOnly()).isTrue();
        MvcResult a = mvc.perform(get("/api/auth/state").cookie(c1)).andExpect(status().isOk()).andReturn();
        Cookie c2 = remember(a);
        assertThat(c2).isNotNull();
        assertThat(c2.getValue()).isNotEqualTo(c1.getValue());
        assertThat(auditCount("REMEMBER_ME_LOGIN")).isGreaterThanOrEqualTo(1);
        mvc.perform(get("/api/auth/me").cookie(c2)).andExpect(jsonPath("$.user.rememberMe").value(true));
    }

    @Test
    void 记住我_刚换过的旧令牌15秒内还认_超过就当被盗只删这一条() throws Exception {
        Cookie c1 = remember(login("xkjt", PASS, true, "10.0.3.2"));
        Cookie other = remember(login("xkjt", PASS, true, "10.0.3.3")); // 另一台电脑
        mvc.perform(get("/api/auth/state").cookie(c1)).andExpect(status().isOk()); // 换了令牌
        mvc.perform(get("/api/auth/state").cookie(c1)).andExpect(status().isOk()); // 旧令牌，宽限内
        db.jdbc().update("UPDATE persistent_logins SET rotated_at = rotated_at - 20000 WHERE prev_token IS NOT NULL");
        mvc.perform(get("/api/auth/state").cookie(c1)).andExpect(status().isUnauthorized());
        assertThat(auditCount("REMEMBER_ME_THEFT")).isGreaterThanOrEqualTo(1);
        // 另一台电脑不受牵连（Spring 原版会删光这个账号的全部令牌）
        mvc.perform(get("/api/auth/state").cookie(other)).andExpect(status().isOk());
    }

    @Test
    void 记住我_连续7天没用才失效() throws Exception {
        Cookie c = remember(login("xkjt", PASS, true, "10.0.3.4"));
        db.jdbc().update("UPDATE persistent_logins SET last_used = ?", System.currentTimeMillis() - 6L * 86_400_000L);
        MvcResult a = mvc.perform(get("/api/auth/state").cookie(c)).andExpect(status().isOk()).andReturn();
        Long lastUsed = db.jdbc().queryForObject("SELECT last_used FROM persistent_logins", Long.class);
        assertThat(System.currentTimeMillis() - lastUsed).as("用一次就续上").isLessThan(60_000);
        db.jdbc().update("UPDATE persistent_logins SET last_used = ?", System.currentTimeMillis() - 8L * 86_400_000L);
        mvc.perform(get("/api/auth/state").cookie(remember(a))).andExpect(status().isUnauthorized());
    }

    @Test
    void 退出只删本机的记住我() throws Exception {
        MvcResult r1 = login("xkjt", PASS, true, "10.0.4.1");
        MockHttpSession s1 = session(r1);
        Cookie other = remember(login("xkjt", PASS, true, "10.0.4.2"));
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM persistent_logins", Integer.class)).isEqualTo(2);
        MvcResult out = mvc.perform(withCsrf(post("/api/auth/logout"), xsrf(r1)).session(s1).cookie(remember(r1)))
                .andExpect(status().isOk()).andReturn();
        assertThat(s1.isInvalid()).as("会话作废").isTrue();
        assertThat(last(out, AqjkRememberMeServices.COOKIE).getMaxAge()).as("本机记住我 Cookie 清掉").isZero();
        xsrf(out); // 退出后也补了新的 CSRF 令牌，接着能登录
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM persistent_logins", Integer.class)).isEqualTo(1);
        mvc.perform(get("/api/auth/state").cookie(other)).andExpect(status().isOk());
        assertThat(auditCount("LOGOUT")).isGreaterThanOrEqualTo(1);
    }

    // ---------- 空闲超时 ----------

    @Test
    void 轮询不算在用_30分钟没操作就退() throws Exception {
        MvcResult r = login("xkjt");
        MockHttpSession s = session(r);
        long t = System.currentTimeMillis() - 29 * 60_000L;
        s.setAttribute(AuthJson.LAST_ACTIVE, t);
        mvc.perform(get("/api/auth/state").session(s)).andExpect(status().isOk());
        assertThat(s.getAttribute(AuthJson.LAST_ACTIVE)).as("轮询不续").isEqualTo(t);
        mvc.perform(withCsrf(post("/api/auth/touch"), xsrf(r)).session(s)).andExpect(status().isNoContent());
        assertThat((Long) s.getAttribute(AuthJson.LAST_ACTIVE)).as("动了鼠标键盘才续").isGreaterThan(t);
        s.setAttribute(AuthJson.LAST_ACTIVE, System.currentTimeMillis() - 31 * 60_000L);
        mvc.perform(get("/api/auth/state").session(s)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
        assertThat(auditCount("SESSION_TIMEOUT")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void 超时了但勾了记住我就静默续上() throws Exception {
        MvcResult r = login("xkjt", PASS, true, "10.0.5.1");
        MockHttpSession s = session(r);
        s.setAttribute(AuthJson.LAST_ACTIVE, System.currentTimeMillis() - 31 * 60_000L);
        MvcResult a = mvc.perform(get("/api/auth/state").session(s).cookie(remember(r))).andExpect(status().isOk()).andReturn();
        assertThat(remember(a)).as("续登录换了令牌").isNotNull();
        xsrf(a); // 续登录清了旧 CSRF 令牌，这次响应补上新的
    }

    // ---------- 账号变了、被挤下线 ----------

    @Test
    void 改密停用踢下线后会话作废() throws Exception {
        MockHttpSession s = session(login("zhang"));
        mvc.perform(get("/api/auth/state").session(s)).andExpect(status().isOk());
        users.bumpTokenVersion(users.find("zhang").id(), System.currentTimeMillis());
        mvc.perform(get("/api/auth/state").session(s)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_CHANGED"));
        MockHttpSession s2 = session(login("xinan"));
        users.setEnabled(users.find("xinan").id(), false, System.currentTimeMillis());
        mvc.perform(get("/api/auth/state").session(s2)).andExpect(status().isUnauthorized());
    }

    @Test
    void 个人账号同时最多2处_第3处挤掉最早的() throws Exception {
        MockHttpSession s1 = session(login("zhang"));
        MockHttpSession s2 = session(login("zhang"));
        MockHttpSession s3 = session(login("zhang"));
        mvc.perform(get("/api/auth/state").session(s1)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("KICKED_OUT"));
        mvc.perform(get("/api/auth/state").session(s2)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/state").session(s3)).andExpect(status().isOk());
    }

    @Test
    void 通用账号可以20处同时登录() throws Exception {
        MockHttpSession first = session(login("xkjt"));
        for (int i = 0; i < 5; i++) login("xkjt");
        mvc.perform(get("/api/auth/state").session(first)).andExpect(status().isOk());
    }

    // ---------- 按矿过滤（第八轮第 3 题的测试矩阵） ----------

    @Test
    void 跨矿矩阵() throws Exception {
        MockHttpSession all = session(login("xkjt"));
        mvc.perform(get("/api/test/mines").session(all)).andExpect(jsonPath("$.codes.length()").value(11));

        MockHttpSession xj = session(login("xjpq"));
        mvc.perform(get("/api/test/mines").session(xj)).andExpect(jsonPath("$.codes.length()").value(5))
                .andExpect(jsonPath("$.byDb.xj.length()").value(5));
        mvc.perform(get("/api/test/mines").param("mine", XINAN).session(xj)).andExpect(status().isForbidden());

        // 同库跨矿：新安和张双楼都在陕甘库
        MockHttpSession xa = session(login("xinan"));
        mvc.perform(get("/api/test/mines").session(xa)).andExpect(jsonPath("$.codes[0]").value(XINAN));
        mvc.perform(get("/api/test/mines").param("mine", ZHANG).session(xa)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        MockHttpSession zs = session(login("zhang"));
        mvc.perform(get("/api/test/mines").session(zs)).andExpect(jsonPath("$.byDb.sg[0]").value(ZHANG));
        mvc.perform(get("/api/test/mines").param("mine", XINAN).session(zs)).andExpect(status().isForbidden());
        // 要的里面有一个不行就整个拒绝，不悄悄去掉
        mvc.perform(get("/api/test/mines").param("mine", ZHANG, XINAN).session(zs)).andExpect(status().isForbidden());
        assertThat(auditCount("ACCESS_DENIED")).isGreaterThanOrEqualTo(4);
    }

    @Test
    void 审计员和管理员拿不到矿() {
        var guard = new com.xkjt.aqjk.auth.scope.MineAccessGuard(props());
        for (Role r : new Role[] { Role.ADMIN, Role.AUDITOR }) {
            AqjkUser u = new AqjkUser(1, "u", "", r, false, Set.of(), 0, 1, false, true, true, true);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> guard.resolve(u, null))
                    .isInstanceOf(com.xkjt.aqjk.auth.scope.MineAccessDeniedException.class);
        }
    }

    @Autowired com.xkjt.aqjk.config.AqjkProperties aqjkProps;

    com.xkjt.aqjk.config.AqjkProperties props() { return aqjkProps; }

    @Test
    void 审计表只能追加() {
        var j = db.jdbc();
        j.update("INSERT INTO sys_audit_log (at, event) VALUES (?, 'TEST')", System.currentTimeMillis());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> j.update("UPDATE sys_audit_log SET detail = 'x' WHERE event = 'TEST'"))
                .hasMessageContaining("append-only");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> j.update("DELETE FROM sys_audit_log WHERE event = 'TEST'"))
                .hasMessageContaining("180 days");
    }
}
