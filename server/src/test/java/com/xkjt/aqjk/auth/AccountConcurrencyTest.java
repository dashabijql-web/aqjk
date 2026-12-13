package com.xkjt.aqjk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 个人账号并发登录与记住我名额治理（改版计划"开矿上个人账号之前"3 条）：
 * <ol>
 * <li>满额优先挤掉 60 秒无请求的会话（已关闭浏览器），都在用则按最早登录时间挤（不看 lastRequest）；</li>
 * <li>同一浏览器多标签页记住我续登录只占一个名额，不挤掉另一台设备；</li>
 * <li>会话被挤下线时同步撤销其 persistent_logins 令牌，防关闭重开反挤。</li>
 * </ol>
 */
class AccountConcurrencyTest extends AuthTestBase {

    @Autowired SessionOccupancy occupancy;

    @Test
    void 规则1_满额先挤超过60秒无请求的会话_都在用则按最早登录时间挤() throws Exception {
        // zhang 上限 2 处
        MvcResult r1 = login("zhang");
        MockHttpSession s1 = session(r1);
        MvcResult r2 = login("zhang");
        MockHttpSession s2 = session(r2);

        long now = System.currentTimeMillis();
        // s1 最早登录但仍活跃（刚刚轮询过），s2 晚登录但已关闭（超过 90 秒无请求）
        occupancy.setTimingForTest(s1.getId(), now - 300_000L, now - 5_000L);
        occupancy.setTimingForTest(s2.getId(), now - 100_000L, now - 90_000L);

        // 第 3 处登录：应当挤掉失联的 s2，而不是更早登录但开着的 s1
        MvcResult r3 = login("zhang");
        MockHttpSession s3 = session(r3);

        mvc.perform(get("/api/auth/me").session(s1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));
        mvc.perform(get("/api/auth/me").session(s2))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("KICKED_OUT"));
        mvc.perform(get("/api/auth/me").session(s3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));

        // 此时 s1 和 s3 都活跃（刚请求过），且 s1 登录更早：再来第 4 处登录，应当按最早登录时间挤掉 s1
        long now2 = System.currentTimeMillis();
        occupancy.setTimingForTest(s1.getId(), now2 - 300_000L, now2 - 1_000L);
        occupancy.setTimingForTest(s3.getId(), now2 - 10_000L, now2 - 2_000L);
        MvcResult r4 = login("zhang");
        MockHttpSession s4 = session(r4);

        mvc.perform(get("/api/auth/me").session(s1))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("KICKED_OUT"));
        mvc.perform(get("/api/auth/me").session(s3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));
        mvc.perform(get("/api/auth/me").session(s4))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));
    }

    @Test
    void 规则2_同浏览器记住我续登录复用原名额_不挤掉另一台电脑() throws Exception {
        // 设备 A 勾选记住我登录，设备 B 普通登录，zhang 上限 2 处已满
        MvcResult rA = login("zhang", PASS, true, "10.0.0.10");
        assertThat(rA.getResponse().getStatus()).isEqualTo(200);
        Cookie remA = last(rA, AqjkRememberMeServices.COOKIE);
        assertThat(remA).isNotNull();

        MvcResult rB = login("zhang", PASS, false, "10.0.0.20");
        MockHttpSession sB = session(rB);

        // 设备 A 的多标签页带着同一个记住我 Cookie 建新会话（模拟浏览器重开 / 两个标签页并发恢复）
        MvcResult tab1 = mvc.perform(get("/api/auth/me").cookie(remA)).andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true)).andReturn();
        Cookie remA2 = last(tab1, AqjkRememberMeServices.COOKIE);
        assertThat(remA2).isNotNull();

        MvcResult tab2 = mvc.perform(get("/api/auth/me").cookie(remA2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true)).andReturn();
        assertThat(session(tab2)).isNotNull();

        // 设备 B 必须完好无损，不被设备 A 的多标签页挤下线
        mvc.perform(get("/api/auth/me").session(sB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));
    }

    @Test
    void 规则3_被挤下线同步吊销记住我令牌_重开不能反挤别人() throws Exception {
        // 设备 A 勾选记住我登录，设备 B 普通登录
        MvcResult rA = login("zhang", PASS, true, "10.0.0.10");
        MockHttpSession sA = session(rA);
        Cookie remA = last(rA, AqjkRememberMeServices.COOKIE);
        assertThat(remA).isNotNull();

        MvcResult rB = login("zhang", PASS, false, "10.0.0.20");
        MockHttpSession sB = session(rB);

        // 让设备 A 处于失联状态（关了浏览器），设备 C 登录将其挤下线
        long now = System.currentTimeMillis();
        occupancy.setTimingForTest(sA.getId(), now - 200_000L, now - 120_000L);
        occupancy.setTimingForTest(sB.getId(), now - 100_000L, now - 1_000L);

        MvcResult rC = login("zhang", PASS, false, "10.0.0.30");
        MockHttpSession sC = session(rC);

        // 此时 persistent_logins 中设备 A 的令牌应已被同步删掉
        Integer remaining = db.jdbc().queryForObject("SELECT COUNT(*) FROM persistent_logins WHERE username = 'zhang'", Integer.class);
        assertThat(remaining).isZero();

        // 设备 A 重新打开浏览器带着旧记住我 Cookie 访问：不能免密复活，更不能反挤 B/C
        mvc.perform(get("/api/auth/me").cookie(remA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false));
        mvc.perform(get("/api/auth/me").session(sB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));
        mvc.perform(get("/api/auth/me").session(sC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));
    }
}
