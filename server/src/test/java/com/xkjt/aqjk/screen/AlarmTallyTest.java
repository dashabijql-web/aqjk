package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.screen.AlarmTally.Day;
import com.xkjt.aqjk.screen.AlarmTally.Hour;
import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.Rows.Alarm;

class AlarmTallyTest {

    private static List<AlarmEvent> events(Alarm... rows) {
        AlarmBook b = new AlarmBook();
        b.replaceAll(List.of(rows));
        return b.events(c -> null, Fx.rules());
    }

    private static final String FAN = code(GJH, "1001", "A11TX01");
    private static final String CO = code(XINAN, "0004", "A16TX02");
    private static final String SMOKE = code(GJH, "1008", "0320408D");

    @Test
    void 今日报警_超限加断电同一时刻算一次_故障另算_标校不算() {
        List<AlarmEvent> ev = events(
                alarm("1", FAN, "001", "2026-12-10 16:20:35", "2026-12-10 16:20:49", "x"),
                alarm("2", FAN, "002", "2026-12-10 16:20:35", "2026-12-10 16:20:49", "x"),
                alarm("3", FAN, "001", "2026-12-10 16:23:09", "2026-12-10 16:23:23", "x"),
                alarm("4", SMOKE, "004", "2026-12-10 21:35:11", null, "x"),
                alarm("5", CO, "007", "2026-12-10 10:00:00", "2026-12-10 10:03:00", "x"),
                // 昨天：16:00 之前的算进"较昨日"，之后的不算
                alarm("6", FAN, "001", "2026-12-09 15:00:00", "2026-12-09 15:10:00", "x"),
                alarm("7", FAN, "001", "2026-12-09 23:00:00", "2026-12-09 23:10:00", "x"));
        Day d = AlarmTally.day(ev, t("2026-12-10 22:00:00"), Merge.NONE);
        assertThat(d.alarmToday()).isEqualTo(2);
        assertThat(d.faultToday()).isEqualTo(1);
        assertThat(d.alarmYesterday()).isEqualTo(1); // 23:00 那条在"昨天此刻（22:00）"之后
    }

    @Test
    void 零点一过今天从零算() {
        List<AlarmEvent> ev = events(alarm("1", FAN, "001", "2026-12-10 23:59:50", null, "x"),
                alarm("2", FAN, "001", "2026-12-11 00:00:05", null, "x"));
        Day d = AlarmTally.day(ev, t("2026-12-11 00:00:10"), Merge.NONE);
        assertThat(d.alarmToday()).isEqualTo(1);
        assertThat(d.alarmYesterday()).isZero(); // "较昨日"比的是昨天 0 点到 00:00:10，23:59:50 那条不在里面
    }

    @Test
    void 逐小时_当前小时和前一天同一时段都只数到此刻() {
        LocalDateTime now = t("2026-12-10 21:30:00");
        List<AlarmEvent> ev = events(
                alarm("1", FAN, "001", "2026-12-10 21:10:00", null, "x"),
                alarm("2", FAN, "002", "2026-12-10 21:10:00", null, "x"), // 同一时刻，算一次
                alarm("3", SMOKE, "004", "2026-12-10 20:59:59", null, "x"),
                alarm("4", CO, "007", "2026-12-10 21:01:00", "2026-12-10 21:04:00", "x"),
                alarm("5", FAN, "001", "2026-12-09 21:20:00", null, "x"), // 昨天同一小时、此刻之前
                alarm("6", FAN, "001", "2026-12-09 21:40:00", null, "x"), // 昨天同一小时、此刻之后：不算
                alarm("7", FAN, "001", "2026-12-09 21:20:00", null, "x"), // 和 5 是重复行
                alarm("8", FAN, "001", "2026-12-09 22:30:00", null, "x"), // 24 小时窗口的第一个小时（昨天 22 时），算实线
                alarm("9", FAN, "001", "2026-12-10 21:40:00", null, "x")); // 开始时间比此刻晚 10 分钟：超过 5 分钟容差，不算
        List<Hour> h = AlarmTally.hourly(ev, now, 24, Merge.NONE);
        assertThat(h).hasSize(24);
        Hour cur = h.get(23);
        assertThat(cur.start()).isEqualTo(t("2026-12-10 21:00:00"));
        assertThat(cur.alarm()).isEqualTo(1);
        assertThat(cur.info()).isEqualTo(1);
        assertThat(cur.alarmPrev()).isEqualTo(1);
        assertThat(h.get(22).fault()).isEqualTo(1);
        assertThat(h.get(0).start()).isEqualTo(t("2026-12-09 22:00:00"));
        assertThat(h.get(0).alarm()).isEqualTo(1);
        assertThat(h.get(0).alarmPrev()).isZero();
        assertThat(h.stream().mapToInt(Hour::alarm).sum()).isEqualTo(2);
    }

    @Test
    void 矿时钟快_11_晚5分钟以内当成现在_三处一致_更晚的都不算() {
        LocalDateTime now = t("2026-12-10 21:59:10");
        List<AlarmEvent> ev = events(alarm("1", CO, "001", "2026-12-10 22:00:20", null, "x"), // 哈密那样快 70 秒
                alarm("2", CO, "001", "2026-12-10 22:20:00", null, "x")); // 快了 20 分钟：时钟错乱，先不算
        assertThat(AlarmTally.day(ev, now, Merge.NONE).alarmToday()).isEqualTo(1);
        List<Hour> h = AlarmTally.hourly(ev, now, 24, Merge.NONE);
        assertThat(h.get(23).start()).isEqualTo(t("2026-12-10 21:00:00"));
        assertThat(h.get(23).alarm()).isEqualTo(1);
        assertThat(h.stream().mapToInt(Hour::alarm).sum()).isEqualTo(1);
        assertThat(AlarmTally.gasOver(ev, SensorKind.CO, now, 24, Merge.NONE)).isEqualTo(1);
        // 23:59:10 时开始在次日 00:00:20 的：算今天
        List<AlarmEvent> ev2 = events(alarm("3", CO, "001", "2026-12-11 00:00:20", null, "x"));
        assertThat(AlarmTally.day(ev2, t("2026-12-10 23:59:10"), Merge.NONE).alarmToday()).isEqualTo(1);
    }

    @Test
    void CO超限次数只算井下环境CO的超限() {
        List<AlarmEvent> ev = new ArrayList<>(events(
                alarm("1", CO, "001", "2026-12-10 21:10:00", "2026-12-10 21:20:00", "x"),
                alarm("2", CO, "001", "2026-12-09 21:10:00", "2026-12-09 21:20:00", "x"), // 24 小时以前
                alarm("3", CO, "007", "2026-12-10 10:00:00", "2026-12-10 10:03:00", "x"),
                alarm("4", FAN, "001", "2026-12-10 21:00:00", null, "x")));
        assertThat(AlarmTally.gasOver(ev, SensorKind.CO, t("2026-12-10 22:00:00"), 24, Merge.NONE)).isEqualTo(1);
        assertThat(AlarmTally.gasOver(ev, SensorKind.CH4, t("2026-12-10 22:00:00"), 24, Merge.NONE)).isZero();
    }
}
