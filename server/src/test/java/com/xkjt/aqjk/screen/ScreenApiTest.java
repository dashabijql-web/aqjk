package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.sensor;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.xkjt.aqjk.auth.Passwords;
import com.xkjt.aqjk.auth.Role;
import com.xkjt.aqjk.auth.UserRepo;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * GET /api/screen 接口（A4）：真登录、真过滤。快照换成假的（每个矿都有测点和报警，矿名、全名、测点编码都会出现在 JSON 里），
 * 看单矿、片区账号拿到的 JSON 全文里有没有别的矿的东西（第十轮第 5 题第 6 条：重点新安和张双楼，同在陕甘库）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ScreenApiTest {

    static final String PASS = "Ab3$kQ9!mZ2w"; // 测试账号统一用这个（不是真密码）
    static final String XINAN = "620823009201", ZHANG = "620823009203";
    static final LocalDateTime NOW = t("2026-12-11 01:00:10");

    @TestConfiguration
    static class FakeSnapshots {
        /** 用配置里的 11 个矿造三个库的快照：每个矿一个 CO 测点、一条今天已结束的局扇停；新安另有一条进行中的 CO 超限。 */
        @Bean
        @Primary
        ScreenProjector fakeProjector(AqjkProperties props) {
            SnapshotBuilder b = new SnapshotBuilder(new SensorRules(props.rules()), CollectProperties.defaults());
            List<DbSnapshot> snaps = List.of("xj", "sg", "tg").stream().map(db -> {
                List<Mine> mines = props.mines().stream().filter(m -> m.db().equals(db)).toList();
                List<Sensor> sensors = new java.util.ArrayList<>();
                List<Alarm> alarms = new java.util.ArrayList<>();
                Map<String, LocalDateTime> seen = new HashMap<>();
                for (Mine m : mines) {
                    boolean hot = m.code().equals(XINAN);
                    sensors.add(sensor(m.code(), "0004", "A1", m.name() + "回风一氧化碳", hot ? 43.0 : 0.0, hot ? "001" : null,
                            hot ? 1 : 0, NOW.minusSeconds(30), 24.0));
                    alarms.add(alarm(m.code() + "f", code(m.code(), "1001", "F1"), "001", "2026-12-11 00:20:00", "2026-12-11 00:30:00", "x"));
                    if (hot) alarms.add(alarm("hot", code(m.code(), "0004", "A1"), "001", "2026-12-11 00:59:31", null, "x", 43.0));
                    seen.put(m.code(), NOW.minusSeconds(40));
                }
                AlarmBook book = new AlarmBook();
                book.replaceAll(alarms);
                Map<String, Sensor> byCode = new HashMap<>();
                for (Sensor s : sensors) byCode.put(s.code(), s);
                StatBook st = new StatBook();
                st.markLoaded();
                Part ok = Part.NEVER.ok(Instant.now());
                return b.build(new SnapshotBuilder.Input(db, db, 1, Instant.now(), NOW, mines, sensors, seen, seen,
                        book.events(byCode::get, new SensorRules(props.rules())), st, ok, ok, ok, ok));
            }).toList();
            return new ScreenProjector(() -> snaps, props);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired LocalDb db;
    @Autowired UserRepo users;
    @Autowired SessionRegistry registry;
    @Autowired AqjkProperties props;

    @BeforeEach
    void accounts() {
        var j = db.jdbc();
        j.update("DELETE FROM sys_user");
        j.update("DELETE FROM persistent_logins");
        j.update("DELETE FROM sys_login_lock");
        j.update("DELETE FROM sys_login_attempt");
        for (Object p : registry.getAllPrincipals())
            for (SessionInformation si : registry.getAllSessions(p, true)) registry.removeSessionInformation(si.getSessionId());
        long now = System.currentTimeMillis();
        String h = Passwords.hash(PASS);
        users.create(new UserRepo.NewUser("xkjt", "", "", h, Role.OPERATOR, true, List.of(), 20, false, false, ""), "test", now);
        users.create(new UserRepo.NewUser("zhang", "", "", h, Role.VIEWER, false, List.of(ZHANG), 2, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("xinan", "", "", h, Role.VIEWER, false, List.of(XINAN), 2, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("xjpq", "", "", h, Role.VIEWER, false,
                List.of("652201028630", "652923021494", "652923021507", "654226009814", "654226019550"), 2, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("nomine", "", "", h, Role.VIEWER, false, List.of(), 1, true, false, ""), "test", now);
    }

    private MockHttpSession login(String user) throws Exception {
        Cookie xsrf = mvc.perform(get("/api/auth/me")).andReturn().getResponse().getCookie("XSRF-TOKEN");
        MvcResult r = mvc.perform(post("/api/auth/login").cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue())
                .param("username", user).param("password", PASS)).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    private String screen(MockHttpSession s) throws Exception {
        return mvc.perform(get("/api/screen").session(s)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 这个矿的编码、简称、全称都不能出现在 JSON 里（测点编码以矿编码开头，一起挡住了）。 */
    private void assertNoMine(String json, Mine m) {
        assertThat(json).as("不能有 " + m.name() + " 的编码").doesNotContain(m.code());
        assertThat(json).as("不能有 " + m.name()).doesNotContain(m.name());
        if (m.fullName() != null) assertThat(json).as("不能有 " + m.fullName()).doesNotContain(m.fullName());
    }

    @Test
    void 没登录401_一个矿都没分的账号403() throws Exception {
        mvc.perform(get("/api/screen")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/screen").session(login("nomine"))).andExpect(status().isForbidden()); // 不悄悄给空的
    }

    @Test
    void 通用账号看全部11个矿() throws Exception {
        MockHttpSession s = login("xkjt");
        mvc.perform(get("/api/screen").session(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.mines.length()").value(11))
                .andExpect(jsonPath("$.regions.length()").value(4))
                .andExpect(jsonPath("$.kpi.alarmNow").value(1))
                .andExpect(jsonPath("$.kpi.alarmToday").value(12)) // 11 条局扇停 + 新安 CO 超限
                .andExpect(jsonPath("$.alarms[0].ongoing").value(true))
                .andExpect(jsonPath("$.alarms[0].gas").value("co"))
                .andExpect(jsonPath("$.alarms[0].value").value(43.0))
                .andExpect(jsonPath("$.alarms[1].value").value("停"))
                .andExpect(jsonPath("$.updateTime").value("2026-12-11 01:00:10"))
                .andExpect(jsonPath("$.health.length()").value(3));
    }

    @Test
    void 只看张双楼_JSON里没有新安和别的矿() throws Exception {
        String json = screen(login("zhang"));
        assertThat(json).contains(ZHANG, "张双楼", "徐州片区");
        for (Mine m : props.mines()) if (!m.code().equals(ZHANG)) assertNoMine(json, m);
        assertThat(json).doesNotContain("陕甘片区", "新疆片区", "托管矿井");
    }

    @Test
    void 只看新安_JSON里没有张双楼和别的矿() throws Exception {
        String json = screen(login("xinan"));
        assertThat(json).contains(XINAN, "新安", "陕甘片区", "\"ongoing\":true");
        for (Mine m : props.mines()) if (!m.code().equals(XINAN)) assertNoMine(json, m);
        assertThat(json).doesNotContain("徐州");
    }

    @Test
    void 新疆片区账号_只有新疆5个矿_只有新疆库的状态() throws Exception {
        MockHttpSession s = login("xjpq");
        String json = screen(s);
        for (Mine m : props.mines()) if (!m.db().equals("xj")) assertNoMine(json, m);
        mvc.perform(get("/api/screen").session(s)).andExpect(jsonPath("$.mines.length()").value(5))
                .andExpect(jsonPath("$.regions.length()").value(1))
                .andExpect(jsonPath("$.health.length()").value(1))
                .andExpect(jsonPath("$.health[0].key").value("xj"))
                .andExpect(jsonPath("$.kpi.alarmNow").value(0));
    }
}
