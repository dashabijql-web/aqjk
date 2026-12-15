package com.xkjt.aqjk.drill;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.drill.MinePointsService.MineReportView;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.AlarmTally;
import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.CollectProperties;
import com.xkjt.aqjk.screen.DbSnapshot;
import com.xkjt.aqjk.screen.DetectProperties;
import com.xkjt.aqjk.screen.FanGroups;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.ScreenCache;
import com.xkjt.aqjk.screen.SensorKind;
import com.xkjt.aqjk.screen.SensorRules;
import com.xkjt.aqjk.screen.SensorTypes;
import com.xkjt.aqjk.screen.TallyProperties;

/**
 * C 报警中心后端服务（{@code GET /api/alarms}）：
 * <ul>
 * <li>支持 6 维筛选（片区/矿、级别/类型、传感器类型、最长 90 天时间、状态含未闭合、关键词）与双口径切换（首页合并口径 vs 仅同时刻去重）；</li>
 * <li>近 {@code eventHours} 内直接复用内存快照零 Oracle 开销，长跨度按授权矿分组经 {@link DrillOraclePort} 并入 SQLite 平台判出报警；</li>
 * <li>严格落实第六轮评审约定：老孤儿标记 {@code missingEnd=true} 不算进行中、不拉低平均时长；窗口前开始至今未结束的进行中报警标记
 *     {@code carried=true}，置顶可见但不虚增本时段计数；</li>
 * <li>同步输出 2×2 统计分析面板所需的趋势、各矿构成、类型×传感器 Top10、高频测点 Top10。</li>
 * </ul>
 */
@Service
public class AlarmCenterService {

    public static final Duration MAX_RANGE = Duration.ofDays(90);
    public static final int MAX_PAGE_SIZE = 10_000;
    private static final Duration ORPHAN_GRACE = Duration.ofMinutes(10);
    private static final DateTimeFormatter HOUR_LABEL = DateTimeFormatter.ofPattern("MM-dd HH:00");
    private static final DateTimeFormatter DAY_LABEL = DateTimeFormatter.ofPattern("MM-dd");

    private final ScreenCache cache;
    private final DrillOraclePort port;
    private final CollectProperties collectProps;
    private final TallyProperties tallyProps;
    private final DetectProperties detectProps;
    private final Map<String, Mine> mineMeta;

    public AlarmCenterService(ScreenCache cache, DrillOraclePort port, CollectProperties collectProps,
            TallyProperties tallyProps, DetectProperties detectProps, AqjkProperties props) {
        this.cache = cache;
        this.port = port;
        this.collectProps = collectProps;
        this.tallyProps = tallyProps;
        this.detectProps = detectProps;
        Map<String, Mine> m = new LinkedHashMap<>();
        if (props.mines() != null) props.mines().forEach(x -> m.put(x.code(), x));
        this.mineMeta = m;
    }

    public record Query(LocalDateTime from, LocalDateTime to, String level, String alarmType,
            String sensorType, String status, String keyword, boolean raw, int page, int pageSize) {}

    public record AlarmRow(String key, String mine, String mineName, String region, String sensor,
            String sensorType, String sensorTypeName, String address, String type, String typeName,
            List<String> companions, String level, String start, String end, String firstStart,
            boolean ended, boolean ongoing, boolean carried, boolean missingEnd,
            Long durationSeconds, Double value, Double alarmValue, String unit, boolean low,
            String source, boolean unreported, int repeatCount, boolean estimated, MineReportView report) {}

    public record Summary(int alarmCount, int alarmRawCount, int ongoingCount, int faultCount,
            int calibrateCount, int unclosedCount, Long avgDurationSeconds,
            int mergeGapSeconds, boolean rawMode, String from, String to, boolean fromCache) {}

    public record TrendBucket(String label, int alarmCount, int faultCount) {}
    public record MineBar(String mine, String mineName, String region, int alarmCount, int faultCount, int calibrateCount) {}
    public record CategoryRank(String label, String alarmType, String sensorTypeName, int count) {}
    public record TopSensor(String mine, String mineName, String sensor, String address, String sensorTypeName,
            int alarmCount, int faultCount, String lastStart) {}

    public record Analytics(String granularity, List<TrendBucket> trend, List<MineBar> byMine,
            List<CategoryRank> byCategory, List<TopSensor> topSensors) {}

    public record AlarmCenterView(Summary summary, List<AlarmRow> items, int total, int page, int pageSize, Analytics analytics) {}

    public AlarmCenterView query(AuthorizedMines scope, Query q) {
        if (q.from() == null || q.to() == null || !q.to().isAfter(q.from())) {
            throw new IllegalArgumentException("查询时间范围无效");
        }
        if (Duration.between(q.from(), q.to()).compareTo(MAX_RANGE) > 0) {
            throw new IllegalArgumentException("报警中心单次查询跨度不能超过 90 天");
        }
        int page = Math.max(1, q.page());
        int pageSize = Math.min(MAX_PAGE_SIZE, Math.max(1, q.pageSize()));

        List<DbSnapshot> snaps = cache.snapshots(scope);
        LocalDateTime refNow = snaps.stream().map(DbSnapshot::now).max(Comparator.naturalOrder())
                .orElseGet(() -> LocalDateTime.now(DbTime.ZONE));
        Map<String, Sensor> sensorByCode = new HashMap<>();
        Set<String> liveKeys = new HashSet<>();
        Map<String, LiveAlarm> liveByKey = new HashMap<>();
        Set<String> offlineMines = new HashSet<>();
        boolean cacheCoversAll = !snaps.isEmpty();

        for (DbSnapshot s : snaps) {
            if (!s.alarms().loaded() || q.from().isBefore(s.now().minusHours(collectProps.eventHours()))) {
                cacheCoversAll = false;
            }
            for (MineFacts mf : s.mines().values()) {
                if (mf.offline()) offlineMines.add(mf.code());
                for (Sensor pt : mf.pointRows()) sensorByCode.put(pt.code(), pt);
                if (mf.ongoing() != null) {
                    for (LiveAlarm la : mf.ongoing()) {
                        liveKeys.add(la.event().key());
                        liveByKey.put(la.event().key(), la);
                    }
                }
                if (q.raw() && !mf.offline() && mf.suppressedEvents() != null) {
                    for (AlarmEvent se : mf.suppressedEvents()) {
                        if (!se.ended()) {
                            Sensor pt = sensorByCode.get(se.sensor());
                            if (pt != null && Codes.T_OVER.equals(pt.warn())) liveKeys.add(se.key());
                        }
                    }
                }
            }
        }

        // 为保证按自然日切分的合并链准确，查询起点回退到 from 当日 00:00:00
        LocalDateTime chainFrom = q.from().toLocalDate().atStartOfDay();
        boolean fromCache = cacheCoversAll && !chainFrom.isBefore(refNow.minusHours(collectProps.eventHours()));
        List<AlarmEvent> events = fromCache
                ? collectFromCache(snaps, q.raw())
                : collectFromOracleAndSqlite(scope, chainFrom, q.to(), sensorByCode, liveKeys, offlineMines, refNow, q.raw(), cache.rules());

        return assemble(scope, events, liveKeys, liveByKey, refNow, q, page, pageSize, fromCache);
    }

    /** 纯组装计算逻辑（便于单元测试覆盖所有口径边界）。 */
    AlarmCenterView assemble(AuthorizedMines scope, List<AlarmEvent> rawEvents, Set<String> liveKeys,
            Map<String, LiveAlarm> liveByKey, LocalDateTime now, Query q, int page, int pageSize, boolean fromCache) {
        Merge merge = q.raw() ? Merge.NONE : tallyProps.merge();
        LocalDateTime from = q.from(), to = q.to();

        // 1) 将原始事件按合并口径折算成展示行（区分 carried / missingEnd / ongoing）
        List<AlarmRow> allRows = collapseToRows(rawEvents, liveKeys, liveByKey, now, from, to, merge);

        // 2) 汇总指标（跨所有级别，按所选矿范围与时间窗口统计，不计 carried 入时段计数）
        int alarmCount = 0, alarmRawCount = 0, ongoingCount = 0, faultCount = 0, calibrateCount = 0, unclosedCount = 0;
        long durSum = 0;
        int durCnt = 0;

        // 统计分析结构（针对时段内的非 carried 行）
        boolean hourly = Duration.between(from, to).toHours() <= 48;
        Map<LocalDateTime, int[]> trendMap = initTrendBuckets(from, to, hourly);
        Map<String, int[]> mineCounts = new LinkedHashMap<>();
        for (String code : scope.codes()) mineCounts.put(code, new int[3]); // [alarm, fault, calibrate]
        Map<String, CategoryAcc> catMap = new HashMap<>();
        Map<String, SensorAcc> sensorMap = new HashMap<>();

        for (AlarmRow r : allRows) {
            if (r.ongoing()) ongoingCount++;
            if (r.missingEnd()) unclosedCount++;
            if (r.carried()) continue; // 窗口前开始至今仍在报：置顶可见，不计入时段新增总数

            int[] mc = mineCounts.computeIfAbsent(r.mine(), k -> new int[3]);
            LocalDateTime st = DbTime.parse(r.start());
            LocalDateTime bucket = st == null ? null : (hourly ? st.truncatedTo(ChronoUnit.HOURS) : st.toLocalDate().atStartOfDay());

            if ("ALARM".equals(r.level())) {
                alarmCount++;
                alarmRawCount += r.repeatCount();
                mc[0]++;
                if (bucket != null && trendMap.containsKey(bucket)) trendMap.get(bucket)[0]++;
                if (r.ended() && !r.missingEnd() && r.durationSeconds() != null) {
                    durSum += r.durationSeconds();
                    durCnt++;
                }
                String catKey = r.type() + "|" + r.typeName() + "|" + r.sensorTypeName();
                String catLabel = ("局扇同停".equals(r.typeName()) || "主扇同停".equals(r.typeName()))
                        ? r.typeName() : (r.typeName() + " · " + r.sensorTypeName());
                catMap.computeIfAbsent(catKey, k -> new CategoryAcc(catLabel, r.type(), r.sensorTypeName())).count++;
                SensorAcc sa = sensorMap.computeIfAbsent(r.sensor(), k -> new SensorAcc(r.mine(), r.mineName(), r.sensor(), r.address(), r.sensorTypeName()));
                sa.alarmCount++;
                if (sa.lastStart == null || r.start().compareTo(sa.lastStart) > 0) sa.lastStart = r.start();
            } else if ("FAULT".equals(r.level())) {
                faultCount++;
                mc[1]++;
                if (bucket != null && trendMap.containsKey(bucket)) trendMap.get(bucket)[1]++;
                SensorAcc sa = sensorMap.computeIfAbsent(r.sensor(), k -> new SensorAcc(r.mine(), r.mineName(), r.sensor(), r.address(), r.sensorTypeName()));
                sa.faultCount++;
                if (sa.lastStart == null || r.start().compareTo(sa.lastStart) > 0) sa.lastStart = r.start();
            } else if ("CALIBRATE".equals(r.level())) {
                calibrateCount++;
                mc[2]++;
            }
        }

        // 3) 按前端筛选条件过滤展示列表
        String lvFilter = q.level() == null || q.level().isBlank() ? "alarm" : q.level().trim().toLowerCase(Locale.ROOT);
        String stFilter = q.status() == null || q.status().isBlank() ? "all" : q.status().trim().toLowerCase(Locale.ROOT);
        String kw = q.keyword() == null ? "" : q.keyword().trim().toLowerCase(Locale.ROOT);

        List<AlarmRow> filtered = new ArrayList<>();
        for (AlarmRow r : allRows) {
            if (!matchesLevel(r, lvFilter)) continue;
            if (q.alarmType() != null && !q.alarmType().isBlank()
                    && !q.alarmType().equals(r.type()) && !r.companions().contains(q.alarmType())) continue;
            if (!matchesSensorType(r, q.sensorType())) continue;
            if (!matchesStatus(r, stFilter)) continue;
            if (!kw.isEmpty() && !matchesKeyword(r, kw)) continue;
            filtered.add(r);
        }

        // 4) 排序：进行中置顶（甲烷/CO 超限最前），其余按开始时间倒序
        filtered.sort(Comparator.comparing((AlarmRow r) -> !r.ongoing())
                .thenComparing(r -> !(r.ongoing() && isGasOver(r)))
                .thenComparing(AlarmRow::start, Comparator.reverseOrder())
                .thenComparing(AlarmRow::key));

        int total = filtered.size();
        int fromIdx = Math.min(total, (page - 1) * pageSize);
        int toIdx = Math.min(total, fromIdx + pageSize);
        List<AlarmRow> paged = filtered.subList(fromIdx, toIdx);

        // 5) 组装 2×2 分析图表数据
        List<TrendBucket> trend = trendMap.entrySet().stream()
                .map(e -> new TrendBucket((hourly ? HOUR_LABEL : DAY_LABEL).format(e.getKey()), e.getValue()[0], e.getValue()[1]))
                .toList();
        List<MineBar> byMine = mineCounts.entrySet().stream()
                .map(e -> {
                    Mine m = mineMeta.get(e.getKey());
                    return new MineBar(e.getKey(), m == null ? e.getKey() : m.name(), m == null ? "" : m.region(),
                            e.getValue()[0], e.getValue()[1], e.getValue()[2]);
                })
                .sorted(Comparator.comparingInt((MineBar b) -> b.alarmCount() + b.faultCount()).reversed())
                .toList();
        List<CategoryRank> byCategory = catMap.values().stream()
                .sorted(Comparator.comparingInt((CategoryAcc a) -> a.count).reversed())
                .limit(10)
                .map(a -> new CategoryRank(a.label, a.alarmType, a.sensorTypeName, a.count))
                .toList();
        List<TopSensor> topSensors = sensorMap.values().stream()
                .filter(s -> s.alarmCount + s.faultCount > 0)
                .sorted(Comparator.comparingInt((SensorAcc s) -> s.alarmCount * 10 + s.faultCount).reversed())
                .limit(10)
                .map(s -> new TopSensor(s.mine, s.mineName, s.sensor, s.address, s.sensorTypeName, s.alarmCount, s.faultCount, s.lastStart))
                .toList();

        Long avgDur = durCnt == 0 ? null : durSum / durCnt;
        Summary summary = new Summary(alarmCount, alarmRawCount, ongoingCount, faultCount, calibrateCount, unclosedCount,
                avgDur, q.raw() ? 0 : (int) tallyProps.merge().gap().toSeconds(), q.raw(),
                DbTime.fmt(from), DbTime.fmt(to), fromCache);

        return new AlarmCenterView(summary, List.copyOf(paged), total, page, pageSize,
                new Analytics(hourly ? "hour" : "day", trend, byMine, byCategory, topSensors));
    }

    private List<AlarmRow> collapseToRows(List<AlarmEvent> events, Set<String> liveKeys, Map<String, LiveAlarm> liveByKey,
            LocalDateTime now, LocalDateTime from, LocalDateTime to, Merge merge) {
        // 先将同测点同时刻开始的多类型事件归组（超限 + 断电合成一行带伴生）
        List<AlarmEvent> nonCal = new ArrayList<>();
        List<AlarmEvent> calEvents = new ArrayList<>();
        for (AlarmEvent e : events) {
            if (e.level() == Codes.Level.INFO) calEvents.add(e);
            else if (e.level() == Codes.Level.ALARM || e.level() == Codes.Level.FAULT || e.level() == Codes.Level.WARN) nonCal.add(e);
        }

        List<AlarmRow> out = new ArrayList<>();
        // 使用 AlarmTally.runs 按配置口径（3 分钟或 0 秒）分组
        List<AlarmTally.Run> runs = AlarmTally.runs(nonCal, now.plusMinutes(5), merge, e -> true);
        for (AlarmTally.Run run : runs) {
            List<AlarmEvent> members = run.members();
            AlarmEvent first = members.get(0);
            AlarmEvent last = members.get(members.size() - 1);
            // 挑主报警：优先进行中，其次同停事件，再次超限(001) < 断电(002) < 馈电(003)
            AlarmEvent main = members.stream()
                    .min(Comparator.comparing((AlarmEvent e) -> !liveKeys.contains(e.key()))
                            .thenComparing(e -> !e.isPairFan())
                            .thenComparing(AlarmEvent::type)
                            .thenComparing(AlarmEvent::start, Comparator.reverseOrder()))
                    .orElse(last);
            boolean ongoing = members.stream().anyMatch(e -> liveKeys.contains(e.key()));
            boolean ended = !ongoing && members.stream().allMatch(AlarmEvent::ended);
            boolean missingEnd = !ongoing && !ended && first.start().isBefore(now.minus(ORPHAN_GRACE));
            boolean carried = ongoing && first.start().isBefore(from);

            // 不在窗口内的非 carried 过滤掉（前面为了合并链多查了当日 00:00 到 from 的历史）
            if (!carried && (first.start().isBefore(from) || !first.start().isBefore(to))) continue;

            List<String> companions = members.stream().map(AlarmEvent::type)
                    .filter(t -> !t.equals(main.type())).distinct().sorted().toList();
            LocalDateTime maxEnd = null;
            Double peak = null;
            AlarmEvent.MineReport report = main.report();
            for (AlarmEvent m : members) {
                if (m.end() != null && (maxEnd == null || m.end().isAfter(maxEnd))) maxEnd = m.end();
                if (m.maxValue() != null && m.low() == main.low()) {
                    if (peak == null) peak = m.maxValue();
                    else peak = main.low() ? Math.min(peak, m.maxValue()) : Math.max(peak, m.maxValue());
                }
                if ((report == null || !report.present()) && m.report() != null && m.report().present()) report = m.report();
            }
            Long dur = null;
            if (ongoing) dur = Math.max(0, Duration.between(first.start(), now).getSeconds());
            else if (ended && maxEnd != null) dur = Math.max(0, Duration.between(first.start(), maxEnd).getSeconds());

            LiveAlarm liveMeta = liveByKey.get(main.key());
            Double displayVal = (liveMeta != null && !liveMeta.readingLost() && liveMeta.value() != null) ? liveMeta.value() : peak;
            Mine mine = mineMeta.get(main.mine());

            out.add(new AlarmRow(
                    main.key(), main.mine(), mine == null ? main.mine() : mine.name(), mine == null ? "" : mine.region(),
                    main.sensor(), main.sensorType(), SensorTypes.name(main.sensorType(), main.gas()),
                    main.address(), main.type(), SensorTypes.eventTypeName(main), companions, main.level().name(),
                    DbTime.fmt(main.start()), maxEnd == null ? null : DbTime.fmt(maxEnd), DbTime.fmt(first.start()),
                    ended, ongoing, carried, missingEnd, dur, displayVal, main.alarmValue(),
                    SensorTypes.unit(main.unit(), main.sensorType(), main.gas()), main.low(),
                    main.source(), main.unreported(), AlarmTally.times(members),
                    members.stream().allMatch(AlarmEvent::estimated), MinePointsService.toReport(report)));
        }

        // 标校（007）不合并，逐条入列
        for (AlarmEvent e : calEvents) {
            if (e.start().isBefore(from) || !e.start().isBefore(to)) continue;
            Mine mine = mineMeta.get(e.mine());
            boolean missingEnd = !e.ended() && e.start().isBefore(now.minusHours(2));
            Long dur = e.end() == null ? null : Math.max(0, Duration.between(e.start(), e.end()).getSeconds());
            out.add(new AlarmRow(
                    e.key(), e.mine(), mine == null ? e.mine() : mine.name(), mine == null ? "" : mine.region(),
                    e.sensor(), e.sensorType(), SensorTypes.name(e.sensorType(), e.gas()),
                    e.address(), e.type(), SensorTypes.eventTypeName(e.type(), e.sensorType()), List.of(), "CALIBRATE",
                    DbTime.fmt(e.start()), e.end() == null ? null : DbTime.fmt(e.end()), DbTime.fmt(e.start()),
                    e.ended(), false, false, missingEnd, dur, e.maxValue(), e.alarmValue(),
                    SensorTypes.unit(e.unit(), e.sensorType(), e.gas()), e.low(),
                    e.source(), false, 1, false, MinePointsService.toReport(e.report())));
        }
        return out;
    }

    private List<AlarmEvent> collectFromCache(List<DbSnapshot> snaps, boolean raw) {
        List<AlarmEvent> out = new ArrayList<>();
        for (DbSnapshot s : snaps) {
            for (MineFacts mf : s.mines().values()) {
                if (mf.events() != null) out.addAll(mf.events());
                if (raw && mf.suppressedEvents() != null) out.addAll(mf.suppressedEvents());
            }
        }
        return out;
    }

    private List<AlarmEvent> collectFromOracleAndSqlite(AuthorizedMines scope, LocalDateTime from, LocalDateTime to,
            Map<String, Sensor> sensorByCode, Set<String> liveKeys, Set<String> offlineMines, LocalDateTime refNow,
            boolean raw, SensorRules rules) {
        Map<String, List<Rows.Alarm>> grouped = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : scope.byDb().entrySet()) {
            List<Rows.Alarm> rows = port.loadMinesAlarms(entry.getKey(), entry.getValue(), from, to);
            for (Rows.Alarm a : rows) {
                String key = a.sensor() + "|" + a.type() + "|" + DbTime.fmt(a.start());
                grouped.computeIfAbsent(key, k -> new ArrayList<>(1)).add(a);
            }
        }
        List<AlarmEvent> out = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<Rows.Alarm>> g : grouped.entrySet()) {
            List<Rows.Alarm> same = g.getValue();
            Rows.Alarm best = same.stream().max(Comparator.comparing(Rows.Alarm::ended)
                    .thenComparing(Rows.Alarm::end, Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparing(Rows.Alarm::id)).orElseThrow();
            String address = best.address(), unit = best.unit();
            Double max = best.maxValue(), min = best.minValue();
            String reason = best.reason(), handle = best.handle(), addPeople = best.addPeople();
            LocalDateTime addTime = best.addTime();
            for (Rows.Alarm a : same) {
                if (address == null) address = a.address();
                if (unit == null) unit = a.unit();
                if (a.maxValue() != null && (max == null || a.maxValue() > max)) max = a.maxValue();
                if (a.minValue() != null && (min == null || a.minValue() < min)) min = a.minValue();
                if (reason == null && a.reason() != null) reason = a.reason();
                if (handle == null && a.handle() != null) handle = a.handle();
                if (addTime == null && a.addTime() != null) addTime = a.addTime();
                if (addPeople == null && a.addPeople() != null) addPeople = a.addPeople();
            }
            Sensor s = sensorByCode.get(best.sensor());
            String st = s != null ? s.type() : Codes.typeFromCode(best.sensor());
            if (address == null && s != null) address = s.address();
            if (unit == null && s != null) unit = s.unit();
            SensorKind gas = rules.envGas(best.mine(), st, address);
            AlarmEvent.MineReport rep = (reason != null || handle != null || addTime != null || addPeople != null)
                    ? new AlarmEvent.MineReport(reason, handle, addTime, addPeople) : null;
            out.add(new AlarmEvent(g.getKey(), best.mine(), best.sensor(), st, gas, best.type(), best.start(), best.end(),
                    best.ended(), address, unit, max, s == null ? null : s.alarmMax(), AlarmEvent.MINE, null, 1, false,
                    false, null, false, rep));
        }
        // 并入本机库平台判出且未对上矿上记录（含同停 NOT_APPLICABLE）的报警
        out.addAll(cache.loadDerivedEvents(scope, from, to));
        if (!raw && detectProps != null && detectProps.enabled() && detectProps.fanDualStopEnabled() && !sensorByCode.isEmpty()) {
            FanGroups.Index fanIndex = FanGroups.build(sensorByCode.values(), rules);
            return FanGroups.filterEvents(out, fanIndex, sensorByCode, liveKeys, Set.of(), offlineMines, refNow, rules).formal();
        }
        return out;
    }

    private static Map<LocalDateTime, int[]> initTrendBuckets(LocalDateTime from, LocalDateTime to, boolean hourly) {
        Map<LocalDateTime, int[]> map = new LinkedHashMap<>();
        LocalDateTime cur = hourly ? from.truncatedTo(ChronoUnit.HOURS) : from.toLocalDate().atStartOfDay();
        LocalDateTime end = hourly ? to.truncatedTo(ChronoUnit.HOURS) : to.toLocalDate().atStartOfDay();
        while (!cur.isAfter(end)) {
            map.put(cur, new int[2]);
            cur = hourly ? cur.plusHours(1) : cur.plusDays(1);
            if (map.size() > 120) break;
        }
        return map;
    }

    private static boolean matchesLevel(AlarmRow r, String lv) {
        return switch (lv) {
            case "all" -> true;
            case "alarm" -> "ALARM".equals(r.level());
            case "pair" -> AlarmEvent.PAIR_LOCAL.equals(r.source()) || AlarmEvent.PAIR_MAIN.equals(r.source());
            case "fault" -> "FAULT".equals(r.level());
            case "calibrate" -> "CALIBRATE".equals(r.level());
            default -> true;
        };
    }

    private static boolean matchesSensorType(AlarmRow r, String filter) {
        if (filter == null || filter.isBlank() || "all".equalsIgnoreCase(filter)) return true;
        String f = filter.trim().toLowerCase(Locale.ROOT);
        if ("ch4".equals(f)) return "甲烷".equals(r.sensorTypeName());
        if ("co".equals(f)) return "一氧化碳".equals(r.sensorTypeName());
        return f.equalsIgnoreCase(r.sensorType()) || r.sensorTypeName().toLowerCase(Locale.ROOT).contains(f);
    }

    private static boolean matchesStatus(AlarmRow r, String status) {
        return switch (status) {
            case "ongoing" -> r.ongoing();
            case "ended" -> r.ended();
            case "unclosed" -> r.missingEnd();
            default -> true;
        };
    }

    private static boolean matchesKeyword(AlarmRow r, String kw) {
        if (contains(r.address(), kw) || contains(r.sensor(), kw) || contains(r.mineName(), kw)
                || contains(r.sensorTypeName(), kw) || contains(r.typeName(), kw)) return true;
        if (r.report() != null) {
            return contains(r.report().reason(), kw) || contains(r.report().handle(), kw)
                    || contains(r.report().addPeople(), kw);
        }
        return false;
    }

    private static boolean isGasOver(AlarmRow r) {
        return Codes.T_OVER.equals(r.type()) && ("甲烷".equals(r.sensorTypeName()) || "一氧化碳".equals(r.sensorTypeName()));
    }

    private static boolean contains(String s, String kw) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(kw);
    }

    private static final class CategoryAcc {
        final String label, alarmType, sensorTypeName;
        int count;
        CategoryAcc(String label, String alarmType, String sensorTypeName) {
            this.label = label;
            this.alarmType = alarmType;
            this.sensorTypeName = sensorTypeName;
        }
    }

    private static final class SensorAcc {
        final String mine, mineName, sensor, address, sensorTypeName;
        int alarmCount, faultCount;
        String lastStart;
        SensorAcc(String mine, String mineName, String sensor, String address, String sensorTypeName) {
            this.mine = mine;
            this.mineName = mineName;
            this.sensor = sensor;
            this.address = address;
            this.sensorTypeName = sensorTypeName;
        }
    }
}
