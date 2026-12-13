package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.xkjt.aqjk.screen.Codes.Level;

/**
 * 报警计数的口径（2026-12-07 用户定，见改版计划"今日报警口径"）。都是纯函数：给去重后的报警、"现在"和合并规则，算出几个数。
 * 几个矿的数可以直接相加（合并、去重都在同一个测点里，一个测点只属于一个矿）。<b>几个库合起来算时用同一个"现在"</b>（A4：各库最后一次实时成功时库的时钟里最晚的，见 ScreenProjector.commonNow）。
 *
 * <ul>
 * <li>"报警"只算超限、断电、馈电异常；"故障"是断线、基站断电、基站不通、超量程；标校单独数（曲线上不画报警色）</li>
 * <li>按 (测点, 开始时间) 去重：同一测点同一时刻常常同时报"超限 + 断电"两条，算一次</li>
 * <li><b>短时间里反复报的算一次</b>（计划"实时值判出的报警也算"3.7b，第十四轮补问；规则见 {@link Merge}，配置 aqjk.tally.*）：
 *     同一测点、同一档（报警 / 故障），上一条结束到下一条开始不到间隔的算同一次，归第一条的开始时间。间隔填 0 就是上一条的原口径。
 *     今日报警、较昨日、逐小时、CO 超限次数用同一个口径；原始条数（只按 (测点, 开始时间) 去重）另给，页面悬停写</li>
 * <li>按开始时间归到哪一天、哪一小时。矿上时钟快、开始时间比"现在"晚的（第十一轮 #11）：晚 {@link #MAX_AHEAD} 以内的当成"现在"开始，
 *     更晚的当时钟错乱、先不算——今日报警、逐小时、CO 超限次数三处一致</li>
 * </ul>
 */
public final class AlarmTally {

    /** 开始时间最多比"现在"晚多少还算数（矿上时钟快；12-10 量到最快的哈密快 79 秒） */
    public static final Duration MAX_AHEAD = Duration.ofMinutes(5);

    private AlarmTally() {}

    /**
     * 短时间反复报的怎么合（第十四轮补问 Gemini 的做法，用户 12-11 同意先这么做、可配置，<b>领导不同意就改回来</b>：计划"待确认"第一条）。
     * <ul>
     * <li>同一测点、同一档（报警 / 故障；标校不合）：按开始时间排好，下一条的开始早于"前面几条最晚的结束 + gap"就并进去（"不到 gap"，正好 gap 的不并）</li>
     * <li><b>按自然日切</b>：不跨零点往前并（Gemini 说的"跨零点链式漂移"：昨天 23:55 起一直抖到今天 2 点，不能整串都算昨天）</li>
     * <li><b>没结束的只按开始时间接</b>：报警表里几个月前没收结束的孤儿，结束当成"现在"会把这个测点后面所有的都吞成一次（Gemini 说的"孤儿吞报警"）。
     *     真在进行中的也一样（这里分不出），后果只是多算、不会少算</li>
     * <li>结束时间读不出来、或早于开始的，按开始时间算</li>
     * </ul>
     *
     * @param gap        间隔；0 = 不合并（原口径：只按 (测点, 开始时间) 去重）
     * @param excludeGas true = 井下甲烷 / CO 测点的报警档（超限、断电、馈电异常）不合并，次数和矿上、省局的气体报警条数完全一致；故障档照合
     */
    public record Merge(Duration gap, boolean excludeGas) {

        /** 不合并（原口径） */
        public static final Merge NONE = new Merge(Duration.ZERO, false);

        public Merge {
            if (gap == null || gap.isNegative()) throw new IllegalArgumentException("合并间隔不能为负：" + gap);
        }

        /** 这条报警参不参加合并（不参加的照样按 (测点, 开始时间) 去重）。 */
        boolean applies(AlarmEvent e) {
            if (gap.isZero()) return false;
            Level lv = e.level();
            if (lv != Level.ALARM && lv != Level.FAULT) return false;
            return !(excludeGas && e.gas() != null && lv == Level.ALARM);
        }
    }

    /**
     * 今天和"昨天同一时刻为止"（几次都是合并后的）。
     *
     * @param alarmToday     今天 0 点以来开始的报警（超限、断电、馈电异常）
     * @param faultToday     今天 0 点以来开始的故障
     * @param alarmYesterday 昨天 0 点到"现在减 24 小时"开始的报警（"较昨日"按同一口径、同一时刻比）
     * @param faultYesterday 同上，故障
     * @param alarmTodayRaw  今天的报警原始条数（只按 (测点, 开始时间) 去重、不合并；矿上报的就是报警表里的条数）
     * @param faultTodayRaw  同上，故障
     * @param alarmTodayPlatform 今天的报警原始条数里，平台判出、矿上没有报警记录的几条（矿上原始上报的 = alarmTodayRaw − 它）；平台不判故障
     */
    public record Day(int alarmToday, int faultToday, int alarmYesterday, int faultYesterday, int alarmTodayRaw, int faultTodayRaw,
            int alarmTodayPlatform) {}

    /** 一小时：报警、故障、标校，和前一天同一小时的报警、故障（合并后的次数）。 */
    public record Hour(LocalDateTime start, int alarm, int fault, int info, int alarmPrev, int faultPrev) {}

    /**
     * 合并后的一次。
     *
     * @param members 里面的每一条，按开始时间排
     * @param at      按什么时间归天、归小时（第一条的 {@link #effectiveStart}）
     */
    public record Run(List<AlarmEvent> members, LocalDateTime at) {

        AlarmEvent first() {
            return members.get(0);
        }

        Level level() {
            return first().level();
        }

        /** 原始条数（按开始时间去重：同一时刻的"超限 + 断电"算一条） */
        int raw() {
            return starts(members).size();
        }

        /** 原始条数里，矿上没有报警记录、只有平台判出的几条 */
        int platform() {
            Set<LocalDateTime> all = starts(members);
            all.removeAll(starts(members.stream().filter(AlarmEvent::fromMine).toList()));
            return all.size();
        }

        private static Set<LocalDateTime> starts(List<AlarmEvent> es) {
            Set<LocalDateTime> out = new HashSet<>();
            for (AlarmEvent e : es) out.add(e.start());
            return out;
        }
    }

    /** 这几条一共报了几次：同一时刻开始的（超限 + 断电）算一次，平台判的一条里 3 分钟内又越限的按它记的次数算。 */
    public static int times(List<AlarmEvent> es) {
        Map<LocalDateTime, Integer> at = new HashMap<>();
        for (AlarmEvent e : es) at.merge(e.start(), e.repeat(), Math::max);
        return at.values().stream().mapToInt(Integer::intValue).sum();
    }

    /** 这条报警按什么时间归天、归小时：比"现在"晚 MAX_AHEAD 以内的当成现在；更晚的是 null（不算）。 */
    static LocalDateTime effectiveStart(AlarmEvent e, LocalDateTime now) {
        if (!e.start().isAfter(now)) return e.start();
        return e.start().isAfter(now.plus(MAX_AHEAD)) ? null : now;
    }

    /**
     * 挑出来的报警按 (测点, 档) 分开、各自按开始时间合成一次次（规则见 {@link Merge}）。开始时间比现在晚太多的（{@link #effectiveStart} 是 null）不算、也不拿来接别的。
     * 次序不保证。
     */
    public static List<Run> runs(List<AlarmEvent> events, LocalDateTime now, Merge merge, Predicate<AlarmEvent> pick) {
        record Group(String sensor, Level level) {}
        Map<Group, List<AlarmEvent>> groups = new HashMap<>();
        for (AlarmEvent e : events)
            if (pick.test(e) && effectiveStart(e, now) != null)
                groups.computeIfAbsent(new Group(e.sensor(), e.level()), k -> new ArrayList<>()).add(e);
        List<Run> out = new ArrayList<>();
        for (List<AlarmEvent> g : groups.values()) {
            g.sort(Comparator.comparing(AlarmEvent::start).thenComparing(AlarmEvent::key));
            boolean on = merge.applies(g.get(0)); // 同一测点同一档：是不是气体、是哪一档都一样
            List<AlarmEvent> run = null;
            LocalDateTime at = null, lastStart = null, reach = null;
            for (AlarmEvent e : g) {
                LocalDateTime t = effectiveStart(e, now);
                boolean join = run != null && (e.start().equals(lastStart)
                        || (on && t.toLocalDate().equals(at.toLocalDate()) && e.start().isBefore(reach.plus(merge.gap()))));
                if (!join) {
                    run = new ArrayList<>(1);
                    at = t;
                    reach = e.start();
                    out.add(new Run(run, at));
                }
                run.add(e);
                lastStart = e.start();
                LocalDateTime r = reach(e);
                if (r.isAfter(reach)) reach = r;
            }
        }
        return out;
    }

    /** 下一条从哪儿接：结束了的是结束时间（读不出来、早于开始的按开始）；没结束的按开始时间（孤儿不拉到"现在"）。 */
    private static LocalDateTime reach(AlarmEvent e) {
        return e.ended() && e.end() != null && e.end().isAfter(e.start()) ? e.end() : e.start();
    }

    private static boolean alarmOrFault(AlarmEvent e) {
        Level lv = e.level();
        return lv == Level.ALARM || lv == Level.FAULT;
    }

    public static Day day(List<AlarmEvent> events, LocalDateTime now, Merge merge) {
        LocalDateTime today = now.truncatedTo(ChronoUnit.DAYS);
        LocalDateTime yesterday = today.minusDays(1);
        LocalDateTime yesterdayNow = now.minusDays(1);
        int at = 0, ft = 0, ay = 0, fy = 0, atRaw = 0, ftRaw = 0, atPlatform = 0;
        for (Run r : runs(events, now, merge, AlarmTally::alarmOrFault)) {
            boolean isAlarm = r.level() == Level.ALARM;
            LocalDateTime t = r.at();
            if (!t.isBefore(today)) {
                // 按自然日切过，这一次的每一条都在今天
                if (isAlarm) {
                    at++;
                    atRaw += r.raw();
                    atPlatform += r.platform();
                } else {
                    ft++;
                    ftRaw += r.raw();
                }
            } else if (!t.isBefore(yesterday) && !t.isAfter(yesterdayNow)) {
                if (isAlarm) ay++;
                else fy++;
            }
        }
        return new Day(at, ft, ay, fy, atRaw, ftRaw, atPlatform);
    }

    /**
     * 近 hours 小时逐小时（最后一个是 now 所在的小时，只到 now 为止），和再往前 24 小时同一时段。合并后的一次算在第一条开始的那个小时。
     * 前一天同一小时也只数到"那天的同一时刻"，当前小时的虚线不会比实线多出半小时。
     */
    public static List<Hour> hourly(List<AlarmEvent> events, LocalDateTime now, int hours, Merge merge) {
        LocalDateTime cur = now.truncatedTo(ChronoUnit.HOURS);
        LocalDateTime first = cur.minusHours(hours - 1);
        int n = hours;
        int[] alarm = new int[n], fault = new int[n], info = new int[n], alarmPrev = new int[n], faultPrev = new int[n];
        for (Run r : runs(events, now, merge, e -> e.level() != Level.OTHER && e.level() != Level.WARN)) {
            Level lv = r.level();
            LocalDateTime t = r.at();
            int i = (int) ChronoUnit.HOURS.between(first, t.truncatedTo(ChronoUnit.HOURS));
            if (i >= 0 && i < n) {
                (lv == Level.ALARM ? alarm : lv == Level.FAULT ? fault : info)[i]++;
                continue;
            }
            LocalDateTime shifted = t.plusDays(1);
            int j = (int) ChronoUnit.HOURS.between(first, shifted.truncatedTo(ChronoUnit.HOURS));
            if (j >= 0 && j < n && !shifted.isAfter(now)) {
                if (lv == Level.ALARM) alarmPrev[j]++;
                else if (lv == Level.FAULT) faultPrev[j]++;
            }
        }
        List<Hour> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add(new Hour(first.plusHours(i), alarm[i], fault[i], info[i], alarmPrev[i], faultPrev[i]));
        return out;
    }

    /**
     * 近 hours 小时（第一条开始时间在 (now − hours, now]）这种气体超限了几次：只算井下环境测点的超限 001，同一测点的超限按 {@link Merge} 合并
     * （excludeGas 时不合，只按开始时间去重）。
     */
    public static int gasOver(List<AlarmEvent> events, SensorKind gas, LocalDateTime now, int hours, Merge merge) {
        LocalDateTime from = now.minusHours(hours);
        int n = 0;
        for (Run r : runs(events, now, merge, e -> gas == e.gas() && Codes.T_OVER.equals(e.type())))
            if (r.at().isAfter(from)) n++;
        return n;
    }
}
