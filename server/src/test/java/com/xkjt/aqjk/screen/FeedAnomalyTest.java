package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Dir;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 矿上同一测点只报着馈电异常 003、读数超了报警值：平台另报一条超限（用户 12-12 定，第十五轮 #32）。馈电异常能挂好几天，挂着的时候真超限，
 * 原来页面上只有旧的"馈电异常"，不响、峰值也留不下。只报着断电 002 的照旧不另报；读数没超、只有状态位带超限 / 断电的也照旧（用户说的是读数超限）。
 */
class FeedAnomalyTest extends CollectorTestBase {

    private static final String D = "2026-12-11 ";
    private static final String O2 = code(GJH, "0012", "O1");

    private final RealtimeDetector det = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
    private final List<AlarmEvent> mine = new ArrayList<>();

    private static Sensor ch4(String at, double v, int status) {
        return new Sensor(CH4, GJH, "S1", "0001", "回风巷甲烷", 1.0, "%", v, null, "003", status, t(D + at), null, null, null, 0.8, null, null, "MN");
    }

    private static AlarmEvent event(String sensor, String type, String start, String end) {
        return new AlarmEvent(sensor + "|" + type + "|" + D + start, sensor.substring(0, 12), sensor, Codes.typeFromCode(sensor),
                "0001".equals(Codes.typeFromCode(sensor)) ? SensorKind.CH4 : null, type, t(D + start), end == null ? null : t(D + end), end != null, "地址", "%",
                0.0, 1.0);
    }

    private void run(String now, Sensor... sensors) {
        Derived.saved(det.cycle(t(D + now), List.of(sensors), Set.of(), mine, x -> null), t(D + now));
    }

    private List<Derived> active() {
        return det.current().stream().filter(d -> d.active).toList();
    }

    // ================= 实时判定 =================

    @Test
    void 只报着馈电异常_读数超限另报_不拿馈电异常来对_等够90秒算矿上没传() {
        mine.add(event(CH4, "003", "08:00:00", null));
        run("10:00:05", ch4("10:00:00", 0.5, 0));
        assertThat(det.current()).isEmpty();
        run("10:01:05", ch4("10:01:00", 1.2, 0));
        assertThat(active()).singleElement().satisfies(d -> {
            assertThat(d.alarmType).isEqualTo("001");
            assertThat(d.dir).isEqualTo(Dir.HIGH);
            assertThat(d.ycbj).isEqualTo(Ycbj.PENDING);
        });
        run("10:02:45", ch4("10:02:40", 1.8, 0));
        assertThat(active()).singleElement().satisfies(d -> {
            assertThat(d.ycbj).isEqualTo(Ycbj.UNREPORTED);
            assertThat(d.peak).isEqualTo(1.8);
        });
        // 矿上的超限后来到了：对上的是 001，不是 003
        mine.add(event(CH4, "001", "10:01:10", null));
        run("10:03:05", ch4("10:03:00", 1.8, 0));
        assertThat(det.current()).singleElement().satisfies(d -> assertThat(d.matchedKey).isEqualTo(CH4 + "|001|" + D + "10:01:10"));
    }

    @Test
    void 馈电异常刚结束的也不挡() {
        mine.add(event(CH4, "003", "08:00:00", "10:00:50"));
        run("10:01:05", ch4("10:01:00", 1.2, 0));
        assertThat(active()).singleElement().satisfies(d -> assertThat(d.ycbj).isEqualTo(Ycbj.PENDING));
    }

    @Test
    void 只报着断电的_或馈电异常和断电一起报着的_照旧不另报() {
        mine.add(event(CH4, "002", "08:00:00", null));
        run("10:01:05", ch4("10:01:00", 1.2, 0));
        assertThat(det.current()).isEmpty();
        mine.add(event(CH4, "003", "08:00:00", null));
        run("10:02:05", ch4("10:02:00", 1.2, 0));
        assertThat(det.current()).isEmpty();
    }

    @Test
    void 馈电异常报着_读数没超只有状态位带超限断电的_照旧不另报() {
        mine.add(event(CH4, "003", "08:00:00", null));
        for (int i = 0; i < 4; i++) run("10:0" + i + ":05", ch4("10:0" + i + ":00", 0.5, Codes.ST_OVER | Codes.ST_CUTOFF));
        assertThat(det.current()).isEmpty();
    }

    @Test
    void 只靠状态位判的对上了馈电异常_读数后来真超了_另报() {
        run("10:00:05", ch4("10:00:00", 0.5, Codes.ST_CUTOFF));
        run("10:01:05", ch4("10:01:00", 0.5, Codes.ST_CUTOFF));
        mine.add(event(CH4, "003", "10:01:02", null));
        run("10:02:05", ch4("10:02:00", 0.5, Codes.ST_CUTOFF));
        assertThat(det.current()).singleElement().satisfies(d -> assertThat(d.ycbj).as("只靠状态位的照旧拿馈电异常来对").isEqualTo(Ycbj.MERGED));
        run("10:03:05", ch4("10:03:00", 1.3, Codes.ST_CUTOFF));
        assertThat(active()).singleElement().satisfies(d -> {
            assertThat(d.dir).isEqualTo(Dir.HIGH);
            assertThat(d.start).isEqualTo(t(D + "10:03:00"));
            assertThat(d.ycbj).isEqualTo(Ycbj.PENDING);
        });
        run("10:04:05", ch4("10:04:00", 1.4, Codes.ST_CUTOFF));
        assertThat(active()).as("接着报，不来回开关").singleElement().satisfies(d -> assertThat(d.start).isEqualTo(t(D + "10:03:00")));
    }

    @Test
    void 矿上的超限结束了_馈电异常还报着_读数还超着_另报一条接着() {
        mine.add(event(CH4, "003", "08:00:00", null));
        mine.add(event(CH4, "001", "10:00:10", null));
        run("10:01:05", ch4("10:01:00", 1.2, 0));
        assertThat(det.current()).as("矿上的超限正报着").isEmpty();
        mine.set(1, event(CH4, "001", "10:00:10", "10:02:00"));
        run("10:03:05", ch4("10:03:00", 1.2, 0));
        assertThat(det.current()).as("结束 90 秒内当旧读数").isEmpty();
        run("10:04:05", ch4("10:04:00", 1.2, 0));
        assertThat(active()).hasSize(1);
        run("10:06:05", ch4("10:06:00", 1.2, 0));
        assertThat(active()).singleElement().satisfies(d -> assertThat(d.ycbj).isEqualTo(Ycbj.UNREPORTED));
    }

    @Test
    void 低于下限的也一样() {
        mine.add(event(O2, "003", "08:00:00", null));
        run("10:01:05", new Sensor(O2, GJH, "S1", "0012", "工作面氧气", null, "%", 17.9, null, "003", 0, t(D + "10:01:00"), null, null, 18.5, null, 19.0, null, "MN"));
        assertThat(active()).singleElement().satisfies(d -> assertThat(d.dir).isEqualTo(Dir.LOW));
    }

    @Test
    void 停机补算回放也一样() {
        List<AlarmEvent> feed = List.of(event(CH4, "003", "08:00:00", null)), cut = List.of(event(CH4, "002", "08:00:00", null));
        for (List<AlarmEvent> es : List.of(feed, cut)) {
            RealtimeDetector d = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
            for (String at : List.of("10:01:00", "10:02:00", "10:03:00")) {
                Sensor s = ch4(at, 1.2, 0);
                Derived.saved(d.replay(t(D + at), List.of(s), x -> s, Set.of(), x -> es, x -> null, true), t(D + at));
            }
            if (es == feed) assertThat(d.current()).singleElement().satisfies(x -> assertThat(x.ycbj).isEqualTo(Ycbj.UNREPORTED));
            else assertThat(d.current()).isEmpty();
        }
    }

    // ================= 5 分钟统计 =================

    private static List<Derived> stats(List<AlarmEvent> mine) {
        Sensor s = ch4("10:20:00", 0.2, 0);
        return new StatDetector("sg", Fx.rules(), DetectProperties.defaults()).cycle(t(D + "10:20:00"),
                List.of(new Stat(CH4, GJH, t(D + "10:05:00"), t(D + "10:09:59"), 1.6, t(D + "10:06:30"), 0.2, t(D + "10:05:01"), 0.5)), Map.of(CH4, s), mine,
                new StatDetector.Lookup() {
                    @Override
                    public List<Reading> readings(String sensor, LocalDateTime from, LocalDateTime to) {
                        return List.of();
                    }

                    @Override
                    public List<Derived> nearby(String sensor, LocalDateTime from, LocalDateTime to) {
                        return List.of();
                    }
                });
    }

    @Test
    void 统计的尖峰_只报着馈电异常的照判_也不拿它来对_断电的照旧不判() {
        assertThat(stats(List.of(event(CH4, "003", "08:00:00", null)))).singleElement().satisfies(d -> {
            assertThat(d.ycbj).isEqualTo(Ycbj.UNREPORTED);
            assertThat(d.peak).isEqualTo(1.6);
        });
        assertThat(stats(List.of(event(CH4, "002", "08:00:00", null)))).isEmpty();
        assertThat(stats(List.of(event(CH4, "003", "08:00:00", null), event(CH4, "001", "10:06:00", "10:07:00")))).isEmpty();
    }

    // ================= 进行中 =================

    private static final LocalDateTime NOW = t(D + "12:00:00");

    private static AlarmEvent platform(LocalDateTime start, LocalDateTime end, Double limit, String closeReason) {
        return new AlarmEvent("RT|" + CH4 + "|HIGH|" + DbTime.fmt(start), GJH, CH4, "0001", SensorKind.CH4, "001", start, end, end != null, "回风巷甲烷", "%", 1.8,
                limit, AlarmEvent.REALTIME, closeReason, 1, false, true, null, false);
    }

    private static MineFacts facts(AlarmEvent platform, LocalDateTime seen, int status, Alarm... alarms) {
        Sensor s = new Sensor(CH4, GJH, "S1", "0001", "回风巷甲烷", 1.0, "%", 1.5, null, alarms[0].type(), status, NOW.minusSeconds(20), null, null, null, 0.8, null,
                null, "MN");
        AlarmBook b = new AlarmBook();
        b.replaceAll(List.of(alarms));
        List<AlarmEvent> events = new ArrayList<>(b.events(c -> s, Fx.rules()));
        events.add(platform);
        StatBook st = new StatBook();
        st.markLoaded();
        Part ok = Part.NEVER.ok(Instant.now());
        Map<String, LocalDateTime> seenOf = new HashMap<>(Map.of(GJH, seen, XINAN, NOW));
        return new SnapshotBuilder(Fx.rules(), CollectProperties.defaults()).build(new SnapshotBuilder.Input("sg", "陕甘库", 1, Instant.now(), NOW, Fx.SG_MINES,
                List.of(s), seenOf, seenOf, events, st, ok, ok, ok, ok, Set.of(), Map.of(), Set.of(), List.of())).mines().get(GJH);
    }

    private static Alarm open(String type, String start) {
        return Fx.alarm(type, CH4, type, D + start, null, "x", 0.0);
    }

    @Test
    void 进行中_合成一条_超限为主馈电异常伴生() {
        AlarmEvent p = platform(NOW.minusMinutes(5), null, 1.0, null);
        MineFacts m = facts(p, NOW, 0, open("003", "08:00:00"));
        assertThat(m.ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(p.key());
            assertThat(a.companions()).containsExactly("003");
            assertThat(a.value()).isEqualTo(1.5);
            assertThat(a.readingLost()).isFalse();
            assertThat(a.mergedFrom()).as("不从馈电异常那条接静音").isNull();
        });
        assertThat(m.ch4Trend().get(23)).as("当前小时算上平台判的峰值").isEqualTo(1.8);
    }

    @Test
    void 进行中_馈电异常又断了线_平台的照样为主_读数不可信() {
        MineFacts m = facts(platform(NOW.minusMinutes(5), null, 1.0, null), NOW, Codes.ST_SENSOR_FAULT, open("003", "11:55:00"), open("004", "11:58:00"));
        assertThat(m.ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().type()).isEqualTo("001");
            assertThat(a.companions()).containsExactly("003", "004");
            assertThat(a.readingLost()).isTrue();
        });
    }

    @Test
    void 进行中_矿上报着断电的_或平台只靠状态位判的_照旧只出矿上那条() {
        AlarmEvent p = platform(NOW.minusMinutes(5), null, 1.0, null);
        for (Alarm[] es : new Alarm[][] { { open("002", "11:55:00") }, { open("003", "11:55:00"), open("002", "11:56:00") }, { open("002", "11:55:00"), open("003", "11:56:00") } })
            assertThat(facts(p, NOW, 0, es).ongoing()).singleElement().satisfies(a -> assertThat(a.event().fromMine()).isTrue());
        AlarmEvent byStatus = platform(NOW.minusMinutes(5), null, null, null); // 只靠状态位的没有报警值
        assertThat(facts(byStatus, NOW, 0, open("003", "08:00:00")).ongoing()).singleElement().satisfies(a -> assertThat(a.event().fromMine()).isTrue());
    }

    @Test
    void 矿离线_离线前平台判着超限_馈电异常也报着_给的是超限() {
        AlarmEvent p = platform(NOW.minusMinutes(40), NOW.minusMinutes(16), 1.0, "MINE_OFFLINE");
        MineFacts m = facts(p, NOW.minusMinutes(15), 0, open("003", "08:00:00"));
        assertThat(m.offline()).isTrue();
        assertThat(m.gasBeforeOffline()).singleElement().satisfies(a -> {
            assertThat(a.event().key()).isEqualTo(p.key());
            assertThat(a.companions()).containsExactly("003");
        });
        MineFacts cut = facts(p, NOW.minusMinutes(15), 0, open("002", "08:00:00"));
        assertThat(cut.gasBeforeOffline()).singleElement().satisfies(a -> assertThat(a.event().type()).isEqualTo("002"));
    }

    // ================= 整条走一遍 =================

    private void reading(DbCollector c, String at, double v) {
        reading(D + at, D + at, v);
        src.sensors.set(0, ch4(at, v, 0)); // 实时表的报警状态一直是 003
        c.realtimeCycle();
    }

    private List<LiveAlarm> ongoing() {
        return snap.get().mines().get(GJH).ongoing();
    }

    @Test
    void 馈电异常挂了两小时_真超限出一条_恢复后退回馈电异常_超限的峰值留在最近恢复_补传的馈电异常不算对上() {
        src.full.add(Fx.alarm("1", CH4, "003", D + "08:00:00", null, "x", 0.0));
        DbCollector c = collector();
        reading(c, "10:00:30", 0.5);
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.event().type()).isEqualTo("003"));
        reading(c, "10:01:30", 1.2);
        reading(c, "10:02:30", 1.8);
        reading(c, "10:03:30", 1.4);
        assertThat(ongoing()).singleElement().satisfies(a -> {
            assertThat(a.event().source()).isEqualTo(AlarmEvent.REALTIME);
            assertThat(a.event().unreported()).isTrue();
            assertThat(a.companions()).containsExactly("003");
        });
        reading(c, "10:04:30", 0.4);
        assertThat(ongoing()).singleElement().satisfies(a -> assertThat(a.event().type()).isEqualTo("003"));
        MineFacts m = snap.get().mines().get(GJH);
        assertThat(new Incidents(m.events(), ongoing(), snap.get().now(), TallyProperties.defaults().merge()).ended()).singleElement().satisfies(e -> {
            assertThat(e.main().type()).isEqualTo("001");
            assertThat(e.peak()).isEqualTo(1.8);
        });
        // 出了判定器的内存以后对账：同时段的馈电异常不算"矿上后来补传了"，真补传了超限才算
        reading(c, "10:10:30", 0.4);
        reading(c, "10:11:30", 0.4);
        src.full.add(Fx.alarm("2", CH4, "003", D + "10:02:00", D + "10:03:00", "x", 0.0));
        c.reconcile();
        assertThat(rows()).singleElement().satisfies(r -> assertThat(r).containsEntry("ycbj_match_state", "UNREPORTED").containsEntry("peak_value", 1.8));
        src.full.add(Fx.alarm("3", CH4, "001", D + "10:01:20", D + "10:04:00", "x", 1.8));
        c.reconcile();
        assertThat(rows()).singleElement().satisfies(r -> assertThat(r).containsEntry("ycbj_match_state", "LATE_MERGED")
                .containsEntry("matched_ycbj_key", CH4 + "|001|" + D + "10:01:20"));
    }
}
