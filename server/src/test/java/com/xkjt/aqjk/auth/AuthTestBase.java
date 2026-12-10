package com.xkjt.aqjk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
 * 登录测试的公用部分：每个测试前重建测试账号，工具方法（CSRF 照前端的做法：先 GET /api/auth/me 拿 XSRF-TOKEN Cookie，再放进请求头）。
 * 子类共用一个 Spring 上下文。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class AuthTestBase {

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

    /** 这个事件一共记了几条（比前后差，不受别的测试影响）。 */
    long auditTotal(String event) {
        Long n = db.jdbc().queryForObject("SELECT COUNT(*) FROM sys_audit_log WHERE event = ?", Long.class, event);
        return n == null ? 0 : n;
    }

    /** n 个线程同时发（CountDownLatch 一起放行），按提交顺序返回结果。 */
    static <T> List<T> together(int n, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) fs.add(pool.submit(() -> {
                go.await();
                return task.call();
            }));
            go.countDown();
            List<T> out = new ArrayList<>();
            for (Future<T> f : fs) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
