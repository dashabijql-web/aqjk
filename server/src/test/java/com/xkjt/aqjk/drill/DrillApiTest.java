package com.xkjt.aqjk.drill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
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

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.Passwords;
import com.xkjt.aqjk.auth.Role;
import com.xkjt.aqjk.auth.UserRepo;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.SensorKind;

/**
 * C 报警中心口径（孤儿、carried、合并 vs 原始、2×2 分析）与 D/B/C 接口真实鉴权及参数校验测试。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DrillApiTest {

    private static final String PASS = "Ab3$kQ9!mZ2w";
    private static final String XINAN = "620823009201";
    private static final String ZHANG = "620823009203";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 14, 0, 0);

    @Autowired MockMvc mvc;
    @Autowired LocalDb db;
    @Autowired UserRepo users;
    @Autowired SessionRegistry registry;
    @Autowired AlarmCenterService alarmCenter;
    @Autowired MineAccessGuard guard;

    @BeforeEach
    void setupUsers() {
        var j = db.jdbc();
        j.update("DELETE FROM sys_user");
        j.update("DELETE FROM persistent_logins");
        j.update("DELETE FROM sys_login_lock");
        j.update("DELETE FROM sys_login_attempt");
        for (Object p : registry.getAllPrincipals())
            for (SessionInformation si : registry.getAllSessions(p, true)) registry.removeSessionInformation(si.getSessionId());
        long now = System.currentTimeMillis();
        String h = Passwords.hash(PASS);
        users.create(new UserRepo.NewUser("xkjt", "集团账号", "", h, Role.OPERATOR, true, List.of(), 20, false, false, ""), "test", now);
        users.create(new UserRepo.NewUser("zhang", "张双楼账号", "", h, Role.VIEWER, false, List.of(ZHANG), 2, true, false, ""), "test", now);
    }

    private MockHttpSession login(String username) throws Exception {
        Cookie xsrf = mvc.perform(get("/api/auth/me")).andReturn().getResponse().getCookie("XSRF-TOKEN");
        MvcResult r = mvc.perform(post("/api/auth/login")
                        .cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue())
                        .param("username", username).param("password", PASS))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    private static AqjkUser userAll() {
        return new AqjkUser(1L, "xkjt", "集团账号", Role.OPERATOR, true, Set.of(), 1L, 20, true, true, true, true);
    }

    @Test
    void 报警中心口径_孤儿不计入进行中与平均时长_窗口前进行中标记carried不虚增时段数() {
        AuthorizedMines scope = guard.resolve(userAll(), List.of(XINAN));
        String sCo = XINAN + "01MN000401";
        String sFan = XINAN + "01KG100101";

        // 1) 窗口前开始、此刻仍在进行的报警（carried=true，进行中可见但不计入时段新增 alarmCount）
        AlarmEvent carried = new AlarmEvent(sCo + "|001|2026-12-12 10:00:00", XINAN, sCo, "0004", SensorKind.CO,
                "001", NOW.minusHours(28), null, false, "轨道上山回风", "ppm", 38.0, 24.0);
        // 2) 窗口内相隔 60 秒反复两次（首页口径 180 秒合并为 1 次、repeatCount=2；raw=true 时拆成 2 条）
        AlarmEvent a1 = new AlarmEvent(sFan + "|001|2026-12-13 10:00:00", XINAN, sFan, "1001", null,
                "001", NOW.minusHours(4), NOW.minusHours(4).plusMinutes(5), true, "1#局扇", "", null, null);
        AlarmEvent a2 = new AlarmEvent(sFan + "|001|2026-12-13 10:06:00", XINAN, sFan, "1001", null,
                "001", NOW.minusHours(4).plusMinutes(6), NOW.minusHours(4).plusMinutes(10), true, "1#局扇", "", null, null);
        // 3) 未收到结束的老孤儿（不在 liveKeys 中且已超过 10 分钟）：标记 missingEnd=true，不算 ongoing，不拉高平均时长
        AlarmEvent orphan = new AlarmEvent(sFan + "|002|2026-12-13 08:00:00", XINAN, sFan, "1001", null,
                "002", NOW.minusHours(6), null, false, "1#局扇", "", null, null);

        AlarmCenterService.Query mergedQ = new AlarmCenterService.Query(
                NOW.minusHours(24), NOW, "alarm", null, null, "all", null, false, 1, 50);
        AlarmCenterService.AlarmCenterView merged = alarmCenter.assemble(
                scope, List.of(carried, a1, a2, orphan), Set.of(carried.key()), Map.of(), NOW, mergedQ, 1, 50, true);

        // carried 不计入 alarmCount；a1+a2 合成 1 次，orphan 计 1 次 → alarmCount = 2，ongoingCount = 1，unclosedCount = 1
        assertThat(merged.summary().ongoingCount()).isEqualTo(1);
        assertThat(merged.summary().unclosedCount()).isEqualTo(1);
        assertThat(merged.summary().alarmCount()).isEqualTo(2);
        assertThat(merged.summary().avgDurationSeconds()).isEqualTo(600L);
        assertThat(merged.items().get(0).key()).isEqualTo(carried.key());
        assertThat(merged.items().get(0).carried()).isTrue();
        assertThat(merged.items()).anySatisfy(r -> {
            assertThat(r.key()).isEqualTo(orphan.key());
            assertThat(r.missingEnd()).isTrue();
            assertThat(r.ongoing()).isFalse();
        });

        // 切换 raw=true（仅同时刻去重）：a1 与 a2 拆开，alarmCount 变为 3
        AlarmCenterService.Query rawQ = new AlarmCenterService.Query(
                NOW.minusHours(24), NOW, "alarm", null, null, "all", null, true, 1, 50);
        AlarmCenterService.AlarmCenterView rawView = alarmCenter.assemble(
                scope, List.of(carried, a1, a2, orphan), Set.of(carried.key()), Map.of(), NOW, rawQ, 1, 50, true);
        assertThat(rawView.summary().alarmCount()).isEqualTo(3);
        assertThat(rawView.analytics().byMine()).hasSize(1);
        assertThat(rawView.analytics().topSensors()).isNotEmpty();
    }

    @Test
    void 接口安全边界_单矿账号跨矿查单矿页或测点历史一律403_超时间跨度400() throws Exception {
        MockHttpSession sZhang = login("zhang");
        MockHttpSession sAll = login("xkjt");

        // zhang 只能看张双楼，不能看新安
        mvc.perform(get("/api/mines/" + XINAN + "/points").session(sZhang))
                .andExpect(status().isForbidden());

        // 测点历史按测点真实矿鉴权：拿新安测点编码查必须 403
        mvc.perform(get("/api/history").param("sensor", XINAN + "01MN000101").session(sZhang))
                .andExpect(status().isForbidden());

        // 测点历史跨度超过 30 天返回 400
        mvc.perform(get("/api/history")
                        .param("sensor", ZHANG + "01MN000101")
                        .param("from", "2026-10-01 00:00:00")
                        .param("to", "2026-12-13 00:00:00")
                        .session(sZhang))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        // 报警中心跨度超过 90 天返回 400
        mvc.perform(get("/api/alarms")
                        .param("from", "2026-08-01 00:00:00")
                        .param("to", "2026-12-13 00:00:00")
                        .session(sAll))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        // 报警中心按片区查询但账号无该片区权限返回 403
        mvc.perform(get("/api/alarms").param("region", "xj").session(sZhang))
                .andExpect(status().isForbidden());
    }
}
