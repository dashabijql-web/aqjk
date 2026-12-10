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
}
