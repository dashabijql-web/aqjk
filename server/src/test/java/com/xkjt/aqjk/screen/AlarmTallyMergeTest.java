package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmTally.Day;
import com.xkjt.aqjk.screen.AlarmTally.Hour;
import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.Codes.Level;
import com.xkjt.aqjk.screen.Rows.Alarm;

/**
 * 短时间反复报的合成一次（计划"实时值判出的报警也算"3.7b；规则见 {@link AlarmTally.Merge}，Gemini 第十四轮补问点名要测的：
 * 一串反复跳的压成一次、跨零点不跨日、孤儿不吞后面的、间隔填 0 回到原口径）。
 */
class AlarmTallyMergeTest {

    private static final Merge M3 = new Merge(Duration.ofSeconds(180), false);
    private static final Merge M3_GAS = new Merge(Duration.ofSeconds(180), true);
    private static final Merge M0 = new Merge(Duration.ZERO, false);

    /** 郭家河的局扇（开关量 1001，001 / 003 报警档，004 断线故障档） */
    private static final String FAN = code(GJH, "1001", "A11TX01");
    private static final String FAN2 = code(GJH, "1001", "A11TX02");
    /** 新安井下 CO */
    private static final String CO = code(XINAN, "0004", "A16TX02");

    private static int ids;

    private static List<AlarmEvent> events(List<Alarm> rows) {
        AlarmBook b = new AlarmBook();
        b.replaceAll(rows);
        return b.events(c -> null, Fx.rules());
    }

    private static Alarm a(String sensor, String type, String start, String end) {
        return alarm(String.valueOf(++ids), sensor, type, start, end, "x");
    }

    /** 一个测点从 from 起每 every 秒报一次、每次 hold 秒就结束，共 n 次（赛尔六矿那个馈电测点 12-11 就是几十秒一次，一天 515 条）。 */
    private static List<Alarm> chatter(String sensor, String type, String from, int n, int every, int hold) {
        List<Alarm> out = new ArrayList<>();
        LocalDateTime s = t(from);
        for (int i = 0; i < n; i++) {
            LocalDateTime st = s.plusSeconds((long) i * every);
            out.add(a(sensor, type, DbTime.fmt(st), DbTime.fmt(st.plusSeconds(hold))));
        }
        return out;
    }

    private static List<Alarm> concat(List<Alarm> a, List<Alarm> b) {
        List<Alarm> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    @Test
    void 反复跳的一串算一次_原始条数照数_算在第一条开始的小时() {
        List<AlarmEvent> ev = events(concat(chatter(FAN, "001", "2026-12-11 08:30:00", 60, 60, 5), // 08:30～09:29，每分钟一次
                chatter(FAN, "001", "2026-12-11 10:00:00", 10, 50, 3))); // 隔了半个多小时又来一串
        LocalDateTime now = t("2026-12-11 12:00:00");
        Day d = AlarmTally.day(ev, now, M3);
        assertThat(d.alarmToday()).isEqualTo(2);
        assertThat(d.alarmTodayRaw()).isEqualTo(70);
        Day raw = AlarmTally.day(ev, now, Merge.NONE);
        assertThat(raw.alarmToday()).isEqualTo(70);
        assertThat(raw.alarmTodayRaw()).isEqualTo(70);

        List<Hour> h = AlarmTally.hourly(ev, now, 24, M3);
        assertThat(hourOf(h, 8).alarm()).isEqualTo(1);
        assertThat(hourOf(h, 9).alarm()).isZero(); // 09 点那 30 条并进 08:30 那一次
        assertThat(hourOf(h, 10).alarm()).isEqualTo(1);
        assertThat(h.stream().mapToInt(Hour::alarm).sum()).isEqualTo(d.alarmToday());
    }

    @Test
    void 间隔不到3分钟才并_正好3分钟的不并() {
        LocalDateTime now = t("2026-12-11 12:00:00");
        List<AlarmEvent> exact = events(List.of(a(FAN, "001", "2026-12-11 10:00:00", "2026-12-11 10:00:10"),
                a(FAN, "001", "2026-12-11 10:03:10", "2026-12-11 10:03:20")));
        assertThat(AlarmTally.day(exact, now, M3).alarmToday()).isEqualTo(2);
        List<AlarmEvent> less = events(List.of(a(FAN, "001", "2026-12-11 10:00:00", "2026-12-11 10:00:10"),
                a(FAN, "001", "2026-12-11 10:03:09", "2026-12-11 10:03:20")));
        assertThat(AlarmTally.day(less, now, M3).alarmToday()).isEqualTo(1);
    }

    @Test
    void 跨零点不往前并_两天各算一次() {
        // 12-10 23:55 起每分钟一次、到 12-11 00:04
        List<AlarmEvent> ev = events(chatter(FAN, "001", "2026-12-10 23:55:00", 10, 60, 5));
        Day justAfter = AlarmTally.day(ev, t("2026-12-11 00:10:00"), M3);
        assertThat(justAfter.alarmToday()).isEqualTo(1); // 零点以后的 5 条另算一次，不并进昨天 23:55 那次
        assertThat(justAfter.alarmTodayRaw()).isEqualTo(5);
        Day late = AlarmTally.day(ev, t("2026-12-11 23:59:59"), M3);
        assertThat(late.alarmToday()).isEqualTo(1);
        assertThat(late.alarmYesterday()).isEqualTo(1); // 昨天 23:55 那次照算
        List<Hour> h = AlarmTally.hourly(ev, t("2026-12-11 00:10:00"), 24, M3);
        assertThat(h.get(22).start()).isEqualTo(t("2026-12-10 23:00:00"));
        assertThat(h.get(22).alarm()).isEqualTo(1);
        assertThat(h.get(23).alarm()).isEqualTo(1);
    }

    @Test
    void 没结束的孤儿只按开始时间接_不吞后面的() {
        List<AlarmEvent> ev = events(List.of(a(FAN, "001", "2026-12-11 06:00:00", null), // 矿上一直没传结束
                a(FAN, "001", "2026-12-11 06:02:00", "2026-12-11 06:02:30"), // 离它开始不到 3 分钟：并进去
                a(FAN, "001", "2026-12-11 07:00:00", "2026-12-11 07:00:30"),
                a(FAN, "001", "2026-12-11 08:00:00", "2026-12-11 08:00:30")));
        Day d = AlarmTally.day(ev, t("2026-12-11 12:00:00"), M3);
        assertThat(d.alarmToday()).isEqualTo(3); // 结束当成"现在"的话会只剩 1 次
        assertThat(d.alarmTodayRaw()).isEqualTo(4);
    }

    @Test
    void 结束时间早于开始的按开始算() {
        List<AlarmEvent> ev = events(List.of(a(FAN, "001", "2026-12-11 06:00:00", "2026-12-11 05:00:00"),
                a(FAN, "001", "2026-12-11 06:04:00", "2026-12-11 06:04:30")));
        assertThat(AlarmTally.day(ev, t("2026-12-11 12:00:00"), M3).alarmToday()).isEqualTo(2);
    }

    @Test
    void 长报警里面和刚结束接着报的都并进去_从最晚的结束算间隔() {
        List<AlarmEvent> ev = events(List.of(a(FAN, "001", "2026-12-11 10:00:00", "2026-12-11 10:30:00"),
                a(FAN, "003", "2026-12-11 10:20:00", "2026-12-11 10:21:00"), // 同一档（报警）、在上一条里面
                a(FAN, "001", "2026-12-11 10:32:00", "2026-12-11 10:33:00"), // 离 10:30 结束 2 分钟（离 10:21 有 11 分钟）
                a(FAN, "001", "2026-12-11 10:40:00", "2026-12-11 10:41:00")));
        Day d = AlarmTally.day(ev, t("2026-12-11 12:00:00"), M3);
        assertThat(d.alarmToday()).isEqualTo(2);
        assertThat(d.alarmTodayRaw()).isEqualTo(4);
    }

    @Test
    void 不同档_不同测点不并() {
        List<AlarmEvent> ev = events(List.of(a(FAN, "001", "2026-12-11 10:00:00", "2026-12-11 10:00:10"),
                a(FAN, "004", "2026-12-11 10:01:00", "2026-12-11 10:01:10"), // 断线是故障档
                a(FAN2, "001", "2026-12-11 10:01:00", "2026-12-11 10:01:10"))); // 另一个测点
        Day d = AlarmTally.day(ev, t("2026-12-11 12:00:00"), M3);
        assertThat(d.alarmToday()).isEqualTo(2);
        assertThat(d.faultToday()).isEqualTo(1);
    }

    @Test
    void 甲烷CO可以单独不并_故障档照并_CO超限次数同口径() {
        List<Alarm> rows = new ArrayList<>(chatter(CO, "001", "2026-12-11 10:00:00", 5, 60, 5));
        rows.addAll(chatter(FAN, "001", "2026-12-11 10:00:00", 5, 60, 5));
        rows.addAll(chatter(CO, "004", "2026-12-11 11:00:00", 4, 60, 5)); // CO 测点断线（故障档）
        List<AlarmEvent> ev = events(rows);
        LocalDateTime now = t("2026-12-11 12:00:00");

        Day merged = AlarmTally.day(ev, now, M3);
        assertThat(merged.alarmToday()).isEqualTo(2);
        assertThat(merged.faultToday()).isEqualTo(1);
        assertThat(AlarmTally.gasOver(ev, SensorKind.CO, now, 24, M3)).isEqualTo(1);

        Day gasApart = AlarmTally.day(ev, now, M3_GAS);
        assertThat(gasApart.alarmToday()).isEqualTo(5 + 1); // CO 超限 5 条照数，局扇的并成 1 次
        assertThat(gasApart.faultToday()).isEqualTo(1); // CO 断线是故障档，照并
        assertThat(gasApart.alarmTodayRaw()).isEqualTo(10);
        assertThat(AlarmTally.gasOver(ev, SensorKind.CO, now, 24, M3_GAS)).isEqualTo(5);
    }

    @Test
    void 较昨日两边同一口径() {
        List<AlarmEvent> ev = events(concat(chatter(FAN, "001", "2026-12-10 08:00:00", 10, 60, 5),
                chatter(FAN, "001", "2026-12-11 08:00:00", 10, 60, 5)));
        Day d = AlarmTally.day(ev, t("2026-12-11 12:00:00"), M3);
        assertThat(d.alarmToday()).isEqualTo(1);
        assertThat(d.alarmYesterday()).isEqualTo(1);
        List<Hour> h = AlarmTally.hourly(ev, t("2026-12-11 12:00:00"), 24, M3);
        assertThat(hourOf(h, 8).alarm()).isEqualTo(1);
        assertThat(hourOf(h, 8).alarmPrev()).isEqualTo(1);
    }

    @Test
    void 标校不并() {
        List<AlarmEvent> ev = events(chatter(CO, "007", "2026-12-11 10:00:00", 3, 60, 10));
        List<Hour> h = AlarmTally.hourly(ev, t("2026-12-11 12:00:00"), 24, M3);
        assertThat(hourOf(h, 10).info()).isEqualTo(3);
    }

    @Test
    void 开始时间比现在晚5分钟以内的当成现在_能接在前面那串上() {
        LocalDateTime now = t("2026-12-11 10:00:00");
        List<AlarmEvent> ev = events(List.of(a(FAN, "001", "2026-12-11 09:58:00", "2026-12-11 09:59:00"),
                a(FAN, "001", "2026-12-11 10:01:00", null), // 矿上时钟快 1 分钟
                a(FAN, "001", "2026-12-11 10:30:00", null))); // 快了半小时：不算
        Day d = AlarmTally.day(ev, now, M3);
        assertThat(d.alarmToday()).isEqualTo(1);
        assertThat(d.alarmTodayRaw()).isEqualTo(2);
    }

    /**
     * 随机造三个测点两天的报警（含同一时刻报两种类型、没结束的、重叠的），对照手写的"按 (测点, 开始时间) 去重"：
     * 原始条数总等于它；间隔填 0 时次数也等于它；合并后的次数不多于它；今天各小时加起来等于今日报警。
     */
    @Test
    void 随机数据_间隔填0回到原口径_原始条数总对得上() {
        Random rnd = new Random(20261211);
        String[] sensors = {FAN, FAN2, CO};
        String[] types = {"001", "003", "004", "007"};
        for (int round = 0; round < 50; round++) {
            List<Alarm> rows = new ArrayList<>();
            LocalDateTime base = t("2026-12-10 00:00:00");
            for (int i = 0; i < 120; i++) {
                String s = sensors[rnd.nextInt(sensors.length)];
                LocalDateTime st = base.plusSeconds(rnd.nextInt(2 * 86400));
                int hold = rnd.nextInt(10) == 0 ? -1 : rnd.nextInt(400);
                String end = hold < 0 ? null : DbTime.fmt(st.plusSeconds(hold));
                String type = types[rnd.nextInt(types.length)];
                rows.add(a(s, type, DbTime.fmt(st), end));
                if (rnd.nextInt(5) == 0) rows.add(a(s, type.equals("001") ? "002" : "001", DbTime.fmt(st), end)); // 同一时刻两种
            }
            List<AlarmEvent> ev = events(rows);
            LocalDateTime now = t("2026-12-11 23:30:00");
            int alarmDistinct = distinct(ev, now, Level.ALARM), faultDistinct = distinct(ev, now, Level.FAULT);

            Day m0 = AlarmTally.day(ev, now, M0), m3 = AlarmTally.day(ev, now, M3);
            assertThat(m0.alarmToday()).isEqualTo(alarmDistinct);
            assertThat(m0.faultToday()).isEqualTo(faultDistinct);
            assertThat(m0).isEqualTo(AlarmTally.day(ev, now, Merge.NONE));
            assertThat(m3.alarmTodayRaw()).isEqualTo(alarmDistinct);
            assertThat(m3.faultTodayRaw()).isEqualTo(faultDistinct);
            assertThat(m3.alarmToday()).isLessThanOrEqualTo(alarmDistinct);
            assertThat(AlarmTally.hourly(ev, now, 24, M0)).isEqualTo(AlarmTally.hourly(ev, now, 24, Merge.NONE));

            List<Hour> h = AlarmTally.hourly(ev, now, 24, M3);
            int todayAlarm = h.stream().filter(x -> !x.start().isBefore(now.truncatedTo(ChronoUnit.DAYS))).mapToInt(Hour::alarm).sum();
            assertThat(todayAlarm).isEqualTo(m3.alarmToday());
        }
    }

    @Test
    void 配置_0到3600秒_换成合并规则() {
        assertThat(new TallyProperties(0, false).merge()).isEqualTo(M0);
        assertThat(TallyProperties.defaults().merge()).isEqualTo(M3);
        assertThat(new TallyProperties(180, true).merge()).isEqualTo(M3_GAS);
        assertThatThrownBy(() -> new TallyProperties(-1, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TallyProperties(3601, false)).isInstanceOf(IllegalArgumentException.class);
    }

    /** 手写的原口径：今天开始的（比现在晚 5 分钟以内的也算）、这一档的，按 (测点, 开始时间) 去重数一遍。 */
    private static int distinct(List<AlarmEvent> ev, LocalDateTime now, Level lv) {
        Set<String> seen = new HashSet<>();
        LocalDateTime today = now.truncatedTo(ChronoUnit.DAYS);
        for (AlarmEvent e : ev)
            if (e.level() == lv && !e.start().isBefore(today) && !e.start().isAfter(now.plus(AlarmTally.MAX_AHEAD)))
                seen.add(e.sensor() + "|" + e.start());
        return seen.size();
    }

    private static Hour hourOf(List<Hour> h, int hour) {
        return h.stream().filter(x -> x.start().getHour() == hour).reduce((x, y) -> y).orElseThrow();
    }
}
