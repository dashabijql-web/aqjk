package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class AlarmBookTest {

    private final SensorRules rules = Fx.rules();

    @Test
    void 原因与处置按填报时间成对取_迟到的空重传不覆盖_不串事件() {
        var b = new AlarmBook();
        String sensor = code(GJH, "0004", "A1");
        var start = t("2026-12-10 21:00:00");
        var end = start.plusMinutes(7);
        var old = MineReport.of("最初原因", "旧措施", "2026-12-10 21:15:00");
        var latest = MineReport.of(" 修订原因 ", "  ", "2026-12-10 21:20:00");
        assertThat(latest.reason()).isEqualTo("修订原因");
        assertThat(latest.handle()).isNull();
        assertThat(MineReport.of(" ", null, "x")).isNull();
        b.replaceAll(List.of(
                new Rows.Alarm("1", sensor, GJH, "回风", "ppm", "001", start, end, true, 30., "2026-12-11 01:00:00", null, old),
                new Rows.Alarm("2", sensor, GJH, "回风", "ppm", "001", start, end, true, 32., "2026-12-10 21:20:00", null, latest),
                new Rows.Alarm("3", sensor, GJH, "回风", "ppm", "001", start, end, true, 34., "2026-12-11 02:00:00"),
                new Rows.Alarm("4", sensor, GJH, "回风", "ppm", "001", end, null, false, 27., "2026-12-11 02:00:00")));
        var events = b.events(c -> null, rules);
        assertThat(events).hasSize(2);
        assertThat(events.get(0).report()).isNull();
        assertThat(events.get(1).withMergedFrom("p").withEnd(end, true).report()).isEqualTo(latest);
        assertThat(events.get(1).maxValue()).isEqualTo(34.);
    }

    @Test
    void 重复行合成一条_已结束的优先() {
        String s = code(GJH, "1009", "0270515D");
        AlarmBook b = new AlarmBook();
        // 郭家河 12-02 15:45:45 的真实情况：一行没结束（孤儿）+ 一行已结束，开始时间相同
        b.replaceAll(List.of(alarm("1", s, "004", "2026-12-02 15:45:45", null, "2026-12-02 15:46:24"),
                alarm("2", s, "004", "2026-12-02 15:45:45", "2026-12-02 15:47:30", "2026-12-02 16:01:06")));
        List<AlarmEvent> ev = b.events(c -> null, rules);
        assertThat(ev).hasSize(1);
        assertThat(ev.get(0).ended()).isTrue();
        assertThat(ev.get(0).end()).isEqualTo(t("2026-12-02 15:47:30"));
        assertThat(ev.get(0).key()).isEqualTo(s + "|004|2026-12-02 15:45:45");
        assertThat(ev.get(0).sensorType()).isEqualTo("1009"); // 实时表里没有：从编码里取
    }

    @Test
    void 七行一样的也只算一条_被旧系统写成管理员的照样能挑() {
        String s = code(XINAN, "1008", "A11TX01");
        AlarmBook b = new AlarmBook();
        b.replaceAll(List.of(alarm("1", s, "004", "2026-12-02 10:17:28", "2026-12-02 10:17:54", "2026-12-02 10:59:54"),
                alarm("2", s, "004", "2026-12-02 10:17:28", "2026-12-02 10:17:54", "管理员"),
                alarm("3", s, "004", "2026-12-02 10:17:28", "2026-12-02 10:17:54", "2026-12-03 10:09:54")));
        assertThat(b.events(c -> null, rules)).hasSize(1);
    }

    @Test
    void 重复行_13_被写成管理员的那行不优先() {
        String s = code(XINAN, "1008", "A11TX01");
        Rows.Alarm bad = new Rows.Alarm("9", s, XINAN, "坏行", null, "004", t("2026-12-02 10:17:28"), t("2026-12-02 10:17:54"), true,
                null, "管理员");
        Rows.Alarm good = new Rows.Alarm("1", s, XINAN, "好行", null, "004", t("2026-12-02 10:17:28"), t("2026-12-02 10:17:54"), true,
                null, "2026-12-02 10:59:54");
        AlarmBook b = new AlarmBook();
        b.replaceAll(List.of(bad, good));
        assertThat(b.events(c -> null, rules).get(0).address()).isEqualTo("好行");
    }

    @Test
    void 增量按ID覆盖_没结束的变结束() {
        String s = code(XINAN, "0004", "A16TX02");
        AlarmBook b = new AlarmBook();
        b.replaceAll(List.of(alarm("9", s, "001", "2026-12-10 21:00:00", null, "2026-12-10 21:00:10")));
        assertThat(b.events(c -> null, rules).get(0).ended()).isFalse();
        b.merge(List.of(alarm("9", s, "001", "2026-12-10 21:00:00", "2026-12-10 21:12:00", "2026-12-10 21:12:05")));
        assertThat(b.size()).isEqualTo(1);
        AlarmEvent e = b.events(c -> null, rules).get(0);
        assertThat(e.ended()).isTrue();
        assertThat(e.gas()).isEqualTo(SensorKind.CO);
    }

    @Test
    void 清旧的只清已结束的() {
        AlarmBook b = new AlarmBook();
        b.replaceAll(List.of(alarm("1", code(GJH, "1008", "A"), "004", "2026-01-05 08:00:00", null, "2026-01-05 08:00:10"),
                alarm("2", code(GJH, "1008", "B"), "004", "2026-01-05 08:00:00", "2026-01-05 08:01:00", "2026-01-05 08:01:10"),
                alarm("3", code(GJH, "1008", "C"), "004", "2026-12-10 08:00:00", "2026-12-10 08:01:00", "2026-12-10 08:01:10")));
        b.prune(t("2026-11-05 00:00:00"));
        assertThat(b.events(c -> null, rules)).extracting(AlarmEvent::sensor)
                .containsExactlyInAnyOrder(code(GJH, "1008", "A"), code(GJH, "1008", "C"));
    }

    @Test
    void 管道里的CO不算气体() {
        AlarmBook b = new AlarmBook();
        Rows.Alarm a = new Rows.Alarm("1", code(GJH, "0004", "X"), GJH, "抽采管道一氧化碳", null, "001", t("2026-12-10 10:00:00"),
                null, false, 60.0, "2026-12-10 10:00:01");
        b.replaceAll(List.of(a));
        assertThat(b.events(c -> null, rules).get(0).gas()).isNull();
    }

    @Test
    void 年份_一月初连上去年的表() {
        assertThat(OracleSource.alarmYears(t("2027-01-03 08:00:00"), 35)).containsExactly(2026, 2027);
        assertThat(OracleSource.alarmYears(t("2027-02-04 08:00:00"), 35)).containsExactly(2026, 2027);
        assertThat(OracleSource.alarmYears(t("2027-02-05 08:00:00"), 35)).containsExactly(2027);
        assertThat(OracleSource.alarmYears(t("2026-12-10 21:00:00"), 35)).containsExactly(2026);
        // #2：12-31 深夜时钟快的矿的报警已经进了明年的表
        assertThat(OracleSource.alarmYears(t("2026-12-31 23:59:10"), 35)).containsExactly(2026, 2027);
    }

    @Test
    void 当月统计表看不到算出错_以前月份看不到跳过() {
        var parts = List.of(new com.xkjt.aqjk.oracle.TableCatalog.Part(null, "SENSOR_STATISTIC_202611", "2026-11-30 23:00:00",
                "2026-12-01 00:00:00"),
                new com.xkjt.aqjk.oracle.TableCatalog.Part(null, "SENSOR_STATISTIC_202612", "2026-12-01 00:00:00", "2026-12-01 00:05:00"));
        assertThat(OracleSource.missingCurrent(parts, t("2026-12-01 00:00:10"))).isEqualTo("SENSOR_STATISTIC_202612");
        assertThat(OracleSource.missingCurrent(parts.subList(0, 1), t("2026-11-30 23:55:00"))).isEqualTo("SENSOR_STATISTIC_202611");
        assertThat(OracleSource.missingCurrent(parts.subList(0, 1), t("2026-12-01 00:00:10"))).isNull();
    }

    // ================= 低于下限报的写下限（3.11a） =================

    /** 风速测点：上限 6、下限 0.25，此刻读数 now */
    private static Rows.Sensor wind(String code, Double max, Double min, Double now) {
        return new Rows.Sensor(code, GJH, GJH + "-S1", "0002", "回风风速", max, "m/s", now, null, null, 0, t("2026-12-11 10:05:00"), null, null,
                min, null, null, null, "MN");
    }

    private AlarmEvent one(Rows.Sensor s, String type, String end, Double max, Double min) {
        AlarmBook b = new AlarmBook();
        b.replaceAll(List.of(new Rows.Alarm("1", s.code(), GJH, "回风风速", "m/s", type, t("2026-12-11 10:00:00"), end == null ? null : t(end),
                end != null, max, "2026-12-11 10:00:10", min)));
        return b.events(c -> s, rules).get(0);
    }

    @Test
    void 风速低于下限报的_报警值给下限_读数给最小值() {
        String w = code(GJH, "0002", "W1");
        // 进行中：报警表的读数还没填，看此刻读数
        assertThat(one(wind(w, 6.0, 0.25, 0.1), "001", null, null, null)).satisfies(e -> {
            assertThat(e.low()).isTrue();
            assertThat(e.alarmValue()).isEqualTo(0.25);
        });
        // 已结束：看报警期间的读数，不看此刻读数（此刻早恢复了）；正好等于下限也算
        assertThat(one(wind(w, 6.0, 0.25, 6.5), "001", "2026-12-11 10:02:00", 0.4, 0.25)).satisfies(e -> {
            assertThat(e.low()).isTrue();
            assertThat(e.alarmValue()).isEqualTo(0.25);
            assertThat(e.maxValue()).isEqualTo(0.25);
        });
        // 上限填 0（井口温度）
        assertThat(one(wind(w, 0.0, 2.0, 5.0), "001", "2026-12-11 10:02:00", 2.9, 0.9).alarmValue()).isEqualTo(2.0);
    }

    @Test
    void 超过上限的_没下限的_看不出来的_照旧给上限() {
        String w = code(GJH, "0002", "W1");
        assertThat(one(wind(w, 6.0, 0.25, 6.4), "001", null, null, null)).satisfies(e -> {
            assertThat(e.low()).isFalse();
            assertThat(e.alarmValue()).isEqualTo(6.0);
        });
        assertThat(one(wind(w, 6.0, 0.25, 6.4), "001", null, 0.0, 0.0).low()).isFalse(); // 刚开始、报警表填的 0，此刻就超着上限
        assertThat(one(wind(w, 6.0, 0.25, 5.0), "001", "2026-12-11 10:02:00", 6.3, 0.1).low()).isFalse(); // 期间到过上限
        assertThat(one(wind(w, 6.0, 0.25, 0.1), "001", "2026-12-11 10:02:00", null, null).low()).isFalse(); // 结束了、没有读数
        assertThat(one(wind(w, 0.0, 18.5, 20.9), "001", "2026-12-11 10:02:00", 25.0, 23.0).low()).isFalse(); // 森泰氧气：上限没设、25 报的
        assertThat(one(wind(w, 6.0, 0.0, 0.0), "001", null, 0.0, 0.0).alarmValue()).isEqualTo(6.0); // 下限填 0 当没有
        assertThat(one(wind(w, 6.0, 0.25, 0.1), "003", null, null, null).low()).isFalse(); // 馈电异常和读数高低无关
        // 甲烷不看下限
        String g = code(GJH, "0001", "A1");
        Rows.Sensor ch4 = new Rows.Sensor(g, GJH, GJH + "-S1", "0001", "甲烷", 1.0, "%", 0.0, null, null, 0, t("2026-12-11 10:05:00"), null, null,
                0.1, null, null, null, "MN");
        assertThat(one(ch4, "001", null, 0.0, 0.0).low()).isFalse();
    }
}
