package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.sensor;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.AuthJson;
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
    static final String XINAN = "620823009201", ZHANG = "620823009203", GJH = "610301006605", BGG = "620823009202";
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
        // 复核接口按近 7 天读取；测试库是可复用的 target 文件，不能让上一次运行的线索污染本次断言。
        j.update("DELETE FROM anomaly_review");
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
        users.create(new UserRepo.NewUser("gx", "", "", h, Role.VIEWER, false, List.of(GJH, XINAN), 2, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("adm", "", "", h, Role.ADMIN, false, List.of(), 1, true, false, ""), "test", now);
        users.create(new UserRepo.NewUser("aud", "", "", h, Role.AUDITOR, false, List.of(), 1, true, false, ""), "test", now);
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
    void 试算只准查授权单矿_未配置时不返回旧批次() throws Exception {
        var session = login("xinan");
        mvc.perform(get("/api/mine/gas-trial").session(session).param("mineCode",XINAN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mineCode").value(XINAN)).andExpect(jsonPath("$.batch").doesNotExist());
        mvc.perform(get("/api/mine/gas-trial").session(session).param("mineCode",ZHANG)).andExpect(status().isForbidden());
        mvc.perform(get("/api/mine/gas-trial").session(login("nomine")).param("mineCode",XINAN)).andExpect(status().isForbidden());
    }

    @Test
    void 复核线索按授权范围读取() throws Exception {
        var session = login("xinan");
        var now = LocalDateTime.now(com.xkjt.aqjk.oracle.DbTime.ZONE).minusMinutes(2);
        var store = new ReviewStore(db);
        store.save(List.of(new ReviewRules.Finding(XINAN, "s1", "本矿", "BREAKS", now, now, 5, "断线"),
                new ReviewRules.Finding(ZHANG, "s2", "他矿", "OVERS", now, now, 7, "超限")));
        mvc.perform(get("/api/reviews").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].mineCode").value(XINAN));
        mvc.perform(get("/api/reviews").session(session).param("mineCode", ZHANG)).andExpect(status().isForbidden());
        mvc.perform(get("/api/reviews").session(login("nomine"))).andExpect(status().isForbidden());
    }

    @Test
    void 报警中心_同库隔离_不允许混入未授权矿_限制九十天() throws Exception {
        var session = login("xinan");
        String from = "2026-12-10 01:00:10", to = "2026-12-11 01:00:10";
        var json = mvc.perform(get("/api/alarms").session(session).param("from", from).param("to", to))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.gapSeconds").value(180)).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        for (Mine mine : props.mines()) if (!XINAN.equals(mine.code())) assertNoMine(json, mine);
        mvc.perform(get("/api/alarms").session(session).param("mineCode", XINAN, ZHANG).param("from", from).param("to", to))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/alarms").session(session).param("from", "2026-09-12 01:00:09").param("to", to))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/alarms").session(login("gx")).param("mineCode", XINAN).param("raw", "true")
                .param("from", from).param("to", to)).andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.gapSeconds").value(0));
    }

    @Test
    void 历史_按矿与真实测点归属双重校验_限制时段() throws Exception {
        var session = login("xinan");
        String from = "2026-11-01 00:00:00", to = "2026-11-02 00:00:00";
        for (String mine : List.of(XINAN, ZHANG)) {
            mvc.perform(get("/api/mine/history").session(session).param("mineCode", mine)
                    .param("sensorCode", code(ZHANG, "0004", "A1")).param("from", from).param("to", to))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        for (String end : List.of(from, "2026-12-01 00:00:01", "2026-11-31 00:00:00", "2026-10-31 23:59:59")) {
            mvc.perform(get("/api/mine/history").session(session).param("mineCode", XINAN)
                    .param("sensorCode", code(XINAN, "0004", "A1")).param("from", from).param("to", end))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void 单矿测点_同库只返回所选矿_首页不带明细() throws Exception {
        var session = login("xinan");
        String json = mvc.perform(get("/api/mine/points").param("mineCode", XINAN).session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mineCode").value(XINAN))
                .andExpect(jsonPath("$.points.length()").value(1)).andExpect(jsonPath("$.points[0].level").value("alarm"))
                .andExpect(jsonPath("$.points[0].value").value(43.0)).andExpect(jsonPath("$.points[0].alarmMax").value(24.0))
                .andExpect(jsonPath("$.points[0].kind").value("co")).andExpect(jsonPath("$.points[0].unit").value("ppm"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        for (Mine m : props.mines()) if (!XINAN.equals(m.code())) assertNoMine(json, m);
        assertThat(screen(session)).doesNotContain("\"points\"");
        mvc.perform(get("/api/mine/points").param("mineCode", ZHANG).session(session)).andExpect(status().isForbidden());
    }

    @Test
    void 历史补点仅所选矿有效测点_同库其他矿和超出四点拒绝() throws Exception {
        var session = login("xinan");
        var sensor = code(XINAN, "0004", "A1");
        String json = mvc.perform(get("/api/mine/points").param("mineCode", XINAN).param("eventSensor", sensor).session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.historyEvents.*").isArray())
                .andExpect(jsonPath("$.historyEvents['" + sensor + "'].length()").value(1))
                .andExpect(jsonPath("$.historyEvents['" + sensor + "'][0].ongoing").value(true))
                .andExpect(jsonPath("$.historyEvents['" + sensor + "'][0].peak").value(43.0))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        for (Mine m : props.mines()) if (!XINAN.equals(m.code())) assertNoMine(json, m);
        mvc.perform(get("/api/mine/points").param("mineCode", XINAN).session(session)
                .param("eventSensor", sensor, code(ZHANG, "0004", "A1"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/mine/points").param("mineCode", XINAN).session(session)
                .param("eventSensor", sensor, sensor, sensor, sensor, sensor)).andExpect(status().isForbidden());
    }

    @Test
    void 没登录401_一个矿都没分的账号403() throws Exception {
        mvc.perform(get("/api/screen")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/screen").session(login("nomine"))).andExpect(status().isForbidden()); // 不悄悄给空的
    }

    /**
     * 管理员、审计员网页登录不了（只能用命令行），这里直接塞一个已登录的主体，看接口这一层也挡住（第十二轮 #2）。
     * 挡的有两道：{@code @RequireMineScope} 的角色检查、MineAccessGuard 对非业务角色给空（→ 403）；只去掉其中一道这个测试照样过（12-11 试过）。
     */
    @Test
    void 管理员审计员调首页接口403() throws Exception {
        for (String u : List.of("adm", "aud")) {
            AqjkUser a = AqjkUser.of(users.find(u), System.currentTimeMillis(), 90);
            // 库里管理员、审计员不许有矿；这里故意给"全部矿"，不让"没分矿"替角色检查挡
            AqjkUser p = new AqjkUser(a.id(), a.username(), a.displayName(), a.role(), true, a.mines(), a.tokenVersion(),
                    a.maxSessions(), a.generic(), a.enabled(), a.accountNonExpired(), a.credentialsNonExpired());
            mvc.perform(get("/api/briefs").with(authentication(new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()))))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/screen").with(authentication(new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()))))
                    .andExpect(status().isForbidden());
        }
    }

    /** 首页 10 秒一次的轮询不算"在用"（第十轮第 5 题第 3 条；AuthFlowTests 测的是 /api/auth/state，这里测 /api/screen）。 */
    @Test
    void 首页接口不续在用时间() throws Exception {
        MockHttpSession s = login("xkjt");
        long t = System.currentTimeMillis() - 29 * 60_000L;
        s.setAttribute(AuthJson.LAST_ACTIVE, t);
        mvc.perform(get("/api/screen").session(s)).andExpect(status().isOk());
        mvc.perform(get("/api/screen").session(s)).andExpect(status().isOk());
        assertThat(s.getAttribute(AuthJson.LAST_ACTIVE)).as("轮询不续").isEqualTo(t);
    }

    /** 同一份快照下几个账号轮流取：缓存按矿集合分开，谁也拿不到别人的（第十二轮 #2）。 */
    @Test
    void 几个账号轮流取_缓存不串() throws Exception {
        MockHttpSession all = login("xkjt"), zs = login("zhang"), xa = login("xinan");
        for (int round = 0; round < 2; round++) {
            assertThat(JsonPath.<List<String>>read(screen(all), "$.mines[*].code")).hasSize(11);
            assertThat(JsonPath.<List<String>>read(screen(zs), "$.mines[*].code")).containsExactly(ZHANG);
            assertThat(JsonPath.<List<String>>read(screen(xa), "$.mines[*].code")).containsExactly(XINAN);
        }
        assertThat(JsonPath.<Integer>read(screen(all), "$.kpi.alarmNow")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(screen(zs), "$.kpi.alarmNow")).isZero();
    }

    /** 单矿账号：几个汇总的数只有本矿的（不只是 JSON 里没有别的矿的名字，第十二轮 #2）。 */
    @Test
    void 单矿账号的汇总数只有本矿() throws Exception {
        String zs = screen(login("zhang"));
        assertThat(JsonPath.<Integer>read(zs, "$.kpi.minesTotal")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(zs, "$.kpi.minesOnline")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(zs, "$.kpi.sensors")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(zs, "$.kpi.alarmNow")).isZero();
        assertThat(JsonPath.<Integer>read(zs, "$.kpi.alarmToday")).isEqualTo(1); // 本矿那条局扇停
        assertThat(JsonPath.<List<Integer>>read(zs, "$.trend24h[*].alarm").stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);
        assertThat(JsonPath.<List<Integer>>read(zs, "$.sensorKinds[?(@.key=='co')].total")).containsExactly(1);
        assertThat(JsonPath.<List<String>>read(zs, "$.health[*].key")).containsExactly("sg");

        String xa = screen(login("xinan"));
        assertThat(JsonPath.<Integer>read(xa, "$.kpi.alarmNow")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(xa, "$.kpi.alarmToday")).isEqualTo(2); // 局扇停 + CO 超限
        assertThat(JsonPath.<List<Integer>>read(xa, "$.trend24h[*].alarm").stream().mapToInt(Integer::intValue).sum()).isEqualTo(2);
        assertThat(JsonPath.<List<Integer>>read(xa, "$.sensorKinds[?(@.key=='co')].total")).containsExactly(1);
        assertThat(JsonPath.<String>read(xa, "$.serverTime")).isNotNull();
        assertThat(JsonPath.<String>read(xa, "$.startedAt")).isNotNull();
    }

    /** 同片区只给了一部分矿（郭家河 + 新安，没有百贯沟）：片区那一行只加这两个，免得拿片区减出百贯沟（第十二轮 #2）。 */
    @Test
    void 同片区部分矿_片区只算授权的矿() throws Exception {
        String json = screen(login("gx"));
        assertThat(JsonPath.<List<String>>read(json, "$.regions[*].key")).containsExactly("sg");
        assertThat(JsonPath.<Integer>read(json, "$.regions[0].total")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(json, "$.regions[0].sensors")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(json, "$.regions[0].alarmToday")).isEqualTo(3);
        assertThat(JsonPath.<List<Integer>>read(json, "$.sensorKinds[?(@.key=='co')].regions[0].total")).containsExactly(2);
        for (Mine m : props.mines()) if (!m.code().equals(GJH) && !m.code().equals(XINAN)) assertNoMine(json, m);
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
                .andExpect(jsonPath("$.alarms[1].value").value("局部通风机停"))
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

    @Autowired BriefStore briefStore;
    @Test void 缺矿补取未发布时_目录和正文都保持上次发布范围() throws Exception {
        var day = BriefJob.latest(Instant.now());
        db.jdbc().update("DELETE FROM daily_brief");
        db.jdbc().update("DELETE FROM brief_mine_day");
        for (var m : props.mines()) if (m.code().equals(XINAN) || m.code().equals(ZHANG)) {
            var a = BriefFactsTest.sample(m.code(),m.code().equals(XINAN) ? 6789 : 2,3);
            briefStore.save(new BriefFacts.MineDay(day.toString(),m.code(),m.name(),m.db(),a.health(),a.alarms(),a.faults(),List.of(),List.of()));
        }
        long at = System.currentTimeMillis();
        briefStore.record(day,at+900000,4,1,at,java.util.Set.of(ZHANG),null);
        var one = login("xinan");
        var all = login("xkjt");
        mvc.perform(get("/api/briefs").session(one)).andExpect(jsonPath("$.dates").isEmpty()).andExpect(jsonPath("$.report").doesNotExist());
        mvc.perform(get("/api/briefs").session(all)).andExpect(jsonPath("$.report.mines").value(1))
                .andExpect(jsonPath("$.report.overview").value("报警2次，故障0次；未发生主备风机同停。"));
        briefStore.record(day,at+1800000,5,1,at+900000,java.util.Set.of(ZHANG,XINAN),null);
        mvc.perform(get("/api/briefs").session(one)).andExpect(jsonPath("$.dates.length()").value(1))
                .andExpect(jsonPath("$.report.overview").value("报警6789次，故障0次；未发生主备风机同停。"));
        mvc.perform(get("/api/briefs").session(all)).andExpect(jsonPath("$.report.mines").value(2))
                .andExpect(jsonPath("$.report.overview").value("报警6791次，故障0次；未发生主备风机同停。"));
    }

    @Test void 简报同库隔离_指定范围才重用全文_最多三十个自然日() throws Exception {
        var latest = BriefJob.latest(Instant.now());
        db.jdbc().update("DELETE FROM daily_brief");
        db.jdbc().update("DELETE FROM brief_mine_day");
        for (var date : List.of(latest, latest.minusDays(1), latest.minusDays(29), latest.minusDays(30))) {
            var rows = new java.util.ArrayList<BriefFacts.MineDay>();
            for (var m : props.mines()) {
                if (date.equals(latest.minusDays(1)) && !m.code().equals(ZHANG)) continue;
                var a = BriefFactsTest.sample(m.code(), m.code().equals(ZHANG) ? 9876 : 2, 3);
                rows.add(new BriefFacts.MineDay(date.toString(), m.code(), m.name(), m.db(), a.health(), a.alarms(), a.faults(), List.of(), List.of()));
            }
            rows.forEach(briefStore::save);
            var codes = rows.stream().map(BriefFacts.MineDay::code).collect(java.util.stream.Collectors.toSet());
            var text = BriefWriter.template(BriefWriter.prepare(rows));
            briefStore.record(date,0,0,0,System.currentTimeMillis(),codes,new BriefModel.Draft(text,true));
        }
        var user = login("xinan");
        String json = mvc.perform(get("/api/briefs").session(user)).andExpect(status().isOk())
                .andExpect(jsonPath("$.dates.length()").value(2)).andExpect(jsonPath("$.report.ai").value(false))
                .andExpect(jsonPath("$.report.mines").value(1)).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(json).contains("新安", XINAN, latest.minusDays(29).toString()).doesNotContain("张双楼", ZHANG, "9876", "郭家河", "health", "sg");
        mvc.perform(get("/api/briefs").session(user).param("date",latest.minusDays(1).toString())).andExpect(jsonPath("$.report").doesNotExist());
        mvc.perform(get("/api/briefs").session(login("xkjt"))).andExpect(jsonPath("$.report.ai").value(true));
        mvc.perform(get("/api/briefs").session(login("nomine"))).andExpect(status().isForbidden());
    }
}
