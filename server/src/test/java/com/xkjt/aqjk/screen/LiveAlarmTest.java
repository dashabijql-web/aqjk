package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.sensor;
import static com.xkjt.aqjk.screen.Fx.switchSensor;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.DbCollectorTest.FakeSource;
import com.xkjt.aqjk.screen.DbCollectorTest.TestClock;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.ScreenView.AlarmRow;

/**
 * 进行中改（计划"实时值判出的报警也算"3.9）：平台判的上屏（a）、矿上报的甲烷 / CO 中途断线照挂（b）、矿上报着读数正常的加注和 24 小时退出（c）、
 * 孤儿不再挡平台判定（d）。口径见 docs/布局评审-Gemini-第十四轮.md 的"用户的决定"和第 3 题表格。
 */
class LiveAlarmTest {

    private static final LocalDateTime NOW = t("2026-12-12 02:40:00");
    private final SensorRules rules = Fx.rules();
    private final SnapshotBuilder builder = new SnapshotBuilder(rules, CollectProperties.defaults());

    private static final String CO_A = code(XINAN, "0004", "A"), CO_B = code(XINAN, "0004", "B");
    private static final String CH4 = code(XINAN, "0043", "C");

    private DbSnapshot build(List<Sensor> sensors, List<Alarm> alarms, List<AlarmEvent> platform, Set<String> prevLive,
            Map<String, LocalDateTime> normalSince, Map<String, LocalDateTime> seen) {
        return builder.buildWithKeys(input(sensors, alarms, platform, prevLive, normalSince, seen)).snapshot();
    }

    private SnapshotBuilder.Input input(List<Sensor> sensors, List<Alarm> alarms, List<AlarmEvent> platform, Set<String> prevLive,
            Map<String, LocalDateTime> normalSince, Map<String, LocalDateTime> seen) {
        AlarmBook b = new AlarmBook();
        b.replaceAll(alarms);
        Map<String, Sensor> byCode = new HashMap<>();
        for (Sensor s : sensors) byCode.put(s.code(), s);
        List<AlarmEvent> events = new ArrayList<>(b.events(byCode::get, rules));
        events.addAll(platform);
        StatBook st = new StatBook();
        st.markLoaded();
        Part ok = Part.NEVER.ok(Instant.now());
        return new SnapshotBuilder.Input("sg", "陕甘库", 1, Instant.now(), NOW, Fx.SG_MINES, sensors, seen, seen, events, st, ok, ok, ok, ok,
                prevLive, normalSince, Set.of(), List.of());
    }

    private static Map<String, LocalDateTime> online() {
        Map<String, LocalDateTime> m = new HashMap<>();
        m.put(GJH, NOW.minusSeconds(30));
        m.put(XINAN, NOW.minusSeconds(30));
        return m;
    }

    private static Sensor co(String tail, double v, String warn, int status) {
        return sensor(XINAN, "0004", tail, "回风CO" + tail, v, warn, status, NOW.minusSeconds(20), 24.0);
    }

    private static Sensor ch4(double v, String warn, int status) {
        return sensor(XINAN, "0043", "C", "工作面甲烷", v, warn, status, NOW.minusSeconds(20), 1.0);
    }

    /** 平台判的一条（实时值判的；没结束时 end 是 null） */
    private static AlarmEvent platform(String sensor, SensorKind gas, LocalDateTime start, LocalDateTime end, Double peak, Double limit,
            String closeReason) {
        return new AlarmEvent("RT|" + sensor + "|HIGH|" + DbTime.fmt(start), sensor.substring(0, 12), sensor, Codes.typeFromCode(sensor), gas,
                Codes.T_OVER, start, end, end != null, "平台" + sensor.substring(sensor.length() - 1), null, peak, limit, AlarmEvent.REALTIME,
                closeReason, 1, false, true, null, false);
    }

    private static String key(String sensor, String type, String start) {
        return sensor + "|" + type + "|" + start;
    }

    // ================= 3.9a 平台判的进行中上屏 =================

    @Test
    void a_平台判的没结束的算进行中_曲线当前小时算上它的峰值() {
        List<Sensor> s = List.of(co("A", 30.0, null, 0), co("B", 5.0, null, 0));
        AlarmEvent p = platform(CO_A, SensorKind.CO, NOW.minusSeconds(50), null, 36.0, 24.0, null);
        MineFacts m = build(s, List.of(), List.of(p), Set.of(), Map.of(), online()).mines().get(XINAN);
        assertThat(m.ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(p.key());
            assertThat(a.event().source()).isEqualTo(AlarmEvent.REALTIME);
            assertThat(a.readingLost()).isFalse();
            assertThat(a.value()).isEqualTo(30.0);
            assertThat(a.companions()).isEmpty();
        });
        assertThat(m.coAt().value()).isEqualTo(30.0);
        assertThat(m.coTrend().get(23)).as("当前小时并进平台判的、确实在超限的峰值").isEqualTo(36.0);
        assertThat(m.gasBeforeOffline()).isEmpty();
    }

    @Test
    void a_最高值_平台判着超限的_矿上标校记录刚结束也照算() {
        // 第十四轮补问 P0-7：标校位已经没了、平台判出超限，"最高值"不能按 007 结束后 2 分钟把它遮掉（红警在报、最高值却是别的测点）
        List<Sensor> s = List.of(co("A", 30.0, null, 0), co("B", 5.0, null, 0));
        List<Alarm> cal = List.of(alarm("1", CO_A, "007", "2026-12-12 02:30:00", "2026-12-12 02:39:00", "x"));
        MineFacts without = build(s, cal, List.of(), Set.of(), Map.of(), online()).mines().get(XINAN);
        assertThat(without.coAt().sensor()).as("对照：没有平台判的，标校刚结束 2 分钟内的照旧不算").isEqualTo(CO_B);
        AlarmEvent p = platform(CO_A, SensorKind.CO, NOW.minusSeconds(50), null, 36.0, 24.0, null);
        MineFacts m = build(s, cal, List.of(p), Set.of(), Map.of(), online()).mines().get(XINAN);
        assertThat(m.coAt().sensor()).isEqualTo(CO_A);
        assertThat(m.coAt().value()).isEqualTo(30.0);
    }

    @Test
    void a_同测点矿上正报着报警的_只出矿上那条() {
        List<Sensor> s = List.of(co("A", 30.0, "001", 1));
        AlarmEvent p = platform(CO_A, SensorKind.CO, NOW.minusSeconds(50), null, 36.0, 24.0, null);
        MineFacts m = build(s, List.of(alarm("1", CO_A, "001", "2026-12-12 02:39:20", null, "x")), List.of(p), Set.of(), Map.of(), online())
                .mines().get(XINAN);
        assertThat(m.ongoing()).singleElement().satisfies(a -> assertThat(a.event().fromMine()).isTrue());
    }

    @Test
    void a_矿上只报着断线的_和平台判的甲烷合成一条_平台为主断线伴生_读数不可信() {
        List<Sensor> s = List.of(ch4(0.0, "004", Codes.ST_SENSOR_FAULT));
        AlarmEvent p = platform(CH4, SensorKind.CH4, NOW.minusMinutes(20), null, 1.6, 1.0, null);
        DbSnapshot snap = build(s, List.of(alarm("1", CH4, "004", "2026-12-12 02:35:00", null, "x")), List.of(p), Set.of(), Map.of(), online());
        MineFacts m = snap.mines().get(XINAN);
        assertThat(m.ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(p.key());
            assertThat(a.companions()).containsExactly("004");
            assertThat(a.readingLost()).isTrue();
        });
        AlarmRow r = row(snap);
        assertThat(r.value()).as("断线前峰值，不是断线后的 0").isEqualTo(1.6);
        assertThat(r.level()).isEqualTo("alarm");
        assertThat(r.companions()).containsExactly("004");
        // 断线伴生的那条矿上记录也在"近期"里（不会因为合成一条就丢了）
        assertThat(m.events()).extracting(AlarmEvent::key).contains(key(CH4, "004", "2026-12-12 02:35:00"));
    }

    @Test
    void a_矿离线_离线前没恢复的平台判甲烷CO给gasBeforeOffline_别的不给() {
        Map<String, LocalDateTime> seen = online();
        seen.put(XINAN, NOW.minusMinutes(15)); // 15 分钟没看到新数据：离线
        List<Sensor> s = List.of(co("A", 30.0, null, 0), co("B", 30.0, null, 0), ch4(1.2, null, 0));
        List<AlarmEvent> ps = List.of(
                platform(CO_A, SensorKind.CO, NOW.minusMinutes(40), NOW.minusMinutes(16), 36.0, 24.0, "MINE_OFFLINE"), // 这次离线收的
                platform(CO_B, SensorKind.CO, NOW.minusMinutes(40), NOW.minusMinutes(30), 31.0, 24.0, "VALUE_RECOVERED"), // 恢复了
                platform(CH4, SensorKind.CH4, NOW.minusHours(5), NOW.minusHours(4), 1.3, 1.0, "MINE_OFFLINE")); // 上一次离线的
        MineFacts m = build(s, List.of(), ps, Set.of(), Map.of(), seen).mines().get(XINAN);
        assertThat(m.offline()).isTrue();
        assertThat(m.ongoing()).isEmpty();
        assertThat(m.gasBeforeOffline()).extracting(a -> a.event().key()).containsExactly(ps.get(0).key());
    }

    // ================= 3.9b 矿上报的甲烷 / CO 报警中途断线照挂 =================

    private static final List<Alarm> CH4_OVER_THEN_BREAK = List.of(
            alarm("1", CH4, "001", "2026-12-12 02:00:00", null, "x", 1.8), // 40 分钟前开始超限，没结束
            alarm("2", CH4, "004", "2026-12-12 02:35:00", null, "x")); // 5 分钟前断线
    private static final String K001 = key(CH4, "001", "2026-12-12 02:00:00");

    @Test
    void b_上一份快照里在报的甲烷超限_断线了照挂红_断线伴生_读数写断线前峰值() {
        List<Sensor> s = List.of(ch4(0.0, "004", Codes.ST_SENSOR_FAULT));
        DbSnapshot snap = build(s, CH4_OVER_THEN_BREAK, List.of(), Set.of(K001), Map.of(), online());
        assertThat(snap.mines().get(XINAN).ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(K001);
            assertThat(a.companions()).containsExactly("004");
            assertThat(a.readingLost()).isTrue();
        });
        AlarmRow r = row(snap);
        assertThat(r.level()).isEqualTo("alarm");
        assertThat(r.value()).isEqualTo(1.8);
        // 改之前：断线和超限隔了 10 分钟以上，超限从进行中掉了，只剩橙色断线
        DbSnapshot not = build(s, CH4_OVER_THEN_BREAK, List.of(), Set.of(), Map.of(), online());
        assertThat(not.mines().get(XINAN).ongoing()).as("上一份里不在报的（孤儿）不拉回来").singleElement()
                .satisfies(a -> assertThat(a.event().type()).isEqualTo("004"));
    }

    @Test
    void b_重启后第一份快照_断线前2小时内开始的才算() {
        List<Sensor> s = List.of(ch4(0.0, "004", Codes.ST_SENSOR_FAULT));
        assertThat(build(s, CH4_OVER_THEN_BREAK, List.of(), null, Map.of(), online()).mines().get(XINAN).ongoing())
                .singleElement().satisfies(a -> assertThat(a.event().key()).isEqualTo(K001));
        List<Alarm> old = List.of(alarm("1", CH4, "001", "2026-12-12 00:30:00", null, "x", 1.8), CH4_OVER_THEN_BREAK.get(1));
        assertThat(build(s, old, List.of(), null, Map.of(), online()).mines().get(XINAN).ongoing())
                .singleElement().satisfies(a -> assertThat(a.event().type()).isEqualTo("004"));
    }

    @Test
    void b_实时表没报断线_只有状态位传感器故障_也照挂() {
        List<Sensor> s = List.of(ch4(0.0, null, Codes.ST_SENSOR_FAULT));
        List<LiveAlarm> on = build(s, CH4_OVER_THEN_BREAK.subList(0, 1), List.of(), Set.of(K001), Map.of(), online()).mines().get(XINAN)
                .ongoing();
        assertThat(on).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(K001);
            assertThat(a.companions()).isEmpty();
            assertThat(a.readingLost()).isTrue();
        });
        assertThat(build(s, CH4_OVER_THEN_BREAK.subList(0, 1), List.of(), Set.of(), Map.of(), online()).mines().get(XINAN).ongoing())
                .as("没断线的、实时表也不报了的：照旧不算").isEmpty();
    }

    @Test
    void b_不是甲烷CO的照旧_断线就只剩断线() {
        String wind = code(XINAN, "0002", "W");
        List<Sensor> s = List.of(sensor(XINAN, "0002", "W", "回风风速", 0.0, "004", Codes.ST_SENSOR_FAULT, NOW.minusSeconds(20), 8.0));
        List<Alarm> al = List.of(alarm("1", wind, "001", "2026-12-12 02:00:00", null, "x"), alarm("2", wind, "004", "2026-12-12 02:35:00", null, "x"));
        assertThat(build(s, al, List.of(), Set.of(key(wind, "001", "2026-12-12 02:00:00")), Map.of(), online()).mines().get(XINAN).ongoing())
                .singleElement().satisfies(a -> assertThat(a.event().type()).isEqualTo("004"));
    }

    @Test
    void b_矿上报着超限_状态位故障时也不吐此刻读数() {
        // 实时表还是 001、状态位已经是传感器故障：读数可能是假的 0
        List<Sensor> s = List.of(ch4(0.0, "001", Codes.ST_SENSOR_FAULT | Codes.ST_OVER));
        DbSnapshot snap = build(s, CH4_OVER_THEN_BREAK.subList(0, 1), List.of(), Set.of(), Map.of(), online());
        assertThat(row(snap).value()).isEqualTo(1.8);
        // 好好的：照旧给此刻读数
        DbSnapshot ok = build(List.of(ch4(1.3, "001", Codes.ST_OVER)), CH4_OVER_THEN_BREAK.subList(0, 1), List.of(), Set.of(), Map.of(),
                online());
        assertThat(row(ok).value()).isEqualTo(1.3);
    }

    // ================= 3.9c 矿上报着、读数正常 =================

    private static final List<Alarm> CO_OVER = List.of(alarm("1", CO_A, "001", "2026-12-11 22:00:00", null, "x", 60.0));

    private LiveAlarm coLive(List<Alarm> al, LocalDateTime normalSince, String warn) {
        List<Sensor> s = List.of(co("A", 10.0, warn, 0));
        List<LiveAlarm> on = build(s, al, List.of(), Set.of(), normalSince == null ? Map.of() : Map.of(CO_A, normalSince), online()).mines()
                .get(XINAN).ongoing();
        return on.isEmpty() ? null : on.get(0);
    }

    @Test
    void c_读数正常15分钟到24小时_加注从几点起_满24小时退出() {
        assertThat(coLive(CO_OVER, null, "001").recoveredSince()).isNull();
        assertThat(coLive(CO_OVER, NOW.minusMinutes(14), "001").recoveredSince()).isNull();
        assertThat(coLive(CO_OVER, NOW.minusMinutes(15), "001").recoveredSince()).isEqualTo(NOW.minusMinutes(15));
        assertThat(coLive(CO_OVER, NOW.minusHours(4), "001").recoveredSince()).isEqualTo(NOW.minusHours(4));
        // 正常从报警开始以前就是了：从报警开始算（报警 4 小时 40 分以前开始）
        assertThat(coLive(CO_OVER, NOW.minusDays(3), "001").recoveredSince()).isEqualTo(t("2026-12-11 22:00:00"));
        List<Alarm> longAgo = List.of(alarm("1", CO_A, "001", "2026-12-10 22:00:00", null, "x", 60.0));
        assertThat(coLive(longAgo, NOW.minusHours(24), "001")).as("满 24 小时退出进行中").isNull();
        assertThat(coLive(longAgo, NOW.minusHours(24).plusSeconds(1), "001")).isNotNull();
    }

    @Test
    void c_馈电异常看的不是读数_一起报着的不退出() {
        List<Alarm> al = List.of(alarm("1", CO_A, "001", "2026-12-10 22:00:00", null, "x", 60.0),
                alarm("2", CO_A, "003", "2026-12-10 22:00:00", null, "x"));
        LiveAlarm a = coLive(al, NOW.minusDays(2), "001");
        assertThat(a).isNotNull();
        assertThat(a.companions()).containsExactly("003");
        assertThat(a.recoveredSince()).isEqualTo(t("2026-12-10 22:00:00"));
    }

    @Test
    void c_卡住的断线_状态位正常读数一直在来满24小时也退出() {
        // 实时表报警状态卡在 004（矿上的断线没结束），状态位早就正常了、读数一直在来
        List<Alarm> al = List.of(alarm("1", CO_A, "004", "2026-12-10 22:00:00", null, "x"));
        assertThat(coLive(al, NOW.minusHours(25), "004")).isNull();
        assertThat(coLive(al, NOW.minusHours(5), "004")).isNotNull();
        assertThat(coLive(al, null, "004")).isNotNull();
    }

    @Test
    void c_没设报警值的超限不按读数退出() {
        String t = code(XINAN, "0003", "T");
        Sensor s = sensor(XINAN, "0003", "T", "温度", 10.0, "001", 0, NOW.minusSeconds(20), null);
        List<LiveAlarm> on = build(List.of(s), List.of(alarm("1", t, "001", "2026-12-09 22:00:00", null, "x")), List.of(), Set.of(),
                Map.of(t, NOW.minusDays(2)), online()).mines().get(XINAN).ongoing();
        assertThat(on).singleElement().satisfies(a -> assertThat(a.recoveredSince()).isNull());
    }

    @Test
    void c_读数正常怎么算() {
        LocalDateTime at = NOW.minusSeconds(20);
        assertThat(builder.readingNormal(co("A", 10.0, null, 0), NOW)).isTrue();
        assertThat(builder.readingNormal(co("A", 24.0, null, 0), NOW)).as("到报警值不算").isFalse();
        assertThat(builder.readingNormal(co("A", 10.0, "001", 0), NOW)).as("实时表报警状态不看").isTrue();
        assertThat(builder.readingNormal(co("A", 10.0, "004", 0), NOW)).as("实时表报警状态卡在断线、状态位正常：算正常（第十四轮 ④）").isTrue();
        assertThat(builder.readingNormal(co("A", 10.0, null, Codes.ST_OVER), NOW)).isFalse();
        assertThat(builder.readingNormal(co("A", 10.0, null, Codes.ST_CUTOFF), NOW)).isFalse();
        assertThat(builder.readingNormal(co("A", 10.0, null, Codes.ST_CALIBRATE), NOW)).isFalse();
        assertThat(builder.readingNormal(co("A", 10.0, null, Codes.ST_SENSOR_FAULT), NOW)).isFalse();
        assertThat(builder.readingNormal(co("A", 10.0, null, Codes.ST_STATION_FAULT), NOW)).isFalse();
        assertThat(builder.readingNormal(sensor(XINAN, "0004", "A", "CO", 10.0, null, 0, NOW.minusMinutes(31), 24.0), NOW))
                .as("读数 30 分钟以上没更新").isFalse();
        assertThat(builder.readingNormal(sensor(XINAN, "0004", "A", "CO", null, null, 0, at, 24.0), NOW)).isFalse();
        Sensor o2 = new Sensor(code(XINAN, "0012", "O"), XINAN, XINAN + "-S1", "0012", "氧气", null, "%", 18.5, null, null, 0, at, null, null,
                18.5, null, null, null, "MN");
        assertThat(builder.readingNormal(o2, NOW)).as("下限：到了下限不算").isFalse();
        assertThat(builder.readingNormal(switchSensor(XINAN, "1008", "S", "烟雾", "0", null, 0, at, null, null), NOW)).isTrue();
    }

    // ================= 3.9d 孤儿不再当"矿上正报着" =================

    @Test
    void d_没结束又不在进行中的老记录_当它在开始那一刻结束() {
        AlarmEvent orphan = event(CO_A, "001", NOW.minusDays(30)), fresh = event(CO_B, "001", NOW.minusMinutes(5)),
                live = event(CH4, "001", NOW.minusHours(3)), ended = new AlarmEvent("e", XINAN, CO_A, "0004", SensorKind.CO, "001",
                        NOW.minusHours(2), NOW.minusHours(1), true, "x", null, null, null),
                calOld = event(CO_A, "007", NOW.minusHours(1)), calNew = event(CO_B, "007", NOW.minusMinutes(20)),
                plat = platform(CO_A, SensorKind.CO, NOW.minusHours(1), null, 30.0, 24.0, null);
        List<AlarmEvent> out = SnapshotBuilder.closeOrphans(List.of(orphan, fresh, live, ended, calOld, calNew, plat), Set.of(live.key()), NOW,
                Duration.ofMinutes(30));
        assertThat(out.get(0).ended()).isTrue();
        assertThat(out.get(0).end()).isEqualTo(orphan.start());
        assertThat(out.get(0).until(NOW)).isEqualTo(orphan.start());
        assertThat(out.get(1)).as("10 分钟内刚报上来的（实时表还没跟上）照旧当正报着").isSameAs(fresh);
        assertThat(out.get(2)).as("在进行中的").isSameAs(live);
        assertThat(out.get(3)).isSameAs(ended);
        assertThat(out.get(4).end()).as("没结束的标校最多算 30 分钟").isEqualTo(calOld.start().plusMinutes(30));
        assertThat(out.get(5)).isSameAs(calNew);
        assertThat(out.get(6)).as("平台判的不动").isSameAs(plat);
    }

    private static AlarmEvent event(String sensor, String type, LocalDateTime start) {
        return new AlarmEvent(sensor + "|" + type + "|" + DbTime.fmt(start), sensor.substring(0, 12), sensor, Codes.typeFromCode(sensor),
                SensorKind.CO, type, start, null, false, "x", null, null, null);
    }

    // ================= 投影 =================

    private static AlarmRow row(DbSnapshot snap) {
        ScreenProjector p = new ScreenProjector(() -> List.of(snap), ScreenProjectorTest.PROPS);
        List<AlarmRow> rows = p.build(List.of(snap), Set.of(XINAN)).alarms().stream().filter(AlarmRow::ongoing).toList();
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    // ================= 接进采集器（本机库、真的跑几轮） =================

    private static final String GCH4 = code(GJH, "0001", "A1");

    @TempDir Path dir;
    private LocalDb local;
    private DerivedAlarmStore store;
    private final TestClock clock = new TestClock(t("2026-12-11 10:00:00")); // 库的时钟快 30 秒：10:00:30
    private final FakeSource src = new FakeSource(clock);
    private final AtomicReference<DbSnapshot> snap = new AtomicReference<>();

    @BeforeEach
    void open() {
        local = LocalDb.open(dir.resolve("aqjk.db"));
        store = new DerivedAlarmStore(local, "R1");
    }

    @AfterEach
    void close() {
        local.close();
    }

    private DbCollector collector() {
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
        return new DbCollector("sg", "陕甘库", Fx.SG_MINES, src, Fx.rules(), CollectProperties.defaults(), DetectProperties.defaults(), store,
                clock, Runnable::run, snap::set);
    }

    /** 郭家河回风巷甲烷读数 v（报警值 1.0、解除值 0.8），读数时间 = 库的时钟往前 10 秒 */
    private void reading(double v, String warn, int status) {
        var at = src.dbNow().minusSeconds(10);
        src.sensors.clear();
        src.sensors.add(new Sensor(GCH4, GJH, GJH + "-S1", "0001", "回风巷甲烷", 1.0, "%", v, null, warn, status, at, null, null, null, 0.8,
                null, null, "MN"));
        src.last.put(GJH, at);
        src.last.put(XINAN, at);
    }

    private List<Map<String, Object>> rows() {
        return local.jdbc().queryForList("SELECT * FROM derived_alarm");
    }

    private List<LiveAlarm> ongoing() {
        return snap.get().mines().get(GJH).ongoing();
    }

    @Test
    void d_采集器_矿上几个月前没结束的超限孤儿_不再挡住平台判定_也不拿它对上() {
        src.full.add(Fx.alarm("1", GCH4, "001", "2026-05-01 08:00:00", null, "x")); // 孤儿（实时表早就不报了）
        DbCollector c = collector();
        reading(1.5, null, 0);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(r -> assertThat(r).containsEntry("state", "ACTIVE"));
        clock.plus(Duration.ofSeconds(100));
        reading(1.6, null, 0);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(r -> assertThat(r).containsEntry("ycbj_match_state", "UNREPORTED"));
        // 3.9a：页面上的进行中有它
        assertThat(ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().source()).isEqualTo(AlarmEvent.REALTIME);
            assertThat(a.value()).isEqualTo(1.6);
        });
        assertThat(snap.get().mines().get(GJH).ch4At().value()).isEqualTo(1.6);
    }

    @Test
    void d_采集器_没结束的断线孤儿_不再当测点正断着() {
        src.full.add(Fx.alarm("1", GCH4, "004", "2026-05-01 08:00:00", null, "x"));
        DbCollector c = collector();
        reading(1.5, null, 0);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(r -> assertThat(r).containsEntry("state", "ACTIVE"));
    }

    @Test
    void d_采集器_矿上刚报上来的_实时表还没跟上_照旧当正报着不另开() {
        src.full.add(Fx.alarm("1", GCH4, "001", "2026-12-11 09:58:30", null, "x")); // 2 分钟前开始
        DbCollector c = collector();
        reading(1.5, null, 0);
        c.realtimeCycle();
        assertThat(rows()).isEmpty();
    }

    @Test
    void d_采集器_没结束的老标校记录_不再挡住统计判定() {
        clock.plus(Duration.ofMinutes(10)); // 库的时钟 10:10:30
        src.full.add(Fx.alarm("1", GCH4, "007", "2026-05-01 08:00:00", null, "x")); // 半年前的标校孤儿
        DbCollector c = collector();
        reading(0.2, null, 0);
        src.stats.add(new Rows.Stat(GCH4, GJH, t("2026-12-11 10:00:00"), t("2026-12-11 10:04:59"), 1.6, t("2026-12-11 10:02:30"), 0.2,
                t("2026-12-11 10:00:10"), 0.5));
        c.realtimeCycle();
        c.statsCycle();
        c.statsCycle();
        assertThat(rows()).singleElement().satisfies(r -> assertThat(r).containsEntry("source_kind", "STAT_EXTREME"));
    }

    @Test
    void b_采集器_甲烷超限报了20分钟断线_照挂红() {
        src.full.add(Fx.alarm("1", GCH4, "001", "2026-12-11 10:00:00", null, "x", 1.7));
        DbCollector c = collector();
        reading(1.6, "001", Codes.ST_OVER);
        c.realtimeCycle();
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.event().type()).isEqualTo("001"));
        for (int i = 0; i < 2; i++) { // 20 分钟里一直报着
            clock.plus(Duration.ofMinutes(10));
            reading(1.6, "001", Codes.ST_OVER);
            c.realtimeCycle();
        }
        src.changes.add(Fx.alarm("2", GCH4, "004", "2026-12-11 10:20:20", null, "2026-12-11 10:20:25"));
        clock.plus(Duration.ofSeconds(10));
        reading(0.0, "004", Codes.ST_SENSOR_FAULT);
        c.realtimeCycle();
        assertThat(ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().type()).isEqualTo("001");
            assertThat(a.companions()).containsExactly("004");
            assertThat(a.readingLost()).isTrue();
        });
        clock.plus(Duration.ofMinutes(30));
        reading(0.0, "004", Codes.ST_SENSOR_FAULT);
        c.realtimeCycle();
        assertThat(ongoing()).as("断了半小时还挂着").singleElement().satisfies(a -> assertThat(a.event().type()).isEqualTo("001"));
        assertThat(rows()).as("矿上报着的，平台不另开").isEmpty();
        // 断线恢复、读数正常、实时表不报了：矿上那条（没收到结束）退出进行中
        clock.plus(Duration.ofMinutes(1));
        reading(0.1, null, 0);
        c.realtimeCycle();
        assertThat(ongoing()).isEmpty();
    }

    @Test
    void c_采集器_读数正常从几点起_断了10分钟以上从头记() {
        src.full.add(Fx.alarm("1", GCH4, "001", "2026-12-11 09:00:00", null, "x", 1.7));
        DbCollector c = collector();
        for (int i = 0; i < 3; i++) { // 0、8、16 分钟：读数一直正常
            reading(0.3, "001", 0);
            c.realtimeCycle();
            if (i < 2) clock.plus(Duration.ofMinutes(8));
        }
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.recoveredSince()).isEqualTo(t("2026-12-11 10:00:30")));
        reading(0.3, "001", Codes.ST_OVER); // 状态位又带上了超限：从头记
        clock.plus(Duration.ofMinutes(1));
        c.realtimeCycle();
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.recoveredSince()).isNull());
        for (int i = 0; i < 2; i++) {
            clock.plus(Duration.ofMinutes(8));
            reading(0.3, "001", 0);
            c.realtimeCycle();
        }
        src.failRealtime = true; // 库断了 11 分钟：中间不知道，从头记
        clock.plus(Duration.ofMinutes(11));
        c.realtimeCycle();
        src.failRealtime = false;
        clock.plus(Duration.ofMinutes(8));
        reading(0.3, "001", 0);
        c.realtimeCycle();
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.recoveredSince()).isNull());
    }
}
