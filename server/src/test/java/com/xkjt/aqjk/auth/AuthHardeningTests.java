package com.xkjt.aqjk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import jakarta.servlet.http.Cookie;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import com.xkjt.aqjk.auth.scope.MineAccessDeniedException;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.config.AqjkProperties;

/**
 * 第十轮 Gemini 找到的问题，每条一个能复现的测试（编号对 docs/布局评审-Gemini-第十轮.md 的"题-条"）。
 * 改之前这些测试都过不了。
 */
class AuthHardeningTests extends AuthTestBase {

    @Autowired ApplicationContext ctx;
    @Autowired LoginGuard guard;
    @Autowired RememberMeTokens tokens;
    @Autowired AqjkProperties aqjkProps;

    static Cookie remember(MvcResult r) {
        return last(r, AqjkRememberMeServices.COOKIE);
    }

    int rows(String sql, Object... args) {
        Integer n = db.jdbc().queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    // ---------- 1 绕过登录 ----------

    @Test
    void 题1_1_登录后才给的文件每次向服务器确认_只许浏览器自己存_换大小写绕不过() throws Exception {
        Resource[] js = new PathMatchingResourcePatternResolver().getResources("classpath:/static/assets/app/*.js");
        assertThat(js).as("static/assets/app 里应有打包好的 js").isNotEmpty();
        String f = js[0].getFilename();
        mvc.perform(get("/assets/app/" + f)).andExpect(status().isUnauthorized());
        MockHttpSession s = session(login("xkjt"));
        mvc.perform(get("/assets/app/" + f).session(s)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.allOf(Matchers.containsString("no-cache"), Matchers.containsString("private"),
                        Matchers.not(Matchers.containsString("public")), Matchers.not(Matchers.containsString("immutable")))));
        // Mac 的磁盘不分大小写，正好当成"以后从 Windows 磁盘给文件"：换大小写也得先登录
        mvc.perform(get("/assets/APP/" + f)).andExpect(status().isUnauthorized());
        mvc.perform(get("/Assets/app/" + f)).andExpect(status().isUnauthorized());
        Resource[] ogg = new PathMatchingResourcePatternResolver().getResources("classpath:/static/voice/v1/*.ogg");
        if (ogg.length > 0)
            mvc.perform(get("/voice/v1/" + ogg[0].getFilename()).session(s)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", Matchers.containsString("private")));
    }

    @Test
    void 题1_2_会话检查过滤器不是bean_不会被Spring_Boot再挂一次() {
        assertThat(ctx.getBeansOfType(SessionGuardFilter.class)).isEmpty();
        assertThat(ctx.getBean(AccountStatusCache.class)).isNotNull();
    }

    @Test
    void 题5_2_要一个矿但没给矿是403不是500() {
        MineAccessGuard g = new MineAccessGuard(aqjkProps);
        AqjkUser u = new AqjkUser(1, "u", "", Role.VIEWER, true, Set.of(), 0, 2, false, true, true, true);
        assertThatThrownBy(() -> g.require(u, null)).isInstanceOf(MineAccessDeniedException.class);
        assertThatThrownBy(() -> g.require(u, " ")).isInstanceOf(MineAccessDeniedException.class);
    }

    // ---------- 2 记住我 ----------

    @Test
    void 题2_1_同一浏览器两个请求同时用记住我_不再被当成被盗() throws Exception {
        Cookie c1 = remember(login("xkjt", PASS, true, "10.3.0.1"));
        long theft = auditTotal("REMEMBER_ME_THEFT");
        List<MvcResult> rs = together(2, () -> mvc.perform(get("/api/auth/state").cookie(c1)).andReturn());
        for (MvcResult r : rs) assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        Cookie a = remember(rs.get(0)), b = remember(rs.get(1));
        assertThat(a).isNotNull();
        assertThat(b).isNotNull();
        assertThat(a.getValue()).as("两个响应发的是同一个新令牌").isEqualTo(b.getValue()).isNotEqualTo(c1.getValue());
        // 拿第一个返回的新 Cookie 再请求一次（Gemini 的复现办法）
        mvc.perform(get("/api/auth/state").cookie(a)).andExpect(status().isOk());
        assertThat(auditTotal("REMEMBER_ME_THEFT")).isEqualTo(theft);
    }

    @Test
    void 题2_2_公用电脑上后一个人不勾记住我登录_前一个人的记住我作废() throws Exception {
        Cookie prev = remember(login("xkjt", PASS, true, "10.3.1.1"));
        MvcResult r = mvc.perform(withCsrf(post("/api/auth/login"), csrf().cookie()).cookie(prev)
                .param("username", "zhang").param("password", PASS).with(ip("10.3.1.1"))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(remember(r).getMaxAge()).as("浏览器里的记住我 Cookie 清掉").isZero();
        assertThat(rows("SELECT COUNT(*) FROM persistent_logins WHERE username = 'xkjt'")).as("库里那条也删了").isZero();
        mvc.perform(get("/api/auth/state").cookie(prev)).andExpect(status().isUnauthorized());
        // 勾了记住我重新登录：旧的删、发新的
        Cookie p2 = remember(login("xkjt", PASS, true, "10.3.1.2"));
        MvcResult r2 = mvc.perform(withCsrf(post("/api/auth/login"), csrf().cookie()).cookie(p2)
                .param("username", "zhang").param("password", PASS).param("remember-me", "on").with(ip("10.3.1.2"))).andReturn();
        assertThat(remember(r2).getValue()).isNotEmpty();
        assertThat(rows("SELECT COUNT(*) FROM persistent_logins WHERE username = 'xkjt'")).isZero();
        assertThat(rows("SELECT COUNT(*) FROM persistent_logins WHERE username = 'zhang'")).isEqualTo(1);
    }

    @Test
    void 题2_3_该改密的账号用记住我_先查账号_不换令牌不发新Cookie_库里那条删掉() throws Exception {
        Cookie c = remember(login("zhang", PASS, true, "10.3.2.1"));
        db.jdbc().update("UPDATE sys_user SET pwd_changed_at = ? WHERE username = 'zhang'", System.currentTimeMillis() - 100L * 86_400_000L);
        MvcResult r = mvc.perform(get("/api/auth/state").cookie(c)).andExpect(status().isUnauthorized()).andReturn();
        for (Cookie k : r.getResponse().getCookies())
            if (k.getName().equals(AqjkRememberMeServices.COOKIE)) assertThat(k.getMaxAge()).as("只有删除的那一条").isZero();
        assertThat(rows("SELECT COUNT(*) FROM persistent_logins WHERE username = 'zhang'")).isZero();
    }

    @Test
    void 题2_4_库里只存令牌的哈希() throws Exception {
        Cookie c = remember(login("xkjt", PASS, true, "10.3.3.1"));
        String[] parts = new String(Base64.getDecoder().decode(c.getValue()), StandardCharsets.UTF_8).split(":");
        String series = URLDecoder.decode(parts[0], StandardCharsets.UTF_8), token = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
        String stored = db.jdbc().queryForObject("SELECT token FROM persistent_logins WHERE series = ?", String.class, series);
        assertThat(stored).isNotEqualTo(token).isEqualTo(RememberMeTokens.hash(token));
    }

    @Test void 同浏览器并行续登录仅占一处_旧页退出不影响另一处或新页() throws Exception {
        var other = session(login("zhang"));
        var first = login("zhang",PASS,true,"10.3.0.2");
        var user = registry.getSessionInformation(other.getId()).getPrincipal();
        var tabs = together(2, () -> mvc.perform(get("/api/auth/state").cookie(remember(first))).andReturn());
        for (var tab:tabs) assertThat(tab.getResponse().getStatus()).isEqualTo(200);
        assertThat(registry.getAllSessions(user,false)).hasSize(2);
        mvc.perform(get("/api/auth/state").session(other)).andExpect(status().isOk());
        var current = tabs.stream().filter(r -> !registry.getSessionInformation(session(r).getId()).isExpired()).toList();
        assertThat(current).hasSize(1);
        var latest = current.get(0);
        mvc.perform(get("/api/auth/state").session(session(first)).cookie(remember(latest))).andExpect(status().isUnauthorized());
        assertThat(tokens.countUser("zhang")).isOne();
        mvc.perform(get("/api/auth/state").session(session(latest))).andExpect(status().isOk());
    }

    @Test void 已关闭的设备被释放名额时立即撤销自动登录_其他设备不受影响() throws Exception {
        var closed = login("zhang",PASS,true,"10.3.0.1");
        var second = login("zhang",PASS,true,"10.3.0.2");
        assertThat(tokens.countUser("zhang")).isEqualTo(2);
        var third = login("zhang");
        assertThat(tokens.countUser("zhang")).isOne();
        mvc.perform(get("/api/auth/me").cookie(remember(closed))).andExpect(jsonPath("$.authenticated").value(false));
        for(var online:List.of(second,third))
            mvc.perform(get("/api/auth/state").session(session(online))).andExpect(status().isOk());
        mvc.perform(get("/api/auth/state").cookie(remember(second))).andExpect(status().isOk());
        mvc.perform(get("/api/auth/state").session(session(third))).andExpect(status().isOk());
    }

    @Test void 续登录后再被挤掉也撤销该设备_普通超时仍能续() throws Exception {
        var first=login("zhang",PASS,true,"10.3.0.1");
        var renewed=mvc.perform(get("/api/auth/state").cookie(remember(first))).andExpect(status().isOk()).andReturn();
        login("zhang");login("zhang");
        assertThat(tokens.countUser("zhang")).isZero();
        mvc.perform(get("/api/auth/me").cookie(remember(renewed))).andExpect(jsonPath("$.authenticated").value(false));
    }

    // ---------- 3 会话 ----------

    @Test
    void 题3_1_被挤下线后按F5跳回登录页带原因_接口照旧401_都补发CSRF() throws Exception {
        MockHttpSession s1 = session(login("zhang"));
        MockHttpSession s2 = session(login("zhang"));
        MockHttpSession s3 = session(login("zhang")); // 挤掉 s1
        session(login("zhang")); // 挤掉 s2
        MvcResult nav = mvc.perform(get("/").session(s1).accept(MediaType.TEXT_HTML))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/?reason=kicked")).andReturn();
        xsrf(nav);
        MvcResult api = mvc.perform(get("/api/auth/state").session(s2)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("KICKED_OUT")).andReturn();
        xsrf(api);
        session(login("zhang")); // 挤掉 s3
        mvc.perform(get("/geo/china.json").session(s3)).andExpect(status().isOk()); // 公开文件照常给
    }

    @Test
    void 题3_1_账号变了按F5跳回登录页带原因() throws Exception {
        MockHttpSession s = session(login("xinan"));
        users.bumpTokenVersion(users.find("xinan").id(), System.currentTimeMillis());
        mvc.perform(get("/").session(s).accept(MediaType.TEXT_HTML))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/?reason=changed"));
        assertThat(s.isInvalid()).isTrue();
    }

    /** 读"上次在用"那一下，会话正好被同一浏览器的另一个请求作废了（30 分钟到点时两个请求同时到）。 */
    static class RacySession extends MockHttpSession {
        @Override
        public Object getAttribute(String name) {
            if (AuthJson.LAST_ACTIVE.equals(name) && !isInvalid()) invalidate();
            return super.getAttribute(name);
        }
    }

    @Test
    void 题3_2_超时那一刻并发_会话已被作废_回401不是500() throws Exception {
        MockHttpSession s = session(login("xkjt"));
        RacySession racy = new RacySession();
        for (String n : Collections.list(s.getAttributeNames())) racy.setAttribute(n, s.getAttribute(n));
        mvc.perform(get("/api/auth/state").session(racy)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
    }

    @Test
    void 题3_5_健康检查不算在用() throws Exception {
        MockHttpSession s = session(login("xkjt"));
        long t = System.currentTimeMillis() - 10 * 60_000L;
        s.setAttribute(AuthJson.LAST_ACTIVE, t);
        mvc.perform(get("/api/health").session(s)).andExpect(status().isOk());
        assertThat(s.getAttribute(AuthJson.LAST_ACTIVE)).isEqualTo(t);
    }

    // ---------- 4 锁定和密码 ----------

    @Test
    void 题4_1_同一台电脑并发20个错密码_只算5次_不会锁整个账号() throws Exception {
        long acct = auditTotal("ACCOUNT_LOCKED");
        List<MvcResult> rs = together(20, () -> login("zhang", "wrong-pass", false, "10.2.0.1"));
        for (MvcResult r : rs) assertThat(r.getResponse().getStatus()).isEqualTo(401);
        assertThat(rows("SELECT COUNT(*) FROM sys_login_attempt WHERE username = 'zhang' AND ok = 0")).as("排队：锁上以后不再比密码、不再计数").isEqualTo(5);
        assertThat(auditTotal("ACCOUNT_LOCKED")).isEqualTo(acct);
        assertThat(login("zhang", PASS, false, "10.2.0.2").getResponse().getStatus()).as("别的电脑照常登录").isEqualTo(200);
    }

    @Test
    void 题4_1_用户定_通用账号各处合计错20次也不锁整个账号() throws Exception {
        long acct = auditTotal("ACCOUNT_LOCKED");
        for (int k = 1; k <= 4; k++)
            for (int i = 0; i < 5; i++) login("xkjt", "wrong-pass", false, "10.6.0." + k);
        assertThat(auditTotal("ACCOUNT_LOCKED")).isEqualTo(acct);
        assertThat(login("xkjt", PASS, false, "10.6.0.99").getResponse().getStatus()).isEqualTo(200);
        assertThat(login("xkjt", PASS, false, "10.6.0.1").getResponse().getContentAsString()).as("那几台电脑自己照样锁").contains("LOCKED");
    }

    @Test
    void 题4_2_解锁后再错一次不会马上又锁整个账号() throws Exception {
        for (int k = 1; k <= 4; k++)
            for (int i = 0; i < 5; i++) login("zhang", "wrong-pass", false, "10.5.0." + k);
        assertThat(login("zhang", PASS, false, "10.5.0.99").getResponse().getContentAsString()).contains("LOCKED");
        guard.unlock("zhang");
        assertThat(login("zhang", "wrong-pass", false, "10.5.0.98").getResponse().getContentAsString())
                .contains("\"code\":\"BAD_CREDENTIALS\"", "\"left\":4");
        assertThat(login("zhang", PASS, false, "10.5.0.97").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void 题4_3_改密接口_到期不能改_拒绝都记审计_账号名截断_改完清记住我() throws Exception {
        Cookie x = csrf().cookie();
        long denied = auditTotal("PASSWORD_CHANGE_DENIED");
        db.jdbc().update("UPDATE sys_user SET expires_at = ? WHERE username = 'zhang'", System.currentTimeMillis() - 1000);
        mvc.perform(withCsrf(post("/api/auth/password"), x).param("username", "zhang").param("oldPassword", PASS).param("newPassword", "Zt7%pLm4@Qw9"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("EXPIRED"));
        mvc.perform(withCsrf(post("/api/auth/password"), x).param("username", "xkjt").param("oldPassword", PASS).param("newPassword", "Zt7%pLm4@Qw9"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_ALLOWED"));
        assertThat(auditTotal("PASSWORD_CHANGE_DENIED") - denied).isEqualTo(2);

        mvc.perform(withCsrf(post("/api/auth/password"), x).param("username", "a".repeat(300)).param("oldPassword", "x").param("newPassword", "y"))
                .andExpect(status().isUnauthorized());
        assertThat(rows("SELECT MAX(length(username)) FROM sys_login_attempt")).isLessThanOrEqualTo(64);
        assertThat(rows("SELECT MAX(length(username)) FROM sys_audit_log")).isLessThanOrEqualTo(64);

        tokens.create("series-old-1", "old", "token-1", "10.7.0.1", System.currentTimeMillis());
        mvc.perform(withCsrf(post("/api/auth/password"), x).param("username", "old").param("oldPassword", PASS).param("newPassword", "Zt7%pLm4@Qw9"))
                .andExpect(status().isOk());
        assertThat(rows("SELECT COUNT(*) FROM persistent_logins WHERE username = 'old'")).isZero();
    }

    @Test
    void 题4_4_没到5次的计数15分钟没再错就从头算() throws Exception {
        for (int i = 0; i < 4; i++) login("zhang", "wrong-pass", false, "10.4.0.1");
        db.jdbc().update("UPDATE sys_login_lock SET updated_at = updated_at - 16 * 60000 WHERE username = 'zhang'");
        assertThat(login("zhang", "wrong-pass", false, "10.4.0.1").getResponse().getContentAsString())
                .contains("\"code\":\"BAD_CREDENTIALS\"", "\"left\":4");
        assertThat(guard.prune(System.currentTimeMillis() + 16 * 60_000L)).as("每日清理把它清掉").isGreaterThanOrEqualTo(1);
    }
}
