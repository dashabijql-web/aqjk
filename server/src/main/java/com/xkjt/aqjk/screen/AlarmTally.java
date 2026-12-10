package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Codes.Level;

/**
 * 报警计数的口径（2026-12-07 用户定，见改版计划"今日报警口径"）。都是纯函数：给去重后的报警和"现在"，算出几个数。
 * 几个矿的数可以直接相加（去重的键里有测点，一个测点只属于一个矿）。
 *
 * <ul>
 * <li>"报警"只算超限、断电、馈电异常；"故障"是断线、基站断电、基站不通、超量程；标校单独数（曲线上不画报警色）</li>
 * <li>按 (测点, 开始时间) 去重：同一测点同一时刻常常同时报"超限 + 断电"两条，算一次</li>
 * <li>按开始时间归到哪一天、哪一小时</li>
 * </ul>
 */
public final class AlarmTally {

    private AlarmTally() {}

    /**
     * 今天和"昨天同一时刻为止"。
     *
     * @param alarmToday     今天 0 点以来开始的报警（超限、断电、馈电异常）
     * @param faultToday     今天 0 点以来开始的故障
     * @param alarmYesterday 昨天 0 点到"现在减 24 小时"开始的报警（"较昨日"按同一口径、同一时刻比）
     * @param faultYesterday 同上，故障
     */
    public record Day(int alarmToday, int faultToday, int alarmYesterday, int faultYesterday) {}

    /** 一小时：报警、故障、标校，和前一天同一小时的报警、故障。 */
    public record Hour(LocalDateTime start, int alarm, int fault, int info, int alarmPrev, int faultPrev) {}

    public static Day day(List<AlarmEvent> events, LocalDateTime now) {
        LocalDateTime today = now.truncatedTo(ChronoUnit.DAYS);
        LocalDateTime yesterday = today.minusDays(1);
        LocalDateTime yesterdayNow = now.minusDays(1);
        Counter at = new Counter(), ft = new Counter(), ay = new Counter(), fy = new Counter();
        for (AlarmEvent e : events) {
            Level lv = e.level();
            if (lv != Level.ALARM && lv != Level.FAULT) continue;
            boolean isAlarm = lv == Level.ALARM;
            // 今天：0 点以后开始的都算（矿上时钟快一点、开始时间比库的时钟还晚的也算今天）
            if (!e.start().isBefore(today) && e.start().isBefore(today.plusDays(1))) (isAlarm ? at : ft).add(e);
            else if (!e.start().isBefore(yesterday) && !e.start().isAfter(yesterdayNow)) (isAlarm ? ay : fy).add(e);
        }
        return new Day(at.n(), ft.n(), ay.n(), fy.n());
    }

    /**
     * 近 hours 小时逐小时（最后一个是 now 所在的小时，只到 now 为止），和再往前 24 小时同一时段。
     * 前一天同一小时也只数到"那天的同一时刻"，当前小时的虚线不会比实线多出半小时。
     */
    public static List<Hour> hourly(List<AlarmEvent> events, LocalDateTime now, int hours) {
        LocalDateTime cur = now.truncatedTo(ChronoUnit.HOURS);
        LocalDateTime first = cur.minusHours(hours - 1);
        int n = hours;
        Counter[] alarm = counters(n), fault = counters(n), info = counters(n), alarmPrev = counters(n), faultPrev = counters(n);
        for (AlarmEvent e : events) {
            Level lv = e.level();
            if (lv == Level.OTHER || lv == Level.WARN) continue;
            int i = (int) ChronoUnit.HOURS.between(first, e.start().truncatedTo(ChronoUnit.HOURS));
            if (i >= 0 && i < n && !e.start().isAfter(now)) {
                (lv == Level.ALARM ? alarm : lv == Level.FAULT ? fault : info)[i].add(e);
                continue;
            }
            LocalDateTime shifted = e.start().plusDays(1);
            int j = (int) ChronoUnit.HOURS.between(first, shifted.truncatedTo(ChronoUnit.HOURS));
            if (j >= 0 && j < n && !shifted.isAfter(now)) {
                if (lv == Level.ALARM) alarmPrev[j].add(e);
                else if (lv == Level.FAULT) faultPrev[j].add(e);
            }
        }
        List<Hour> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++)
            out.add(new Hour(first.plusHours(i), alarm[i].n(), fault[i].n(), info[i].n(), alarmPrev[i].n(), faultPrev[i].n()));
        return out;
    }

    /** 近 hours 小时（开始时间在 (now − hours, now]）这种气体超限了几次（只算井下环境测点的超限 001），按 (测点, 开始时间) 去重。 */
    public static int gasOver(List<AlarmEvent> events, SensorKind gas, LocalDateTime now, int hours) {
        LocalDateTime from = now.minusHours(hours);
        Counter c = new Counter();
        for (AlarmEvent e : events)
            if (gas == e.gas() && Codes.T_OVER.equals(e.type()) && e.start().isAfter(from) && !e.start().isAfter(now)) c.add(e);
        return c.n();
    }

    /** 按 (测点, 开始时间) 去重的计数器。 */
    private static final class Counter {
        private final Set<String> seen = new HashSet<>();

        void add(AlarmEvent e) {
            seen.add(e.sensor() + "|" + DbTime.fmt(e.start()));
        }

        int n() {
            return seen.size();
        }
    }

    private static Counter[] counters(int n) {
        Counter[] c = new Counter[n];
        for (int i = 0; i < n; i++) c[i] = new Counter();
        return c;
    }
}
