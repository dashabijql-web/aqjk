package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.YUHUA;
import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.sensor;
import static com.xkjt.aqjk.screen.Fx.switchSensor;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.Role;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.config.AqjkProperties.Region;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.ScreenView.AlarmRow;
import com.xkjt.aqjk.screen.ScreenView.MineRow;

/** 首页接口的投影（A4）：按矿重算、先挑矿再截、同一个"现在"、没取到是 null、报警行、缓存。 */
class ScreenProjectorTest {

    static final String ZHANG = "620823009203", HAMI = "652201028630";
    static final LocalDateTime NOW = t("2026-12-11 01:00:10");

    static final List<Mine> MINES = List.of(new Mine(HAMI, "哈密能源", "xj", "xj", "徐矿集团哈密能源有限公司"),
            new Mine(GJH, "郭家河", "sg", "sg", "陕西郭家河煤业有限责任公司"), new Mine(XINAN, "新安", "sg", "sg", "新安煤矿"),
            new Mine(ZHANG, "张双楼", "xz", "sg", "张双楼煤矿"), new Mine(YUHUA, "玉华", "tg", "tg", "玉华煤矿"));
    static final List<Region> REGIONS = List.of(new Region("xj", "新疆片区", "新疆"), new Region("sg", "陕甘片区", "陕甘"),
            new Region("xz", "徐州片区", "徐州"), new Region("tg", "托管矿井", "托管"));
    static final AqjkProperties PROPS = new AqjkProperties(null, Map.of(), MINES, Fx.rawRules(), REGIONS);

    private final SnapshotBuilder builder = new SnapshotBuilder(Fx.rules(), CollectProperties.defaults());

    /** 造一个库的快照：sensors / alarms 是 null 表示这类一次都没载入过。 */
    private DbSnapshot snap(String db, long version, LocalDateTime now, List<Sensor> sensors, List<Alarm> alarms) {
        List<Mine> mines = MINES.stream().filter(m -> m.db().equals(db)).toList();
        Map<String, LocalDateTime> seen = new HashMap<>();
        for (Mine m : mines) seen.put(m.code(), now.minusSeconds(40));
        AlarmBook b = new AlarmBook();
        if (alarms != null) b.replaceAll(alarms);
        Map<String, Sensor> byCode = new HashMap<>();
        if (sensors != null) for (Sensor s : sensors) byCode.put(s.code(), s);
        Part ok = Part.NEVER.ok(Instant.now());
        StatBook st = new StatBook();
        st.markLoaded();
        return builder.build(new SnapshotBuilder.Input(db, db + "库", version, Instant.now(), now, mines, sensors,
                sensors == null ? null : seen, sensors == null ? null : seen, alarms == null ? null : b.events(byCode::get, Fx.rules()),
                st, sensors == null ? Part.NEVER : ok, alarms == null ? Part.NEVER : ok, ok, ok));
    }

    private static Sensor co(String mine, String tail, double v, String warn, int status) {
        return sensor(mine, "0004", tail, "回风CO" + tail, v, warn, status, NOW.minusSeconds(30), 24.0);
    }

    private static AuthorizedMinesHolder only(String... codes) {
        return new AuthorizedMinesHolder(Set.of(codes));
    }

    /** 测 build 时直接给矿编码集合（通行证只有 MineAccessGuard 能发，接口那一层另有测试）。 */
    private record AuthorizedMinesHolder(Set<String> codes) {}

    private ScreenView view(List<DbSnapshot> snaps, AuthorizedMinesHolder am) {
        return new ScreenProjector(() -> snaps, PROPS).build(snaps, am.codes());
    }

    // ---------------- 按矿重算 ----------------

    @Test
    void 只看张双楼_汇总只加张双楼_片区只留徐州_没有别的矿的任何东西() {
        List<Sensor> sg = List.of(co(XINAN, "A1", 61, "001", 1), co(GJH, "A1", 0, null, 0), co(ZHANG, "A1", 3, null, 0));
        List<Alarm> al = List.of(alarm("1", code(XINAN, "0004", "A1"), "001", "2026-12-11 00:50:00", null, "x", 61.0),
                alarm("2", code(XINAN, "0004", "A2"), "004", "2026-12-11 00:10:00", "2026-12-11 00:11:00", "x"),
                alarm("3", code(ZHANG, "1001", "B1"), "002", "2026-12-11 00:20:00", "2026-12-11 00:40:00", "x"));
        List<DbSnapshot> snaps = List.of(snap("xj", 1, NOW, List.of(), List.of()), snap("sg", 1, NOW, sg, al),
                snap("tg", 1, NOW, List.of(), List.of()));
        ScreenView v = view(snaps, only(ZHANG));
        assertThat(v.mines()).extracting(MineRow::code).containsExactly(ZHANG);
        assertThat(v.kpi().minesTotal()).isEqualTo(1);
        assertThat(v.kpi().alarmNow()).isZero(); // 新安在超限，但不算
        assertThat(v.kpi().alarmToday()).isEqualTo(1);
        assertThat(v.regions()).extracting(ScreenView.RegionRow::key).containsExactly("xz");
        assertThat(v.sensorKinds().get(1).regions()).extracting(ScreenView.KindRegion::name).containsExactly("徐州");
        assertThat(v.sensorKinds().get(1).total()).isEqualTo(1);
        assertThat(v.alarms()).extracting(AlarmRow::mineCode).containsOnly(ZHANG);
        assertThat(v.trend24h().stream().mapToInt(ScreenView.HourRow::alarm).sum()).isEqualTo(1);
        assertThat(v.health()).extracting(ScreenView.DbHealth::key).containsExactly("sg");
        String all = v.toString();
        for (String s : List.of(XINAN, "新安", GJH, "郭家河", "陕西郭家河", HAMI, "哈密", YUHUA, "玉华", "陕甘片区", "新疆", "托管"))
            assertThat(all).as("不能出现 " + s).doesNotContain(s);

        ScreenView whole = view(snaps, only(HAMI, GJH, XINAN, ZHANG, YUHUA));
        assertThat(whole.kpi().alarmNow()).isEqualTo(1);
        assertThat(whole.regions()).extracting(ScreenView.RegionRow::key).containsExactly("xj", "sg", "xz", "tg");
        assertThat(whole.mines()).extracting(MineRow::status).containsExactly("normal", "normal", "alarm", "normal", "normal");
    }

    @Test
    void 已结束的先挑矿再截40条_按结束时间排() {
        List<Alarm> al = new ArrayList<>();
        for (int i = 0; i < 50; i++) // 新安 50 条，都比张双楼的结束得晚
            al.add(alarm("x" + i, code(XINAN, "1001", "F" + i), "001", "2026-12-11 00:00:00",
                    "2026-12-11 00:" + String.format("%02d", 10 + i % 40) + ":" + String.format("%02d", i), "x"));
        al.add(alarm("z1", code(ZHANG, "1001", "F1"), "001", "2026-12-10 20:00:00", "2026-12-10 23:00:00", "x")); // 开始早、结束晚
        al.add(alarm("z2", code(ZHANG, "1001", "F2"), "001", "2026-12-10 21:00:00", "2026-12-10 21:05:00", "x"));
        al.add(alarm("z3", code(ZHANG, "1001", "F3"), "007", "2026-12-10 22:00:00", "2026-12-10 22:03:00", "x")); // 标校不给
        List<DbSnapshot> snaps = List.of(snap("sg", 1, NOW, List.of(), al));
        ScreenView zs = view(snaps, only(ZHANG));
        assertThat(zs.alarms()).extracting(AlarmRow::address).containsExactly("地址z1", "地址z2");
        ScreenView both = view(snaps, only(XINAN, ZHANG));
        assertThat(both.alarms()).hasSize(ScreenProjector.ENDED_MAX).extracting(AlarmRow::mineCode).containsOnly(XINAN);
        assertThat(both.alarms().get(0).end()).isEqualTo("2026-12-11 00:49:39"); // 结束最晚的在前
    }

    @Test
    void 超限加断电同一时刻合成一条_超限为主() {
        String c = code(XINAN, "0004", "A1");
        List<Alarm> al = List.of(alarm("1", c, "002", "2026-12-11 00:30:00", "2026-12-11 00:40:00", "x"),
                alarm("2", c, "001", "2026-12-11 00:30:00", "2026-12-11 00:41:00", "x", 289.0));
        List<Sensor> s = List.of(co(XINAN, "A1", 0, null, 0));
        ScreenView v = view(List.of(snap("sg", 1, NOW, s, al)), only(XINAN));
        assertThat(v.alarms()).hasSize(1);
        AlarmRow r = v.alarms().get(0);
        assertThat(r.type()).isEqualTo("001");
        assertThat(r.companions()).containsExactly("002");
        assertThat(r.value()).isEqualTo(289.0); // 已结束的模拟量给报警期间最大值
        assertThat(r.seconds()).isEqualTo(660L);
        assertThat(r.gas()).isEqualTo("co");
        assertThat(r.unit()).isEqualTo("ppm"); // 报警表单位是空的，按类型补
        assertThat(r.alarmValue()).isEqualTo(24.0);
        assertThat(v.kpi().alarmToday()).isEqualTo(1); // 计数也是一次
    }

    // ---------------- 报警行 ----------------

    @Test
    void 进行中的报警行_开关量按标准B2给读数的文字_模拟量用此刻读数() {
        Sensor fan = switchSensor(XINAN, "1001", "F1", "掘进面局扇", "0", "002", 2, NOW.minusSeconds(20), "开", "关");
        Sensor coS = co(XINAN, "A1", 43, "001", 1);
        Sensor door = switchSensor(XINAN, "1002", "D1", "风门", "1", "004", 128, NOW.minusSeconds(20), "开", "关");
        List<Alarm> al = List.of(alarm("1", fan.code(), "002", "2026-12-11 00:55:00", null, "x"),
                alarm("2", coS.code(), "001", "2026-12-11 00:59:31", null, "x", 43.0),
                alarm("3", door.code(), "004", "2026-12-11 00:58:00", null, "x"));
        ScreenView v = view(List.of(snap("sg", 1, NOW, List.of(fan, coS, door), al)), only(XINAN));
        Map<String, AlarmRow> by = new HashMap<>();
        for (AlarmRow r : v.alarms()) by.put(r.sensorType(), r);
        assertThat(by.get("1001").value()).isEqualTo("停"); // 局扇读数 0 按标准是"停"（不用测点自己写的"关"）
        assertThat(by.get("1001").sensorName()).isEqualTo("局部通风机");
        assertThat(by.get("1001").unit()).isEmpty();
        assertThat(by.get("1001").alarmValue()).isNull();
        assertThat(by.get("0004").value()).isEqualTo(43.0);
        assertThat(by.get("0004").ongoing()).isTrue();
        assertThat(by.get("0004").end()).isNull();
        assertThat(by.get("1002").value()).isNull(); // 断线不给读数
        assertThat(by.get("1002").level()).isEqualTo("fault");
        assertThat(v.alarms().get(0).start()).isEqualTo("2026-12-11 00:59:31"); // 进行中按开始时间新的在前
        MineRow m = v.mines().get(0);
        assertThat(m.alarmNow()).isEqualTo(2);
        assertThat(m.faultNow()).isEqualTo(1);
        assertThat(m.status()).isEqualTo("alarm");
    }

    @Test
    void 已结束的开关量按类型给报警文字_玉华0044算甲烷_别的矿0044是氨气() {
        List<Alarm> al = List.of(alarm("1", code(XINAN, "1003", "W1"), "001", "2026-12-11 00:10:00", "2026-12-11 00:12:00", "x"),
                alarm("2", code(XINAN, "0044", "N1"), "001", "2026-12-11 00:20:00", "2026-12-11 00:21:00", "x", 30.0));
        List<Alarm> tg = List.of(alarm("3", code(YUHUA, "0044", "L1"), "001", "2026-12-11 00:30:00", "2026-12-11 00:31:00", "x", 0.9));
        ScreenView v = view(List.of(snap("sg", 1, NOW, List.of(), al), snap("tg", 1, NOW, List.of(), tg)), only(XINAN, YUHUA));
        Map<String, AlarmRow> by = new HashMap<>();
        for (AlarmRow r : v.alarms()) by.put(r.address(), r);
        assertThat(by.get("地址1").value()).isEqualTo("无风");
        assertThat(by.get("地址1").sensorName()).isEqualTo("风筒");
        assertThat(by.get("地址2").sensorName()).isEqualTo("氨气");
        assertThat(by.get("地址2").gas()).isNull();
        assertThat(by.get("地址3").sensorName()).isEqualTo("甲烷");
        assertThat(by.get("地址3").gas()).isEqualTo("ch4");
        assertThat(by.get("地址3").unit()).isEmpty(); // 0044 标准里是氨气，单位不猜（真库里报警表有单位）
    }

    // ---------------- 没取到是 null ----------------

    @Test
    void 没载入过的是null_不当成0_相加时跳过() {
        List<Sensor> sg = List.of(co(XINAN, "A1", 0, null, 0));
        List<DbSnapshot> snaps = List.of(snap("xj", 1, NOW, null, null), // 新疆库从启动起就连不上
                snap("sg", 1, NOW, sg, null), // 陕甘库实时有、报警没载入
                snap("tg", 1, NOW, List.of(), List.of()));
        ScreenView v = view(snaps, only(HAMI, XINAN, YUHUA));
        MineRow hami = v.mines().get(0), xinan = v.mines().get(1), yuhua = v.mines().get(2);
        assertThat(hami.status()).isEqualTo("unknown");
        assertThat(hami.sensors()).isNull();
        assertThat(hami.alarmToday()).isNull();
        assertThat(hami.lastTime()).isNull();
        assertThat(hami.ch4Trend()).hasSize(24).containsOnlyNulls();
        assertThat(xinan.status()).isEqualTo("unknown");
        assertThat(xinan.sensors()).isEqualTo(1);
        assertThat(xinan.alarmNow()).isNull();
        assertThat(xinan.coAlarm24h()).isNull();
        assertThat(yuhua.status()).isEqualTo("normal");
        assertThat(yuhua.alarmToday()).isZero();
        assertThat(v.kpi().minesOnline()).isEqualTo(1);
        assertThat(v.kpi().sensors()).isEqualTo(1);
        assertThat(v.sensorKinds().get(0).mines().get(0).total()).isNull();
        assertThat(v.health()).extracting(ScreenView.DbHealth::dataTime).containsExactly(null, "2026-12-11 01:00:10",
                "2026-12-11 01:00:10");
        assertThat(v.health().get(0).realtime().loaded()).isFalse();
        assertThat(v.health().get(1).alarms().loaded()).isFalse();
    }

    // ---------------- 同一个"现在" ----------------

    @Test
    void 三个库用同一个现在_取最晚的_曲线按整点对齐() {
        LocalDateTime xjNow = t("2026-12-11 00:59:50"); // 新疆库还在 0 点那一小时
        List<Sensor> xj = List.of(co(HAMI, "A1", 5, null, 0));
        DbSnapshot x = snap("xj", 1, xjNow, xj, List.of());
        DbSnapshot s = snap("sg", 1, NOW, List.of(), List.of());
        ScreenView v = view(List.of(x, s), only(HAMI, XINAN));
        assertThat(v.updateTime()).isEqualTo("2026-12-11 01:00:10");
        List<Double> raw = x.mines().get(HAMI).coTrend(), got = v.mines().get(0).coTrend();
        assertThat(raw.get(23)).isEqualTo(5.0); // 快照里：此刻读数补在 0 点那个点上
        assertThat(got.get(22)).isEqualTo(5.0); // 对齐到 1 点：往前挪一格
        assertThat(got.get(23)).isNull();
        assertThat(v.trend24h().get(23).hour()).isEqualTo("01时");

        // 一个库实时从没成功过：它的本机时钟不参与
        DbSnapshot never = snap("tg", 1, t("2026-12-11 03:00:00"), null, null);
        assertThat(ScreenProjector.commonNow(List.of(x, never))).isEqualTo(xjNow);
        assertThat(ScreenProjector.commonNow(List.of(never))).isEqualTo(t("2026-12-11 03:00:00"));
    }

    // ---------------- 通行证、缓存 ----------------

    @Test
    void 通行证只有MineAccessGuard能发_按版本和矿集合缓存() {
        DbSnapshot[] cur = { snap("sg", 1, NOW, List.of(), List.of()) };
        ScreenProjector p = new ScreenProjector(() -> List.of(cur[0]), PROPS);
        MineAccessGuard guard = new MineAccessGuard(PROPS);
        AqjkUser zs = user(Set.of(ZHANG)), xa = user(Set.of(XINAN));
        ScreenView a = p.project(guard.resolve(zs, null));
        assertThat(p.project(guard.resolve(zs, null))).isSameAs(a);
        assertThat(p.project(guard.resolve(xa, null)).mines()).extracting(MineRow::code).containsExactly(XINAN);
        cur[0] = snap("sg", 2, NOW.plusSeconds(10), List.of(), List.of());
        ScreenView b = p.project(guard.resolve(zs, null));
        assertThat(b).isNotSameAs(a);
        assertThat(b.updateTime()).isEqualTo("2026-12-11 01:00:20");
        assertThatThrownBy(() -> new ScreenProjector(() -> List.of(), new AqjkProperties(null, Map.of(), MINES, Fx.rawRules(),
                List.of(new Region("xj", "新疆片区", "新疆"))))).hasMessageContaining("不在 aqjk.regions 里");
    }

    private static AqjkUser user(Set<String> mines) {
        return new AqjkUser(1, "u", "", Role.VIEWER, false, mines, 1, 2, false, true, true, true);
    }
}
