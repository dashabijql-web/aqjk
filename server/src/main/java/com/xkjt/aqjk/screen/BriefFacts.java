package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.xkjt.aqjk.oracle.DbTime;

/** 每矿单独生成和保存。聚合前只能传已按账号筛过的矿。 */
final class BriefFacts {
    record Gas(String mineCode, String mine, String sensorCode, String address, String gas, String start, String end,
            Double peak, Double limit, String unit, Long seconds, Long minutes, String state, int consecutiveDays,
            boolean atLeast, String reason, String source) {}
    record Health(String realtime, String alarms, String stats, String checkedAt) {}
    record MineDay(String date, String code, String name, String db, Health health, List<Integer> alarms,
            List<Integer> faults, List<Gas> gas, List<ReviewStore.Entry> reviews, List<FanStop> fanStops) {
        MineDay {
            alarms = alarms == null ? List.of() : List.copyOf(alarms);
            faults = faults == null ? List.of() : List.copyOf(faults);
            gas = gas == null ? List.of() : List.copyOf(gas);
            reviews = reviews == null ? List.of() : List.copyOf(reviews);
            fanStops = fanStops == null ? List.of() : List.copyOf(fanStops);
        }
        MineDay(String date, String code, String name, String db, Health health, List<Integer> alarms,
                List<Integer> faults, List<Gas> gas, List<ReviewStore.Entry> reviews) {
            this(date, code, name, db, health, alarms, faults, gas, reviews, List.of());
        }
    }
    record FanStop(String mineCode, String mine, String kind, String address, String start, String end, Long minutes, String groupId) {}
    record Count(int total, int previous, int change, Double changePercent, double priorWeekAverage, double weekChange) {}
    record Highlight(String code, String name, int alarms, int previous, Double changePercent) {}
    record Packet(String date, int mines, Count alarms, Count faults, List<Gas> gas, List<ReviewStore.Entry> reviews,
            List<Highlight> highlights, Map<String,List<Health>> health, List<FanStop> fanStops) {
        Packet {
            gas = gas == null ? List.of() : List.copyOf(gas);
            reviews = reviews == null ? List.of() : List.copyOf(reviews);
            highlights = highlights == null ? List.of() : List.copyOf(highlights);
            health = health == null ? Map.of() : Map.copyOf(health);
            fanStops = fanStops == null ? List.of() : List.copyOf(fanStops);
        }
    }

    private BriefFacts() {}
    private static boolean gas(AlarmEvent e) { return e.gas() != null && Codes.T_OVER.equals(e.type()); }
    private static double round(double v) { return Math.round(v * 10.0) / 10.0; }
    private static Double change(int value, int before) { return before == 0 ? null : round(100d * (value - before) / before); }

    // 第 0 项是报告日，第 1 至 7 项是之前七个完整自然日。连续天数最多回看 30 天。
    static MineDay mine(LocalDate day, String db, Health health, MineFacts mine, HistoryEvents.Result result,
            List<ReviewStore.Entry> reviews, AlarmTally.Merge merge) {
        return mine(day, db, health, mine, result, reviews, merge, List.of());
    }

    static MineDay mine(LocalDate day, String db, Health health, MineFacts mine, HistoryEvents.Result result,
            List<ReviewStore.Entry> reviews, AlarmTally.Merge merge, List<FanStop> fanStops) {
        LocalDateTime end = day.plusDays(1).atStartOfDay();
        var rows = result.events().stream().filter(e -> mine.code().equals(e.mine()) && e.start().isBefore(end)
                && !e.start().isBefore(end.minusDays(30))).toList();
        List<Integer> alarms = new ArrayList<>(java.util.Collections.nCopies(8, 0));
        List<Integer> faults = new ArrayList<>(java.util.Collections.nCopies(8, 0));
        for (var run : AlarmTally.runs(rows, end, merge, e -> !e.start().isBefore(end.minusDays(8))
                && (e.level() == Codes.Level.ALARM || e.level() == Codes.Level.FAULT))) {
            int i = (int) ChronoUnit.DAYS.between(run.at().toLocalDate(), day);
            var counts = run.level() == Codes.Level.ALARM ? alarms : faults;
            counts.set(i, counts.get(i) + 1);
        }
        Map<String, Set<LocalDate>> days = new HashMap<>();
        for (var e : rows) if (gas(e)) days.computeIfAbsent(e.sensor(), k -> new HashSet<>()).add(e.start().toLocalDate());
        List<Gas> events = new ArrayList<>();
        for (var e : rows) {
            if (!gas(e) || !day.equals(e.start().toLocalDate())) continue;
            int streak = 1;
            while (days.get(e.sensor()).contains(day.minusDays(streak))) streak++;
            boolean closed = e.hasConfirmedEnd();
            Long seconds = closed && !e.estimated() ? Duration.between(e.start(), e.end()).toSeconds() : null;
            String status = closed ? (e.estimated() ? "统计时刻，时长未知" : "已收结束")
                    : !e.ended() && result.active().contains(e.key()) ? "生成时仍在进行" : "未收有效结束";
            events.add(new Gas(e.mine(), mine.name(), e.sensor(), e.address(), e.gas().label, DbTime.fmt(e.start()),
                    closed ? DbTime.fmt(e.end()) : null, e.maxValue(), e.alarmValue(), SensorTypes.unit(e.unit(), e.sensorType(), e.gas()),
                    seconds, seconds == null ? null : seconds / 60, status, streak, streak == 30,
                    e.report() == null ? null : e.report().reason(), e.source()));
        }
        return new MineDay(day.toString(), mine.code(), mine.name(), db, health, alarms, faults, events,
                reviews.stream().filter(r -> mine.code().equals(r.mineCode()) && r.observed().startsWith(day.toString()))
                        .sorted(REVIEW_ORDER).limit(5).toList(), fanStops);
    }

    // 不把不同单位的次数、分钟和读数直接比大小。按最近观测时间取前五条。
    private static final Comparator<ReviewStore.Entry> REVIEW_ORDER = Comparator.comparing(ReviewStore.Entry::observed)
            .reversed().thenComparing(ReviewStore.Entry::mineCode).thenComparing(ReviewStore.Entry::sensorCode);

    static Packet combine(List<MineDay> mines) {
        if (mines.isEmpty()) throw new IllegalArgumentException("没有可汇总的矿");
        String day = mines.get(0).date();
        // 缺矿重试只补缺失的矿。同一库可能跨批取数，保留每个不同快照，按采集时刻排列。
        Map<String, List<Health>> health = new java.util.TreeMap<>();
        List<Highlight> all = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (var m : mines) {
            if (!day.equals(m.date()) || !codes.add(m.code()) || m.alarms().size() != 8 || m.faults().size() != 8
                    || m.gas().stream().anyMatch(e -> !e.mineCode().equals(m.code()))
                    || m.reviews().stream().anyMatch(e -> !e.mineCode().equals(m.code()))) throw new IllegalArgumentException("事实范围不一致");
            var observations = health.computeIfAbsent(m.db(), key -> new ArrayList<>());
            if (!observations.contains(m.health())) observations.add(m.health());
            int count = m.alarms().get(0), before = m.alarms().get(1);
            all.add(new Highlight(m.code(), m.name(), count, before, change(count, before)));
        }
        health.values().forEach(values -> values.sort(Comparator.comparing(Health::checkedAt)
                .thenComparing(Health::realtime).thenComparing(Health::alarms).thenComparing(Health::stats)));
        all.sort(Comparator.comparingInt(Highlight::alarms).reversed().thenComparing(Highlight::code));
        List<Highlight> focus = new ArrayList<>();
        for (var h : all) if (focus.size() < 3 || h.previous() > 0 && (long) h.alarms() * 10 >= 13L * h.previous()) focus.add(h);
        return new Packet(day, mines.size(), count(mines, MineDay::alarms), count(mines, MineDay::faults),
                mines.stream().flatMap(m -> m.gas().stream()).sorted(Comparator.comparing(Gas::start).thenComparing(Gas::mineCode)).toList(),
                mines.stream().flatMap(m -> m.reviews().stream()).sorted(REVIEW_ORDER).limit(5).toList(), focus, health,
                mines.stream().flatMap(m -> m.fanStops().stream()).sorted(Comparator.comparing(FanStop::start)).toList());
    }

    private static Count count(List<MineDay> mines, Function<MineDay,List<Integer>> field) {
        int[] totals = new int[8];
        for (var mine : mines) {
            var values = field.apply(mine);
            for (int i = 0; i < totals.length; i++) totals[i] += values.get(i);
        }
        double avg = java.util.Arrays.stream(totals, 1, 8).average().orElseThrow();
        return new Count(totals[0], totals[1], totals[0] - totals[1], change(totals[0], totals[1]), round(avg), round(totals[0] - avg));
    }
}
