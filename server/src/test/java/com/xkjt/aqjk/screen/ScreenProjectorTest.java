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
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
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
import com.xkjt.aqjk.oracle.DbTime;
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
        return snap(db, version, now, sensors, alarms, Map.of());
    }

    /** lastSeen：这几个矿最后一次看到在动的时刻（别的矿 40 秒前）。 */
    private DbSnapshot snap(String db, long version, LocalDateTime now, List<Sensor> sensors, List<Alarm> alarms,
            Map<String, LocalDateTime> lastSeen) {
        List<Mine> mines = MINES.stream().filter(m -> m.db().equals(db)).toList();
        Map<String, LocalDateTime> seen = new HashMap<>();
        for (Mine m : mines) seen.put(m.code(), lastSeen.getOrDefault(m.code(), now.minusSeconds(40)));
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
        assertThat(v.kpi().minesOnline()).isEqualTo(1);
        assertThat(v.kpi().sensors()).isEqualTo(1); // 只有张双楼那个测点
        assertThat(v.regions().get(0).total()).isEqualTo(1);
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
        assertThat(by.get("1001").value()).isEqualTo("停"); // 读数列显示当前 0/1 状态文字；报警类型列显示真实报警状态词
        assertThat(by.get("1001").sensorName()).isEqualTo("局部通风机");
        assertThat(by.get("1001").typeName()).isEqualTo("断电");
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
        assertThat(by.get("地址1").value()).isEqualTo("风筒无风");
        assertThat(by.get("地址1").typeName()).isEqualTo("风筒无风");
        assertThat(by.get("地址1").sensorName()).isEqualTo("风筒");
        assertThat(by.get("地址2").sensorName()).isEqualTo("氨气");
        assertThat(by.get("地址2").gas()).isNull();
        assertThat(by.get("地址3").sensorName()).isEqualTo("甲烷");
        assertThat(by.get("地址3").gas()).isEqualTo("ch4");
        assertThat(by.get("地址3").unit()).isEqualTo("%CH4"); // 0044 标准里是氨气，按类型补不出来；按气体补（第十二轮 #7）
        assertThat(by.get("地址2").unit()).isEmpty(); // 别的矿的 0044 是氨气，标准里没写单位，不猜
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
        // 在线只看实时：新安报警没载入、状态 unknown，但实时好好的，算在线（第十二轮 #5）
        assertThat(v.kpi().minesOnline()).isEqualTo(2);
        assertThat(v.kpi().sensors()).isEqualTo(1);
        assertThat(v.kpi().alarmNow()).isZero(); // 只有玉华的报警载入了
        assertThat(v.sensorKinds().get(0).mines().get(0).total()).isNull();
        // 新疆片区：实时、报警都没取到 → 数是 null，不是 0（第十二轮 #4）
        ScreenView.RegionRow xj = v.regions().get(0), sgRow = v.regions().get(1);
        assertThat(xj.key()).isEqualTo("xj");
        assertThat(xj.total()).isEqualTo(1);
        assertThat(xj.online()).isNull();
        assertThat(xj.sensors()).isNull();
        assertThat(xj.alarmNow()).isNull();
        assertThat(xj.alarmToday()).isNull();
        assertThat(sgRow.online()).isEqualTo(1);
        assertThat(sgRow.sensors()).isEqualTo(1);
        assertThat(sgRow.alarmNow()).isNull(); // 陕甘库报警没载入
        assertThat(v.sensorKinds().get(1).regions().get(0).total()).isNull(); // CO 那一类的新疆
        assertThat(v.sensorKinds().get(1).regions().get(1).total()).isEqualTo(1);
        assertThat(hami.gasBeforeOffline()).isNull();
        assertThat(yuhua.gasBeforeOffline()).isEmpty();
        assertThat(xinan.coTrendAlarm()).isEqualTo(24.0); // 报警没载入：用此刻最高那个测点的报警值（第十二轮 #8）
        assertThat(v.health()).extracting(ScreenView.DbHealth::dataTime).containsExactly(null, "2026-12-11 01:00:10",
                "2026-12-11 01:00:10");
        assertThat(v.health().get(0).realtime().loaded()).isFalse();
        assertThat(v.health().get(1).alarms().loaded()).isFalse();
    }

    @Test
    void 一个都没取到_汇总是null_逐小时的数也是null() {
        List<DbSnapshot> snaps = List.of(snap("xj", 1, NOW, null, null), snap("sg", 1, NOW, null, null));
        ScreenView v = view(snaps, only(HAMI, XINAN, ZHANG));
        ScreenView.Kpi k = v.kpi();
        assertThat(k.minesTotal()).isEqualTo(3);
        assertThat(List.of(k)).extracting(ScreenView.Kpi::minesOnline, ScreenView.Kpi::sensors, ScreenView.Kpi::sensorsOnline,
                ScreenView.Kpi::stations, ScreenView.Kpi::alarmNow, ScreenView.Kpi::faultNow, ScreenView.Kpi::alarmToday,
                ScreenView.Kpi::faultToday, ScreenView.Kpi::alarmYesterday)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(null, null, null, null, null, null, null, null, null));
        assertThat(v.regions()).extracting(ScreenView.RegionRow::online).containsOnlyNulls();
        assertThat(v.sensorKinds()).extracting(ScreenView.KindRow::total).containsOnlyNulls();
        assertThat(v.trend24h()).hasSize(24).extracting(ScreenView.HourRow::alarm).containsOnlyNulls();
        assertThat(v.trend24h()).extracting(ScreenView.HourRow::faultPrev).containsOnlyNulls();
        assertThat(v.trend24h().get(23).hour()).isEqualTo("01时"); // 小时照给
        assertThat(v.mines()).extracting(MineRow::status).containsOnly("unknown");
        assertThat(v.mines()).extracting(MineRow::coTrendAlarm).containsOnlyNulls();

        // 实时载入了、报警全没载入：在线照算，报警相关的是 null
        List<Sensor> sg = List.of(co(XINAN, "A1", 0, null, 0));
        ScreenView half = view(List.of(snap("sg", 1, NOW, sg, null)), only(XINAN, ZHANG));
        assertThat(half.kpi().minesOnline()).isEqualTo(2);
        assertThat(half.kpi().alarmNow()).isNull();
        assertThat(half.kpi().alarmYesterday()).isNull();
        assertThat(half.trend24h()).extracting(ScreenView.HourRow::alarm).containsOnlyNulls();
        assertThat(half.regions()).extracting(ScreenView.RegionRow::online).containsExactly(1, 1);
    }

    // ---------------- 第十二轮补的口径 ----------------

    @Test
    void 进行中的气体报警给此刻读数_含馈电异常_已结束的馈电异常不给_单位按气体补() {
        Sensor ch4 = sensor(XINAN, "0001", "M1", "回风甲烷", 0.62, "003", 0, NOW.minusSeconds(20), 1.0);
        List<Alarm> al = List.of(alarm("1", ch4.code(), "003", "2026-12-11 00:58:00", null, "x", 0.0),
                alarm("2", ch4.code(), "003", "2026-12-11 00:10:00", "2026-12-11 00:20:00", "x", 0.0));
        ScreenView v = view(List.of(snap("sg", 1, NOW, List.of(ch4), al)), only(XINAN));
        AlarmRow live = v.alarms().get(0), ended = v.alarms().get(1);
        assertThat(live.ongoing()).isTrue();
        assertThat(live.type()).isEqualTo("003");
        assertThat(live.gas()).isEqualTo("ch4");
        assertThat(live.value()).isEqualTo(0.62); // 此刻读数，不是报警期间最大值 0
        assertThat(live.unit()).isEqualTo("%CH4");
        assertThat(ended.ongoing()).isFalse();
        assertThat(ended.value()).isNull(); // 已结束的馈电异常：MAX_VALUE 查库全是 0，没意义

        // 负的零漂归 0（第十三轮 #7）
        Sensor neg = sensor(XINAN, "0001", "M2", "回风甲烷2", -0.02, "003", 0, NOW.minusSeconds(20), 1.0);
        ScreenView w = view(List.of(snap("sg", 1, NOW, List.of(neg),
                List.of(alarm("3", neg.code(), "003", "2026-12-11 00:58:00", null, "x", 0.0)))), only(XINAN));
        assertThat(w.alarms().get(0).value()).isEqualTo(0.0);
        assertThat(v.mines().get(0).status()).isEqualTo("alarm");
    }

    @Test
    void 巡视卡CO报警线_只认大于0的报警值() {
        Sensor zero = sensor(XINAN, "0004", "Z1", "回风CO", 30.0, "001", 1, NOW.minusSeconds(30), 0.0); // 报警值误填 0
        List<Alarm> al = List.of(alarm("1", zero.code(), "001", "2026-12-11 00:50:00", null, "x", 30.0));
        ScreenView v = view(List.of(snap("sg", 1, NOW, List.of(zero), al)), only(XINAN));
        assertThat(v.mines().get(0).coTrendAlarm()).isNull(); // 以前是 0.0（画一条贴地的报警线）

        Sensor ok = sensor(XINAN, "0004", "A1", "回风CO", 35.0, null, 0, NOW.minusSeconds(30), 24.0); // 此刻最高、报警值 24
        ScreenView w = view(List.of(snap("sg", 1, NOW, List.of(zero, ok), al)), only(XINAN));
        assertThat(w.mines().get(0).coTrendAlarm()).isEqualTo(24.0); // 峰值那次的报警值是 0，退回此刻最高那个测点的
    }

    @Test
    void 离线矿给离线前没恢复的气体报警() {
        Sensor coS = co(XINAN, "A1", 61, "001", 1);
        List<Alarm> al = List.of(alarm("1", coS.code(), "001", "2026-12-11 00:40:00", null, "x", 61.0));
        DbSnapshot s = snap("sg", 1, NOW, List.of(coS, co(GJH, "A1", 0, null, 0)), al, Map.of(XINAN, NOW.minusMinutes(15)));
        ScreenView v = view(List.of(s), only(XINAN, GJH));
        MineRow xinan = v.mines().stream().filter(m -> m.code().equals(XINAN)).findFirst().orElseThrow();
        MineRow gjh = v.mines().stream().filter(m -> m.code().equals(GJH)).findFirst().orElseThrow();
        assertThat(xinan.status()).isEqualTo("offline");
        assertThat(xinan.gasBeforeOffline()).hasSize(1);
        AlarmRow r = xinan.gasBeforeOffline().get(0);
        assertThat(r.gas()).isEqualTo("co");
        assertThat(r.value()).isEqualTo(61.0);
        assertThat(r.mineCode()).isEqualTo(XINAN);
        assertThat(xinan.alarmNow()).isZero(); // 离线矿不算进行中
        assertThat(gjh.gasBeforeOffline()).isEmpty();
        assertThat(v.kpi().minesOnline()).isEqualTo(1);
    }

    @Test
    void 反复报的按配置合并_KPI带原始条数_填0回到原口径_3点7b() {
        String fan = code(ZHANG, "1001", "B1"), fan2 = code(XINAN, "1001", "B2");
        List<Alarm> al = List.of(alarm("1", fan, "001", "2026-12-11 00:20:00", "2026-12-11 00:20:10", "x"),
                alarm("2", fan, "001", "2026-12-11 00:21:00", "2026-12-11 00:21:10", "x"),
                alarm("3", fan, "001", "2026-12-11 00:22:00", "2026-12-11 00:22:10", "x"),
                alarm("4", fan, "004", "2026-12-11 00:30:00", "2026-12-11 00:30:10", "x"),
                alarm("5", fan, "004", "2026-12-11 00:31:00", "2026-12-11 00:31:10", "x"),
                alarm("6", fan2, "001", "2026-12-11 00:21:30", "2026-12-11 00:21:40", "x")); // 别的测点不并
        List<DbSnapshot> snaps = List.of(snap("sg", 1, NOW, List.of(), al));
        Set<String> codes = Set.of(ZHANG, XINAN);
        Clock clock = Clock.systemDefaultZone();

        ScreenView v = new ScreenProjector(() -> snaps, PROPS, clock, TallyProperties.defaults()).build(snaps, codes);
        assertThat(v.kpi().alarmToday()).isEqualTo(2);
        assertThat(v.kpi().alarmTodayRaw()).isEqualTo(4);
        assertThat(v.kpi().faultToday()).isEqualTo(1);
        assertThat(v.kpi().faultTodayRaw()).isEqualTo(2);
        assertThat(v.mines()).extracting(MineRow::alarmToday).containsExactly(1, 1); // 新安、张双楼各一次
        assertThat(v.regions().stream().mapToInt(ScreenView.RegionRow::alarmToday).sum()).isEqualTo(2);
        assertThat(v.trend24h().stream().mapToInt(ScreenView.HourRow::alarm).sum()).isEqualTo(2);
        // 列表和计数同一个口径（3.10）：张双楼那台局扇停一行"反复 3 次"、断线一行"反复 2 次"，新安的单独一行
        assertThat(v.alarms()).extracting(AlarmRow::mineName, AlarmRow::type, AlarmRow::repeatCount, AlarmRow::firstStart, AlarmRow::start,
                AlarmRow::end, AlarmRow::seconds).containsExactly(
                        tuple("张双楼", "004", 2, "2026-12-11 00:30:00", "2026-12-11 00:31:00", "2026-12-11 00:31:10", 20L),
                        tuple("张双楼", "001", 3, "2026-12-11 00:20:00", "2026-12-11 00:22:00", "2026-12-11 00:22:10", 30L),
                        tuple("新安", "001", 1, "2026-12-11 00:21:30", "2026-12-11 00:21:30", "2026-12-11 00:21:40", 10L));
        assertThat(v.alarms()).extracting(AlarmRow::source).containsOnly("MINE");
        assertThat(v.kpi().alarmTodayPlatform()).isZero();

        ScreenView off = new ScreenProjector(() -> snaps, PROPS, clock, new TallyProperties(0, false)).build(snaps, codes);
        assertThat(off.kpi().alarmToday()).isEqualTo(4);
        assertThat(off.kpi().alarmTodayRaw()).isEqualTo(4);
        assertThat(off.kpi().faultToday()).isEqualTo(2);
        assertThat(off.trend24h().stream().mapToInt(ScreenView.HourRow::alarm).sum()).isEqualTo(4);
        assertThat(off.alarms()).hasSize(6).extracting(AlarmRow::repeatCount).containsOnly(1);
    }

    @Test
    void 报警没载入_原始条数也是null() {
        List<DbSnapshot> snaps = List.of(snap("sg", 1, NOW, List.of(), null));
        ScreenView v = view(snaps, only(XINAN));
        assertThat(v.kpi().alarmToday()).isNull();
        assertThat(v.kpi().alarmTodayRaw()).isNull();
        assertThat(v.kpi().alarmTodayPlatform()).isNull();
        assertThat(v.kpi().faultTodayRaw()).isNull();
    }

    @Test
    void 持续两天多的长报警刚恢复_进最近恢复_不算今天的() {
        String c = code(XINAN, "1001", "F1");
        List<Alarm> al = List.of(alarm("1", c, "004", "2026-12-08 08:00:00", "2026-12-11 00:30:00", "x"));
        ScreenView v = view(List.of(snap("sg", 1, NOW, List.of(), al)), only(XINAN));
        assertThat(v.alarms()).hasSize(1);
        assertThat(v.alarms().get(0).end()).isEqualTo("2026-12-11 00:30:00");
        assertThat(v.alarms().get(0).ongoing()).isFalse();
        assertThat(v.kpi().faultToday()).isZero(); // 按开始时间算，3 天前开始的不算今天
    }

    @Test
    void 分站电源直流供电算故障_不算报警_用户12月11日定() {
        Sensor pw = switchSensor(YUHUA, "4002", "P1", "1411辅助进风巷口", "2", "001", 0, NOW.minusSeconds(20), null, null);
        List<Alarm> al = List.of(alarm("1", pw.code(), "001", "2026-12-11 00:50:00", null, "x"),
                alarm("2", code(YUHUA, "4002", "P2"), "001", "2026-12-11 00:10:00", "2026-12-11 00:12:00", "x"));
        ScreenView v = view(List.of(snap("tg", 1, NOW, List.of(pw), al)), only(YUHUA));
        MineRow m = v.mines().get(0);
        assertThat(m.status()).isEqualTo("fault");
        assertThat(m.alarmNow()).isZero();
        assertThat(m.faultNow()).isEqualTo(1);
        assertThat(m.alarmToday()).isZero();
        assertThat(m.faultToday()).isEqualTo(2);
        assertThat(v.kpi().alarmNow()).isZero();
        assertThat(v.trend24h().stream().mapToInt(ScreenView.HourRow::alarm).sum()).isZero();
        assertThat(v.trend24h().stream().mapToInt(ScreenView.HourRow::fault).sum()).isEqualTo(2);
        for (AlarmRow r : v.alarms()) {
            assertThat(r.level()).isEqualTo("fault");
            assertThat(r.typeName()).isEqualTo("供电异常");
            assertThat(r.value()).isEqualTo("直流供电");
        }
        assertThat(v.alarms()).extracting(AlarmRow::ongoing).containsExactly(true, false);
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
        assertThat(p.project(guard.resolve(zs, null)).mines()).isSameAs(a.mines()); // 缓存里那份，只换了 serverTime
        assertThat(p.project(guard.resolve(xa, null)).mines()).extracting(MineRow::code).containsExactly(XINAN);
        cur[0] = snap("sg", 2, NOW.plusSeconds(10), List.of(), List.of());
        ScreenView b = p.project(guard.resolve(zs, null));
        assertThat(b.mines()).isNotSameAs(a.mines());
        assertThat(b.updateTime()).isEqualTo("2026-12-11 01:00:20");
        assertThatThrownBy(() -> new ScreenProjector(() -> List.of(), new AqjkProperties(null, Map.of(), MINES, Fx.rawRules(),
                List.of(new Region("xj", "新疆片区", "新疆"))))).hasMessageContaining("不在 aqjk.regions 里");
    }

    @Test
    void serverTime每次现取不进缓存_startedAt是启动时刻() {
        DbSnapshot s = snap("sg", 1, NOW, List.of(), List.of());
        Instant[] at = { Instant.parse("2026-12-10T17:00:00Z") }; // 台北 / 北京 12-11 01:00:00
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return DbTime.ZONE; }
            @Override public Clock withZone(java.time.ZoneId z) { return this; }
            @Override public Instant instant() { return at[0]; }
        };
        ScreenProjector p = new ScreenProjector(() -> List.of(s), PROPS, clock);
        MineAccessGuard guard = new MineAccessGuard(PROPS);
        AqjkUser zs = user(Set.of(ZHANG));
        at[0] = at[0].plusSeconds(30);
        ScreenView a = p.project(guard.resolve(zs, null));
        assertThat(a.startedAt()).isEqualTo("2026-12-11 01:00:00");
        assertThat(a.serverTime()).isEqualTo("2026-12-11 01:00:30");
        at[0] = at[0].plusSeconds(25).plusMillis(700);
        ScreenView b = p.project(guard.resolve(zs, null));
        assertThat(b.serverTime()).isEqualTo("2026-12-11 01:00:55"); // 快照没变、命中缓存，serverTime 照样是这一刻的
        assertThat(b.mines()).isSameAs(a.mines());
        assertThat(b.startedAt()).isEqualTo(a.startedAt());
        assertThat(p.cached(Set.of(ZHANG)).serverTime()).isNull(); // 缓存里的那份不带
    }

    @Test
    void 缓存只往新版本换_迟到的旧快照不回写() {
        DbSnapshot v1 = snap("sg", 1, NOW, List.of(), List.of()), v2 = snap("sg", 2, NOW.plusSeconds(10), List.of(), List.of());
        DbSnapshot[] cur = { v2 };
        ScreenProjector p = new ScreenProjector(() -> List.of(cur[0]), PROPS);
        Set<String> k = Set.of(ZHANG);
        ScreenView a = p.cached(k);
        cur[0] = v1; // 迟到的线程拿着旧快照来
        ScreenView old = p.cached(k);
        assertThat(old).isNotSameAs(a);
        assertThat(old.updateTime()).isEqualTo("2026-12-11 01:00:10"); // 照旧快照算给它
        cur[0] = v2;
        assertThat(p.cached(k)).as("缓存还是新版本那份").isSameAs(a);

        assertThat(ScreenProjector.isNewer(List.of(2L, 1L, 1L), List.of())).isTrue();
        assertThat(ScreenProjector.isNewer(List.of(2L, 2L, 1L), List.of(2L, 1L, 1L))).isTrue();
        assertThat(ScreenProjector.isNewer(List.of(2L, 1L, 1L), List.of(2L, 2L, 1L))).isFalse();
        assertThat(ScreenProjector.isNewer(List.of(3L, 1L, 1L), List.of(2L, 2L, 1L))).isFalse(); // 一个新一个旧：不比，不缓存
        assertThat(ScreenProjector.isNewer(List.of(2L, 1L), List.of(2L, 1L))).isFalse();
        assertThat(ScreenProjector.isNewer(List.of(0L, 1L), List.of(-1L, 1L))).isTrue(); // 库的快照从没有到有
    }

    private static AqjkUser user(Set<String> mines) {
        return new AqjkUser(1, "u", "", Role.VIEWER, false, mines, 1, 2, false, true, true, true);
    }
}
