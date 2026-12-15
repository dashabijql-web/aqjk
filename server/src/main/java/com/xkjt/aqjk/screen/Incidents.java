package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.AlarmTally.Run;
import com.xkjt.aqjk.screen.Codes.Level;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;

/**
 * 一个矿的报警合成列表里的一行行（计划"实时值判出的报警也算"3.10）：已结束的一次一行、进行中的是第几次。纯计算。
 * <ul>
 * <li><b>和今日报警同一个口径</b>：同一测点、同一档，上一条结束到下一条开始不到合并间隔的算一次（{@link AlarmTally.Merge}，按自然日切；间隔填 0 就是一条一行）。
 *     不合的话，一个反复抖的测点能把"最近恢复"占满，别的矿刚恢复的看不到（第十四轮补问第 2 题）</li>
 * <li>同一测点同一时刻开始、都结束了的几种类型合成一条（超限 + 断电，或超限 + 断线这种不同档的也合），主类型优先报警档、再优先超限</li>
 * <li>一次里又有正在进行的：同类型的前几次并进进行中那一行（写第几次），不另出一行；<b>别的类型的照给一行</b>——
 *     CO 超限刚结束、馈电异常接着报，超限不能藏进"馈电异常"那一行里</li>
 * </ul>
 */
final class Incidents {

    /**
     * 已结束的一次。
     *
     * @param main       主报警：优先报警档、超限；同类型有几条取最后那条（行的 id、开始时间用它的）
     * @param companions 这一次里别的类型，从小到大
     * @param times      一共报了几次
     * @param firstStart 第一条的开始时间
     * @param end        最后结束的时间（每一条的结束时间都读不出来是 null）
     * @param seconds    主类型报着的总秒数（几条加起来，重叠的不重复算）；结束时间读不出来是 null
     * @param peak       这一次里最厉害的读数（开关量、馈电异常是 null）
     * @param estimated  主类型的几条起止全是估的（5 分钟统计判的）
     */
    record Ended(AlarmEvent main, List<String> companions, int times, LocalDateTime firstStart, LocalDateTime end, Long seconds, Double peak,
            boolean estimated) {}

    /** 进行中的一条是第几次、第一次几点开始。 */
    record Repeat(int times, LocalDateTime firstStart) {}

    private record At(String sensor, LocalDateTime start) {}

    private final List<Ended> ended = new ArrayList<>();
    private final Map<String, Repeat> live = new HashMap<>();

    /**
     * @param events 快照里这个矿的报警（去重后的）
     * @param ongoing 进行中的（矿离线时是空的、实时没载入是 null）
     */
    Incidents(List<AlarmEvent> events, List<LiveAlarm> ongoing, LocalDateTime now, Merge merge) {
        Map<String, List<LiveAlarm>> liveOf = new HashMap<>();
        if (ongoing != null) for (LiveAlarm a : ongoing) liveOf.computeIfAbsent(a.event().sensor(), k -> new ArrayList<>(1)).add(a);

        // 同一时刻开始、都结束了的不同档（超限 + 断线）：档低的并给档高的做伴生，不单独成行
        Map<At, Level> top = new HashMap<>();
        for (AlarmEvent e : events)
            if (listed(e) && e.ended()) top.merge(at(e), e.level(), (a, b) -> rank(a) <= rank(b) ? a : b);
        Map<At, List<AlarmEvent>> absorbed = new HashMap<>();
        List<AlarmEvent> rest = new ArrayList<>(), ahead = new ArrayList<>();
        for (AlarmEvent e : events) {
            if (!listed(e)) continue;
            if (e.ended() && top.get(at(e)) != e.level()) absorbed.computeIfAbsent(at(e), k -> new ArrayList<>(1)).add(e);
            else (AlarmTally.effectiveStart(e, now) == null ? ahead : rest).add(e);
        }
        List<Run> runs = AlarmTally.runs(rest, now, merge, e -> true);
        // 矿上时钟错乱、开始时间比现在晚 5 分钟以上的：计数不算，列表照给
        if (!ahead.isEmpty())
            runs.addAll(AlarmTally.runs(ahead, ahead.stream().map(AlarmEvent::start).max(Comparator.naturalOrder()).orElseThrow(), merge, e -> true));

        List<AlarmEvent> back = new ArrayList<>(); // 并给了超限的断线，超限自己又并进了正在报的那一行：断线单独给一行，别凭空没了（第十五轮 #25）
        for (Run r : runs) {
            List<AlarmEvent> done = r.members().stream().filter(AlarmEvent::ended).toList();
            List<LiveAlarm> matchedLive = liveOf.getOrDefault(r.first().sensor(), List.of()).stream()
                    .filter(la -> r.members().stream().anyMatch(e -> e.key().equals(la.event().key()))).toList();
            if (!matchedLive.isEmpty()) {
                Set<String> allTypes = new HashSet<>();
                for (LiveAlarm a : matchedLive) {
                    Set<String> types = new HashSet<>(a.companions());
                    types.add(a.event().type());
                    allTypes.addAll(types);
                    List<AlarmEvent> same = r.members().stream().filter(e -> types.contains(e.type())).toList();
                    live.put(a.event().key(), new Repeat(AlarmTally.times(same), same.get(0).start()));
                }
                for (AlarmEvent e : done) if (allTypes.contains(e.type())) back.addAll(Optional.ofNullable(absorbed.remove(at(e))).orElse(List.of()));
                done = done.stream().filter(e -> !allTypes.contains(e.type())).toList();
            }
            if (!done.isEmpty()) ended.add(endedOf(done, absorbed));
        }
        for (Run r : AlarmTally.runs(back, now, merge, e -> true)) ended.add(endedOf(r.members(), Map.of()));
    }

    List<Ended> ended() {
        return ended;
    }

    /** 进行中（或离线前、删点前）的一条是第几次；不在列表里的按它自己记的次数。 */
    Repeat repeatOf(AlarmEvent e) {
        Repeat r = live.get(e.key());
        return r != null ? r : new Repeat(e.repeat(), e.start());
    }

    private static Ended endedOf(List<AlarmEvent> done, Map<At, List<AlarmEvent>> absorbed) {
        String type = done.stream().map(AlarmEvent::type).min(Comparator.naturalOrder()).orElseThrow(); // 001 超限 < 002 断电 < 003 馈电异常
        List<AlarmEvent> same = done.stream().filter(e -> e.type().equals(type)).toList();
        AlarmEvent main = same.get(same.size() - 1);
        Set<String> others = new TreeSet<>();
        LocalDateTime end = null;
        Double peak = null;
        for (AlarmEvent e : done) {
            others.add(e.type());
            end = later(end, e);
            for (AlarmEvent x : absorbed.getOrDefault(at(e), List.of())) {
                others.add(x.type());
                end = later(end, x);
            }
            // 只比和主报警同一个方向的：馈电异常的最大值库里全是 0，会把"氧气最低 17.5"改成 0（第十五轮 #24）
            if (e.low() == main.low()) peak = worse(peak, e);
        }
        others.remove(type);
        return new Ended(main, List.copyOf(others), AlarmTally.times(done), done.get(0).start(), end, seconds(same), peak,
                same.stream().allMatch(AlarmEvent::estimated));
    }

    private static LocalDateTime later(LocalDateTime end, AlarmEvent e) {
        return e.end() != null && (end == null || e.end().isAfter(end)) ? e.end() : end;
    }

    /** 报着的总秒数：几条的 [开始, 结束] 并起来（es 按开始时间排好）。 */
    private static Long seconds(List<AlarmEvent> es) {
        Long sum = null;
        LocalDateTime reach = null;
        for (AlarmEvent e : es) {
            if (e.end() == null) continue;
            LocalDateTime from = reach == null || e.start().isAfter(reach) ? e.start() : reach;
            sum = (sum == null ? 0 : sum) + Math.max(0, Duration.between(from, e.end()).getSeconds());
            if (reach == null || e.end().isAfter(reach)) reach = e.end();
        }
        return sum;
    }

    /** 更厉害的读数：取大的；低于下限报的（氧气、风速等）取小的。 */
    private static Double worse(Double cur, AlarmEvent e) {
        Double v = e.maxValue();
        if (v == null) return cur;
        if (cur == null) return v;
        return e.low() ? Math.min(cur, v) : Math.max(cur, v);
    }

    /** 列表里给的：报警、故障、预警三档（标校不给） */
    private static boolean listed(AlarmEvent e) {
        Level lv = e.level();
        return lv == Level.ALARM || lv == Level.FAULT || lv == Level.WARN;
    }

    private static int rank(Level lv) {
        return switch (lv) {
            case ALARM -> 0;
            case WARN -> 1;
            case FAULT -> 2;
            default -> 3;
        };
    }

    private static At at(AlarmEvent e) {
        return new At(e.sensor(), e.start());
    }
}
