package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.Incidents.Ended;
import com.xkjt.aqjk.screen.Incidents.Repeat;
import com.xkjt.aqjk.screen.MineFacts.GasRemoved;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.ScreenView.AlarmRow;

/** 列表合成一行行（计划 3.10b）和接口行的新字段（3.10c）。 */
class IncidentsTest {

    private static final LocalDateTime NOW = t("2026-12-11 12:00:00");
    private static final Merge M3 = new Merge(Duration.ofMinutes(3), false);
    private static final String CO = code(XINAN, "0004", "A"), O2 = code(XINAN, "0012", "B");

    private static AlarmEvent mine(String sensor, String type, String start, String end, Double max) {
        LocalDateTime s = t("2026-12-11 " + start);
        return new AlarmEvent(sensor + "|" + type + "|2026-12-11 " + start, sensor.substring(0, 12), sensor, Codes.typeFromCode(sensor),
                sensor.equals(CO) ? SensorKind.CO : null, type, s, end == null ? null : t("2026-12-11 " + end), end != null, "地址", null, max, 24.0);
    }

    private static AlarmEvent platform(String sensor, String start, String end, double peak, double limit, String source, String closeReason,
            int repeat, boolean unreported) {
        boolean stat = AlarmEvent.STAT.equals(source);
        return new AlarmEvent((stat ? "STAT|" : "RT|") + sensor + "|HIGH|2026-12-11 " + start, sensor.substring(0, 12), sensor,
                Codes.typeFromCode(sensor), sensor.equals(CO) ? SensorKind.CO : null, "001", t("2026-12-11 " + start),
                end == null ? null : t("2026-12-11 " + end), end != null, "地址", null, peak, limit, source, closeReason, repeat, stat, unreported,
                null, sensor.equals(O2));
    }

    private static LiveAlarm live(AlarmEvent e, String... companions) {
        return new LiveAlarm(e, List.of(companions), 30.0, null, null, false, null, null);
    }

    private static Incidents of(Merge m, List<LiveAlarm> live, AlarmEvent... es) {
        return new Incidents(List.of(es), live, NOW, m);
    }

    // ================= 已结束的合成一行 =================

    @Test
    void 先超限后馈电异常_合成一条_超限为主_结束取最后的_时长只算超限的_读数取最厉害的() {
        Incidents in = of(M3, List.of(), mine(CO, "001", "10:00:00", "10:01:00", 40.0), mine(CO, "001", "10:02:00", "10:04:00", 31.0),
                mine(CO, "003", "10:05:00", "10:30:00", 0.0));
        assertThat(in.ended()).singleElement().satisfies(e -> {
            assertThat(e.main().key()).as("同类型取最后那条").isEqualTo(CO + "|001|2026-12-11 10:02:00");
            assertThat(e.companions()).containsExactly("003");
            assertThat(e.times()).isEqualTo(3);
            assertThat(e.firstStart()).isEqualTo(t("2026-12-11 10:00:00"));
            assertThat(e.end()).isEqualTo(t("2026-12-11 10:30:00"));
            assertThat(e.seconds()).isEqualTo(180);
            assertThat(e.peak()).isEqualTo(40.0);
        });
    }

    @Test
    void 超限和断电同一时刻_算一次_重叠的时长不重复算() {
        Incidents in = of(M3, List.of(), mine(CO, "001", "10:00:00", "10:05:00", 40.0), mine(CO, "002", "10:00:00", "10:07:00", 40.0),
                mine(CO, "001", "10:04:00", "10:06:00", 33.0)); // 上一条没结束又报了一条
        assertThat(in.ended()).singleElement().satisfies(e -> {
            assertThat(e.times()).isEqualTo(2);
            assertThat(e.companions()).containsExactly("002");
            assertThat(e.seconds()).isEqualTo(360);
            assertThat(e.end()).isEqualTo(t("2026-12-11 10:07:00"));
        });
    }

    @Test
    void 同一时刻的断线并给超限做伴生_后面又断的断线单独一行() {
        Incidents in = of(M3, List.of(), mine(CO, "001", "10:00:00", "10:01:00", 40.0), mine(CO, "004", "10:00:00", "10:01:00", null),
                mine(CO, "004", "10:02:00", "10:02:30", null), mine(CO, "004", "10:03:00", "10:03:30", null));
        assertThat(in.ended()).extracting(e -> e.main().type() + " ×" + e.times() + " " + e.companions())
                .containsExactlyInAnyOrder("001 ×1 [004]", "004 ×2 []");
    }

    @Test
    void 间隔填0_气体不合并_跨零点_都不合() {
        AlarmEvent a = mine(CO, "001", "10:00:00", "10:01:00", 40.0), b = mine(CO, "001", "10:02:00", "10:03:00", 40.0);
        assertThat(of(Merge.NONE, List.of(), a, b).ended()).hasSize(2);
        assertThat(of(new Merge(Duration.ofMinutes(3), true), List.of(), a, b).ended()).as("甲烷 / CO 不合并的开关").hasSize(2);
        assertThat(of(M3, List.of(), a, b).ended()).hasSize(1);
        AlarmEvent late = new AlarmEvent("late", XINAN, CO, "0004", SensorKind.CO, "001", t("2026-12-10 23:59:00"), t("2026-12-10 23:59:30"), true,
                null, null, 30.0, 24.0);
        assertThat(of(M3, List.of(), late, mine(CO, "001", "00:00:30", "00:01:00", 30.0)).ended()).as("按自然日切").hasSize(2);
    }

    @Test
    void 结束时间读不出来的_结束和时长是null_能读出来的照算() {
        AlarmEvent bad = new AlarmEvent("bad", XINAN, CO, "0004", SensorKind.CO, "001", t("2026-12-11 10:00:00"), null, true, null, null, 30.0, 24.0);
        assertThat(of(M3, List.of(), bad).ended()).singleElement().satisfies(e -> {
            assertThat(e.end()).isNull();
            assertThat(e.seconds()).isNull();
        });
        assertThat(of(M3, List.of(), bad, mine(CO, "001", "10:01:00", "10:02:00", 30.0)).ended()).singleElement().satisfies(e -> {
            assertThat(e.end()).isEqualTo(t("2026-12-11 10:02:00"));
            assertThat(e.seconds()).isEqualTo(60);
        });
    }

    @Test
    void 矿上时钟错乱_开始比现在晚很多的_列表照给() {
        assertThat(of(M3, List.of(), mine(CO, "001", "13:00:00", "13:01:00", 40.0)).ended()).hasSize(1);
    }

    @Test
    void 标校不给_没结束又不在进行中的老孤儿不给() {
        assertThat(of(M3, List.of(), mine(CO, "007", "10:00:00", "10:05:00", null), mine(CO, "001", "09:00:00", null, 40.0)).ended()).isEmpty();
    }

    @Test
    void 平台判的低于下限的_取最小的读数() {
        Incidents in = of(M3, List.of(), platform(O2, "10:00:00", "10:01:00", 17.0, 18.5, AlarmEvent.REALTIME, "ENTERED_CALIBRATION", 1, true),
                platform(O2, "10:02:00", "10:03:00", 18.0, 18.5, AlarmEvent.REALTIME, "VALUE_RECOVERED", 1, true));
        assertThat(in.ended()).singleElement().satisfies(e -> assertThat(e.peak()).isEqualTo(17.0));
    }

    // ================= 进行中的 =================

    @Test
    void 刚结束又报的_并进进行中那条写第几次_不另出一行() {
        AlarmEvent now = mine(CO, "001", "11:58:00", null, 40.0);
        Incidents in = of(M3, List.of(live(now)), mine(CO, "001", "11:50:00", "11:51:00", 40.0), mine(CO, "001", "11:53:00", "11:56:00", 40.0), now);
        assertThat(in.ended()).isEmpty();
        assertThat(in.repeatOf(now)).isEqualTo(new Repeat(3, t("2026-12-11 11:50:00")));
    }

    @Test
    void 超限刚结束又报馈电异常_超限照给一行_不藏进进行中那条() {
        AlarmEvent feed = mine(CO, "003", "11:58:00", null, null);
        Incidents in = of(M3, List.of(live(feed)), mine(CO, "001", "11:50:00", "11:57:00", 40.0), feed);
        assertThat(in.ended()).singleElement().satisfies(e -> {
            assertThat(e.main().type()).isEqualTo("001");
            assertThat(e.companions()).isEmpty();
        });
        assertThat(in.repeatOf(feed)).isEqualTo(new Repeat(1, t("2026-12-11 11:58:00")));
    }

    @Test
    void 平台判的_3分钟内又越限的次数算进去() {
        AlarmEvent p = platform(CO, "11:58:00", null, 40, 24, AlarmEvent.REALTIME, null, 3, true);
        assertThat(of(M3, List.of(live(p)), p).repeatOf(p)).isEqualTo(new Repeat(3, t("2026-12-11 11:58:00")));
        assertThat(of(M3, List.of(live(p)), mine(CO, "001", "11:56:00", "11:57:00", 30.0), p).repeatOf(p).times()).isEqualTo(4);
        assertThat(of(Merge.NONE, List.of(live(p)), mine(CO, "001", "11:56:00", "11:57:00", 30.0), p).repeatOf(p).times()).isEqualTo(3);
    }

    // ================= 接口行 =================

    private static ScreenView view(List<LiveAlarm> ongoing, List<GasRemoved> removed, AlarmEvent... events) {
        Map<String, MineFacts> mines = new HashMap<>();
        mines.put(XINAN, facts(XINAN, ongoing, removed, List.of(events)));
        mines.put(GJH, facts(GJH, List.of(), List.of(), List.of()));
        Part ok = Part.NEVER.ok(Instant.now());
        List<DbSnapshot> snaps = List.of(new DbSnapshot("sg", "陕甘库", 1, Instant.now(), NOW, ok, ok, ok, ok, mines));
        return new ScreenProjector(() -> snaps, ScreenProjectorTest.PROPS, Clock.systemDefaultZone(), TallyProperties.defaults())
                .build(snaps, Set.of(XINAN, GJH));
    }

    private static MineFacts facts(String mine, List<LiveAlarm> ongoing, List<GasRemoved> removed, List<AlarmEvent> events) {
        List<Double> none = java.util.Collections.nCopies(24, null);
        List<MineFacts.KindCount> kinds = java.util.Arrays.stream(SensorKind.values()).map(k -> new MineFacts.KindCount(k, 0, 0)).toList();
        return new MineFacts(mine, "矿", null, "sg", true, true, NOW, NOW, false, 1, 1, 1, kinds, null, null, none, none, events, ongoing, List.of(),
                removed, List.of(), null);
    }

    @Test
    void 接口行_来源_小标_统计判的时长是估的_怎么结束的() {
        AlarmEvent stat = platform(CO, "11:00:00", "11:00:00", 35, 24, AlarmEvent.STAT, "STAT_POINT", 1, true);
        AlarmEvent off = platform(O2, "10:00:00", "10:05:00", 17, 18.5, AlarmEvent.REALTIME, "MINE_OFFLINE", 2, true);
        AlarmEvent wait = platform(code(XINAN, "0004", "C"), "11:59:30", null, 30, 24, AlarmEvent.REALTIME, null, 1, false);
        ScreenView v = view(List.of(live(wait)), List.of(), stat, off, wait, mine(code(XINAN, "1001", "F"), "001", "09:00:00", "09:01:00", null));
        assertThat(v.alarms()).hasSize(4);
        AlarmRow w = v.alarms().get(0), s = v.alarms().get(1), o = v.alarms().get(2), m = v.alarms().get(3);
        assertThat(w.source()).isEqualTo("REALTIME");
        assertThat(w.unreported()).as("还在等矿上的记录：不加小标").isFalse();
        assertThat(w.ongoing()).isTrue();
        assertThat(s.source()).isEqualTo("STAT");
        assertThat(s.unreported()).isTrue();
        assertThat(s.durationEstimated()).isTrue();
        assertThat(s.seconds()).isZero();
        assertThat(s.closeReason()).isEqualTo("STAT_POINT");
        assertThat(s.value()).isEqualTo(35.0);
        assertThat(o.closeReason()).isEqualTo("MINE_OFFLINE");
        assertThat(o.repeatCount()).isEqualTo(2);
        assertThat(o.durationEstimated()).isFalse();
        assertThat(m.source()).isEqualTo("MINE");
        assertThat(m.unreported()).isFalse();
        assertThat(m.closeReason()).isNull();
        assertThat(m.mergedFromId()).isNull();
        assertThat(m.firstStart()).isEqualTo(m.start());
        // KPI：原始 4 条里 3 条是平台判的，矿上原始上报 = 4 − 3
        assertThat(v.kpi().alarmTodayRaw()).isEqualTo(4);
        assertThat(v.kpi().alarmTodayPlatform()).isEqualTo(3);
    }

    @Test
    void 同一时刻矿上也报了的_不算平台判出的() {
        AlarmEvent p = platform(CO, "11:00:00", "11:01:00", 35, 24, AlarmEvent.REALTIME, "VALUE_RECOVERED", 1, true);
        assertThat(view(List.of(), List.of(), p, mine(CO, "002", "11:00:00", "11:01:00", 35.0)).kpi().alarmTodayPlatform()).isZero();
    }

    @Test
    void 接口行_读数不可信_读数已回落_从哪条接过来() {
        AlarmEvent a = mine(CO, "001", "11:00:00", null, 40.0);
        AlarmRow r = view(List.of(new LiveAlarm(a, List.of("004"), 0.0, null, null, true, null, "RT|x")), List.of(), a).alarms().get(0);
        assertThat(r.readingLost()).isTrue();
        assertThat(r.value()).as("断线前峰值").isEqualTo(40.0);
        assertThat(r.recoveredSince()).isNull();
        assertThat(r.mergedFromId()).isEqualTo("RT|x");
        AlarmRow back = view(List.of(new LiveAlarm(a, List.of(), 3.0, null, null, false, t("2026-12-11 11:30:00"), null)), List.of(), a).alarms().get(0);
        assertThat(back.readingLost()).isFalse();
        assertThat(back.value()).isEqualTo(3.0);
        assertThat(back.recoveredSince()).isEqualTo("2026-12-11 11:30:00");
        // 已结束的也带着从哪条接过来
        assertThat(view(List.of(), List.of(), mine(CO, "001", "11:00:00", "11:05:00", 40.0).withMergedFrom("RT|y")).alarms().get(0).mergedFromId())
                .isEqualTo("RT|y");
    }

    @Test
    void 接口行_报着气体被删的测点_单独给_不算进行中() {
        AlarmEvent a = mine(CO, "001", "11:00:00", null, 40.0);
        ScreenView v = view(List.of(), List.of(new GasRemoved(new LiveAlarm(a, List.of("002"), null, null, null, true, null, null),
                t("2026-12-11 11:40:00"))), a);
        var row = v.mines().stream().filter(m -> m.code().equals(XINAN)).findFirst().orElseThrow();
        assertThat(row.gasRemoved()).singleElement().satisfies(r -> {
            assertThat(r.removedAt()).isEqualTo("2026-12-11 11:40:00");
            assertThat(r.alarm().id()).isEqualTo(a.key());
            assertThat(r.alarm().value()).isEqualTo(40.0);
            assertThat(r.alarm().companions()).containsExactly("002");
        });
        assertThat(row.alarmNow()).isZero();
        assertThat(v.alarms()).isEmpty();
        assertThat(v.mines().stream().filter(m -> m.code().equals(GJH)).findFirst().orElseThrow().gasRemoved()).isEmpty();
    }
}
