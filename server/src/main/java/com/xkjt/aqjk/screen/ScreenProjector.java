package com.xkjt.aqjk.screen;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.auth.scope.MineAccessDeniedException;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.config.AqjkProperties.Region;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmTally.Day;
import com.xkjt.aqjk.screen.AlarmTally.Hour;
import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.Codes.Level;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.Incidents.Ended;
import com.xkjt.aqjk.screen.Incidents.Repeat;
import com.xkjt.aqjk.screen.MineFacts.GasAt;
import com.xkjt.aqjk.screen.MineFacts.GasPeak;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.ScreenView.AlarmRow;
import com.xkjt.aqjk.screen.ScreenView.DbHealth;
import com.xkjt.aqjk.screen.ScreenView.GasNow;
import com.xkjt.aqjk.screen.ScreenView.GasRemovedRow;
import com.xkjt.aqjk.screen.ScreenView.HourRow;
import com.xkjt.aqjk.screen.ScreenView.KindMine;
import com.xkjt.aqjk.screen.ScreenView.KindRegion;
import com.xkjt.aqjk.screen.ScreenView.KindRow;
import com.xkjt.aqjk.screen.ScreenView.Kpi;
import com.xkjt.aqjk.screen.ScreenView.MineRow;
import com.xkjt.aqjk.screen.ScreenView.PartView;
import com.xkjt.aqjk.screen.ScreenView.RegionRow;

/**
 * 首页接口（A4）：把各库的快照按账号能看的矿算成 {@link ScreenView}。逐字段说明见 docs/首页接口字段.md。
 * <ul>
 * <li><b>先按矿挑再算</b>（第十轮第 5 题）：快照不出本包，外面只能拿 {@link AuthorizedMines}（只有 MineAccessGuard 发）来换结果；
 *     所有汇总都只加授权的矿，片区只给有授权矿的片区，已结束的报警先挑矿再截 40 条</li>
 * <li><b>没取到是 null</b>（第十一轮 #22）：一类数据没载入过，用到它的字段是 null，相加时跳过，health 里写明</li>
 * <li><b>同一个"现在"</b>（第十一轮 #12）：各库"最后一次实时成功时库的时钟"里最晚的；各矿曲线按它的整点对齐</li>
 * <li>结果按（各库快照版本, 矿编码集合）缓存（不按角色、片区、库缓存）；快照一换就作废，只往新版本换（第十二轮 #1）</li>
 * <li>serverTime 每次请求现贴，不进缓存（第十二轮 #11）</li>
 * </ul>
 */
@Component
public class ScreenProjector {

    /** 已结束的报警给多少条（按结束时间新的在前）。 */
    static final int ENDED_MAX = 40;
    /**
     * 5 分钟统计判出、矿上没传的井下甲烷 / CO 超限：结束在这么久以内的，排不进前 40 条也照给——统计晚 5～20 分钟才到，这中间别的报警结束得多了
     * 会把它挤出去，页面收不到就不念、不出横幅（第十五轮 #26；和前端 useStatNotice 的 1 小时一致）
     */
    static final Duration STAT_GAS_KEEP = Duration.ofMinutes(60);
    /** 曲线、逐小时多少个小时。 */
    static final int HOURS = 24;
    /** 缓存最多存几种矿的组合（账号的矿范围就那么几种；超过就不缓存，照样算）。 */
    static final int CACHE_MAX = 64;
    /** 有读数的报警类型（其余类型的 value 是 null，和演示数据一样）。 */
    private static final Set<String> VALUE_TYPES = Set.of(Codes.T_OVER, Codes.T_CUTOFF, Codes.T_OVER_RANGE, Codes.T_WARN_HIGH,
            Codes.T_WARN_LOW);

    private record Gen(List<Long> versions, ConcurrentHashMap<Set<String>, ScreenView> views) {}

    private final SnapshotSource source;
    private final List<Mine> mines;
    private final List<Region> regions;
    private final Clock clock;
    /** 短时间反复报的怎么合（aqjk.tally.*，3.7b） */
    private final Merge merge;
    /** 后端启动的时刻（这个 bean 随服务启动建一次）。 */
    private final String startedAt;
    private final AtomicReference<Gen> cache = new AtomicReference<>(new Gen(List.of(), new ConcurrentHashMap<>()));

    @Autowired
    public ScreenProjector(ScreenCache cache, AqjkProperties props, TallyProperties tally) {
        this(cache::snapshots, props, Clock.system(DbTime.ZONE), tally);
    }

    ScreenProjector(SnapshotSource source, AqjkProperties props) {
        this(source, props, Clock.system(DbTime.ZONE));
    }

    ScreenProjector(SnapshotSource source, AqjkProperties props, Clock clock) {
        this(source, props, clock, TallyProperties.defaults());
    }

    ScreenProjector(SnapshotSource source, AqjkProperties props, Clock clock, TallyProperties tally) {
        this.source = source;
        this.clock = clock;
        this.merge = tally.merge();
        this.startedAt = clockNow(clock);
        this.mines = props.mines() == null ? List.of() : List.copyOf(props.mines());
        this.regions = props.regions() == null ? List.of() : List.copyOf(props.regions());
        Set<String> keys = new HashSet<>();
        for (Region r : regions) keys.add(r.key());
        for (Mine m : mines)
            if (!keys.contains(m.region()))
                throw new IllegalStateException("aqjk.mines 里 " + m.name() + " 的片区 " + m.region() + " 不在 aqjk.regions 里");
    }

    /** 这个账号能看的矿此刻的首页数据（serverTime 是这一刻的）。 */
    public ScreenView project(AuthorizedMines am) {
        return cached(Set.copyOf(am.codes())).withServerTime(clockNow(clock));
    }

    record ScopedMine(DbSnapshot snapshot, MineFacts facts) {}

    /** 只在同一轮快照内按库、矿双重匹配。 */
    List<ScopedMine> authorizedFacts(AuthorizedMines am) {
        List<ScopedMine> result = new ArrayList<>();
        for (DbSnapshot db : source.snapshots()) {
            if (db == null) continue;
            for (String code : am.byDb().getOrDefault(db.db(), List.of())) {
                MineFacts mine = db.mines().get(code);
                if (mine != null && code.equals(mine.code())) result.add(new ScopedMine(db, mine));
            }
        }
        return result;
    }

    private ScopedMine single(AuthorizedMines am) {
        if (am.codes().size() != 1 || am.byDb().size() != 1) throw new IllegalArgumentException("只允许单矿查询");
        return authorizedFacts(am).stream().findFirst().orElse(null);
    }

    MineFacts facts(AuthorizedMines am) {
        var scope = single(am);
        return scope == null ? null : scope.facts();
    }

    /** 只投影指定矿；不因同库而带出别的矿，也不触发数据库查询。 */
    public MinePoints points(AuthorizedMines am) {
        return points(am, List.of());
    }

    public MinePoints points(AuthorizedMines am, List<String> sensors) {
        var scope = single(am);
        if (scope == null) return new MinePoints(am.codes().iterator().next(), null, null, part(Part.NEVER), part(Part.NEVER), null, null, null);
        var db = scope.snapshot();
        var m = scope.facts();
        // 仅历史页按测点带回原始事件。首页会合并反复、伴生和最近恢复，不能用来更新曲线。
        Map<String, List<HistoryView.Event>> history = null;
        if (!sensors.isEmpty() && m.points() != null) {
            if (sensors.size() > 4 || sensors.stream().anyMatch(code -> m.points().stream().noneMatch(p -> p.code().equals(code))))
                throw new MineAccessDeniedException("历史补点仅限本矿在册的最多四个测点");
            if (m.events() != null) {
                var result = new HistoryEvents.Result(m.events(), HistoryEvents.activeKeys(m));
                history = new HashMap<>();
                for (String sensor : sensors) history.put(sensor, HistoryEvents.forSensor(result, sensor));
            }
        }
        return new MinePoints(m.code(), m.realtimeLoaded() ? DbTime.fmt(db.now()) : null,
                m.realtimeLoaded() ? m.offline() : null, part(db.realtime()), part(db.alarms()), m.points(), m.stationStatus(), history);
    }

    /** 缓存里的那份（serverTime 是 null）。 */
    ScreenView cached(Set<String> key) {
        List<DbSnapshot> snaps = source.snapshots();
        List<Long> versions = new ArrayList<>(snaps.size());
        for (DbSnapshot s : snaps) versions.add(s == null ? -1L : s.version());
        Gen g = cache.get();
        if (!g.versions().equals(versions)) {
            // 读到的快照比缓存里的旧（迟到的线程）：直接算、不回写，免得把新缓存换回旧的（第十二轮 #1）
            if (!isNewer(versions, g.versions())) return build(snaps, key);
            Gen fresh = new Gen(List.copyOf(versions), new ConcurrentHashMap<>());
            g = cache.compareAndSet(g, fresh) ? fresh : cache.get();
            if (!g.versions().equals(versions)) return build(snaps, key); // 别的线程刚换成了别的版本，这次不缓存
        }
        ScreenView v = g.views().get(key);
        if (v != null) return v;
        v = build(snaps, key);
        if (g.views().size() < CACHE_MAX) g.views().putIfAbsent(key, v);
        return v;
    }

    /** a 比 b 新：b 是空的（还没缓存过）；或者一样长、每个库都不旧、至少一个库新。 */
    static boolean isNewer(List<Long> a, List<Long> b) {
        if (b.isEmpty()) return true;
        if (a.size() != b.size()) return false;
        boolean newer = false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) < b.get(i)) return false;
            if (a.get(i) > b.get(i)) newer = true;
        }
        return newer;
    }

    private static String clockNow(Clock c) {
        return DbTime.fmt(LocalDateTime.now(c).withNano(0));
    }

    // ------------------------------------------------------------------

    /** 一个授权的矿：配置、快照里的情况（库没有快照时是 null）、所在库的快照、今天和昨天同时的计数、合成一行行的报警（这两个报警没载入是 null）、算好的一行。 */
    private record Picked(Mine m, MineFacts f, DbSnapshot s, Day day, Incidents incidents, MineRow row) {}

    ScreenView build(List<DbSnapshot> snaps, Set<String> codes) {
        Map<String, DbSnapshot> snapOf = new HashMap<>();
        Map<String, MineFacts> factsOf = new HashMap<>();
        for (DbSnapshot s : snaps) {
            if (s == null) continue;
            for (MineFacts f : s.mines().values())
                if (codes.contains(f.code())) {
                    snapOf.put(f.code(), s);
                    factsOf.put(f.code(), f);
                }
        }
        List<Mine> chosen = mines.stream().filter(m -> codes.contains(m.code())).toList();
        Set<String> dbs = new HashSet<>();
        for (Mine m : chosen) dbs.add(m.db());
        List<DbSnapshot> used = snaps.stream().filter(s -> s != null && dbs.contains(s.db())).toList();
        LocalDateTime now = commonNow(used);

        List<Picked> picked = new ArrayList<>();
        for (Mine m : chosen) {
            MineFacts f = factsOf.get(m.code());
            DbSnapshot s = snapOf.get(m.code());
            Day day = f == null || f.events() == null ? null : AlarmTally.day(f.events(), now, merge);
            Incidents in = day == null ? null : new Incidents(f.events(), f.ongoing(), now, merge);
            picked.add(new Picked(m, f, s, day, in, mineRow(m, f, s, day, in, now)));
        }

        List<AlarmEvent> events = new ArrayList<>();
        for (Picked p : picked) if (p.f() != null && p.f().events() != null) events.addAll(p.f().events());

        boolean anyAlarms = picked.stream().anyMatch(p -> p.f() != null && p.f().events() != null);
        return new ScreenView(DbTime.fmt(now), null, startedAt, kpi(picked), regionRows(picked),
                picked.stream().map(Picked::row).toList(), kinds(picked), alarms(picked, now), hours(events, now, anyAlarms, merge),
                health(used));
    }

    /** 各库最后一次实时成功时库的时钟里最晚的；一个都没成功过就用快照里的（本机时钟），再没有用本机时钟。 */
    static LocalDateTime commonNow(List<DbSnapshot> used) {
        LocalDateTime best = null;
        for (DbSnapshot s : used) if (s.realtime().loaded() && (best == null || s.now().isAfter(best))) best = s.now();
        if (best != null) return best;
        for (DbSnapshot s : used) if (best == null || s.now().isAfter(best)) best = s.now();
        return best != null ? best : LocalDateTime.now(DbTime.ZONE).withNano(0);
    }

    private MineRow mineRow(Mine m, MineFacts f, DbSnapshot s, Day day, Incidents in, LocalDateTime now) {
        boolean known = f != null && f.realtimeLoaded();
        List<LiveAlarm> ongoing = f == null ? null : f.ongoing();
        Integer alarmNow = null, faultNow = null;
        if (ongoing != null) {
            int a = 0, fl = 0;
            for (LiveAlarm x : ongoing) {
                Level lv = x.event().level();
                if (lv == Level.ALARM || lv == Level.WARN) a++;
                else if (lv == Level.FAULT) fl++;
            }
            alarmNow = a;
            faultNow = fl;
        }
        String status;
        if (!known) status = "unknown";
        else if (f.offline()) status = "offline";
        else if (ongoing == null) status = "unknown";
        else status = alarmNow > 0 ? "alarm" : faultNow > 0 ? "fault" : "normal";

        List<AlarmEvent> events = f == null ? null : f.events();
        GasNow ch4 = known ? gasNow(f.ch4At()) : null, co = known ? gasNow(f.coAt()) : null;
        // 巡视卡 CO 曲线上的报警线：近 24 小时峰值最高那次超限的报警值；没有（或报警没载入）用此刻最高那个测点的报警值；只认 > 0 的（第十二轮 #8）
        AlarmEvent top = events == null ? null : topCoOver(events, now);
        Double coLine = positive(top == null ? null : top.alarmValue());
        if (coLine == null) coLine = positive(co == null ? null : co.alarm());
        List<AlarmRow> before = f == null || f.gasBeforeOffline() == null ? null
                : f.gasBeforeOffline().stream().map(a -> liveRow(m, a, in)).toList();
        List<GasRemovedRow> removed = f == null || f.gasRemoved() == null ? null
                : f.gasRemoved().stream().map(r -> new GasRemovedRow(DbTime.fmt(r.at()), liveRow(m, r.alarm(), in))).toList();
        return new MineRow(m.code(), m.name(), m.fullName(), m.region(), m.db(), status,
                f == null || f.lastSeen() == null ? null : DbTime.fmt(f.lastSeen()),
                known ? f.sensors() : null, known ? f.sensorsOnline() : null, known ? f.stations() : null,
                alarmNow, faultNow, day == null ? null : day.alarmToday(), day == null ? null : day.faultToday(), ch4, co,
                f == null ? nulls() : align(f.ch4Trend(), s.now(), now), f == null ? nulls() : align(f.coTrend(), s.now(), now),
                events == null ? null : AlarmTally.gasOver(events, SensorKind.CO, now, HOURS, merge), coLine,
                f == null ? List.of() : alignPeaks(f.ch4Peaks(), s.now(), now),
                f == null ? List.of() : alignPeaks(f.coPeaks(), s.now(), now), before, removed);
    }

    private static Double positive(Double v) {
        return v != null && v > 0 ? v : null;
    }

    private static GasNow gasNow(GasAt g) {
        return g == null ? null : new GasNow(g.value(), g.alarm(), g.address(), g.sensor());
    }

    private static ScreenView.GasPeak gasPeak(GasPeak p) {
        return new ScreenView.GasPeak(p.hour(), p.time(), p.value(), p.sensor(), p.address());
    }

    static List<ScreenView.GasPeak> alignPeaks(List<GasPeak> peaks, LocalDateTime snapNow, LocalDateTime now) {
        long shift = ChronoUnit.HOURS.between(snapNow.truncatedTo(ChronoUnit.HOURS), now.truncatedTo(ChronoUnit.HOURS));
        return peaks.stream().map(p -> new ScreenView.GasPeak((int) (p.hour() - shift), p.time(), p.value(), p.sensor(), p.address()))
                .filter(p -> p.hour() >= 0 && p.hour() < HOURS).toList();
    }

    /** 近 24 小时峰值最高的那次 CO 超限（巡视卡 CO 曲线上画它的报警值）；一样高时取开始得晚的。 */
    private static AlarmEvent topCoOver(List<AlarmEvent> events, LocalDateTime now) {
        LocalDateTime from = now.minusHours(HOURS);
        AlarmEvent top = null;
        for (AlarmEvent e : events) {
            if (e.gas() != SensorKind.CO || !Codes.T_OVER.equals(e.type())) continue;
            LocalDateTime t = AlarmTally.effectiveStart(e, now);
            if (t == null || !t.isAfter(from)) continue;
            if (top == null || peak(e) > peak(top) || (peak(e) == peak(top) && e.start().isAfter(top.start()))) top = e;
        }
        return top;
    }

    private static double peak(AlarmEvent e) {
        return e.maxValue() == null ? 0 : e.maxValue();
    }

    /**
     * 快照里的曲线最后一个点是这个库"现在"所在的整点；三个库合起来时按同一个"现在"对齐（库停在上一个小时的，整条往前挪，
     * 后面补 null——那几个小时没数据）。
     */
    static List<Double> align(List<Double> trend, LocalDateTime snapNow, LocalDateTime now) {
        long shift = ChronoUnit.HOURS.between(snapNow.truncatedTo(ChronoUnit.HOURS), now.truncatedTo(ChronoUnit.HOURS));
        if (shift == 0) return trend;
        int n = trend.size();
        Double[] out = new Double[n];
        for (int i = 0; i < n; i++) {
            long j = i + shift;
            if (j >= 0 && j < n) out[i] = trend.get((int) j);
        }
        return Collections.unmodifiableList(Arrays.asList(out));
    }

    private static List<Double> nulls() {
        return Collections.unmodifiableList(Arrays.asList(new Double[HOURS]));
    }

    // ---- kpi、片区 ----

    /**
     * 在线的矿有几个：只看实时（实时取到了、没离线）——报警没载入的矿状态是 unknown，但照样算在线（第十二轮 #5）；
     * 一个矿的实时都没取到是 null。
     */
    private static Integer online(List<Picked> ps) {
        int n = 0;
        boolean any = false;
        for (Picked p : ps) {
            if (p.f() == null || !p.f().realtimeLoaded()) continue;
            any = true;
            if (!p.f().offline()) n++;
        }
        return any ? n : null;
    }

    /** 几个矿相加：只加取到了的；一个都没取到是 null（第十二轮 #4）。 */
    private static Integer sum(List<MineRow> rows, Function<MineRow, Integer> f) {
        Integer s = null;
        for (MineRow r : rows) {
            Integer v = f.apply(r);
            if (v != null) s = s == null ? v : s + v;
        }
        return s;
    }

    private static Kpi kpi(List<Picked> picked) {
        List<MineRow> rows = picked.stream().map(Picked::row).toList();
        // 较昨日：各矿"昨天同一时刻为止"相加；原始条数（不合并）、其中平台判出的：各矿相加（这几个各矿那一行里都不放）
        Integer yesterday = daySum(picked, Day::alarmYesterday), alarmRaw = daySum(picked, Day::alarmTodayRaw),
                faultRaw = daySum(picked, Day::faultTodayRaw);
        return new Kpi(rows.size(), online(picked), sum(rows, MineRow::sensors), sum(rows, MineRow::sensorsOnline),
                sum(rows, MineRow::stations), sum(rows, MineRow::alarmNow), sum(rows, MineRow::faultNow),
                sum(rows, MineRow::alarmToday), sum(rows, MineRow::faultToday), yesterday, alarmRaw, faultRaw,
                daySum(picked, Day::alarmTodayPlatform));
    }

    /** 同 {@link #sum}：报警载入了的矿相加，一个都没有是 null。 */
    private static Integer daySum(List<Picked> picked, Function<Day, Integer> f) {
        Integer s = null;
        for (Picked p : picked) if (p.day() != null) s = (s == null ? 0 : s) + f.apply(p.day());
        return s;
    }

    private List<RegionRow> regionRows(List<Picked> picked) {
        List<RegionRow> out = new ArrayList<>();
        for (Region r : regions) {
            List<Picked> in = picked.stream().filter(p -> p.m().region().equals(r.key())).toList();
            if (in.isEmpty()) continue;
            List<MineRow> rows = in.stream().map(Picked::row).toList();
            out.add(new RegionRow(r.key(), r.name(), rows.size(), online(in), sum(rows, MineRow::sensors),
                    sum(rows, MineRow::sensorsOnline), sum(rows, MineRow::alarmNow), sum(rows, MineRow::faultNow),
                    sum(rows, MineRow::alarmToday), sum(rows, MineRow::faultToday)));
        }
        return out;
    }

    // ---- 传感器在线 7 类 ----

    private List<KindRow> kinds(List<Picked> picked) {
        List<KindRow> out = new ArrayList<>();
        for (SensorKind k : SensorKind.values()) {
            List<KindMine> per = new ArrayList<>();
            for (Picked p : picked) {
                boolean known = p.f() != null && p.f().realtimeLoaded();
                KindCount c = known ? p.f().kinds().get(k.ordinal()) : null;
                per.add(new KindMine(p.m().code(), p.m().name(), p.m().region(), c == null ? null : c.total(),
                        c == null ? null : c.online(), p.f() != null && p.f().offline()));
            }
            List<KindRegion> rs = new ArrayList<>();
            for (Region r : regions) {
                List<KindMine> in = per.stream().filter(x -> x.region().equals(r.key())).toList();
                if (!in.isEmpty()) rs.add(new KindRegion(r.key(), r.shortName(), kindSum(in, true), kindSum(in, false)));
            }
            out.add(new KindRow(k.key, k.label, kindSum(per, true), kindSum(per, false), rs, per));
        }
        return out;
    }

    /** 同 {@link #sum}：一个都没取到是 null。 */
    private static Integer kindSum(List<KindMine> list, boolean total) {
        Integer s = null;
        for (KindMine x : list) {
            Integer v = total ? x.total() : x.online();
            if (v != null) s = s == null ? v : s + v;
        }
        return s;
    }

    // ---- 报警 ----

    private static List<AlarmRow> alarms(List<Picked> picked, LocalDateTime now) {
        record Done(LocalDateTime end, AlarmRow row) {}
        List<AlarmRow> live = new ArrayList<>();
        List<Done> ended = new ArrayList<>();
        for (Picked p : picked) {
            if (p.f() == null) continue;
            if (p.f().ongoing() != null) for (LiveAlarm a : p.f().ongoing()) live.add(liveRow(p.m(), a, p.incidents()));
            if (p.incidents() != null)
                for (Ended e : p.incidents().ended()) ended.add(new Done(e.end() != null ? e.end() : e.main().start(), endedRow(p.m(), e)));
        }
        live.sort(Comparator.comparing(AlarmRow::start).reversed().thenComparing(AlarmRow::id));
        ended.sort(Comparator.comparing(Done::end).reversed().thenComparing(d -> d.row().id()));
        List<AlarmRow> out = new ArrayList<>(live);
        int n = 0;
        for (Done d : ended) {
            AlarmRow r = d.row();
            boolean statGas = AlarmEvent.STAT.equals(r.source()) && r.unreported() && r.gas() != null && !d.end().isBefore(now.minus(STAT_GAS_KEEP));
            boolean recentFan = r.id().startsWith("FAN|") && !d.end().isBefore(now.minusHours(24));
            if (n++ < ENDED_MAX || statGas || recentFan) out.add(r);
        }
        return out;
    }

    /**
     * 进行中的一条。value：超限、断电、超量程、预警照旧（模拟量此刻读数、取不到用报警期间最大值；开关量此刻状态的文字）；
     * 井下甲烷 / CO 的馈电异常也给此刻读数（领导最想知道此刻浓度；报警期间最大值查库全是 0，没意义，取不到就是 null）（第十二轮 #7）。
     * 测点断线 / 故障时此刻读数不可信（常是假的 0）：模拟量给报警期间峰值（断线前峰值），开关量给报警状态的文字，馈电异常给 null
     * （3.9b，第十四轮 P0-7；readingLost 给页面标"断线前峰值"）。
     */
    private static AlarmRow liveRow(Mine m, LiveAlarm a, Incidents in) {
        AlarmEvent e = a.event();
        Object value = null;
        if (VALUE_TYPES.contains(e.type())) {
            if (SensorTypes.analog(e.sensorType())) value = a.readingLost() || a.value() == null ? e.maxValue() : a.value();
            else value = a.text() != null && !a.readingLost() ? a.text() : SensorTypes.alarmText(e.sensorType());
        } else if (e.gas() != null && e.level() == Level.ALARM) {
            value = a.readingLost() ? null : a.value();
        }
        // 甲烷 / CO 读数有负的零漂（-0.02）：归 0，免得页面和语音出现"百分之负零点零二"（第十三轮 #7）
        if (e.gas() != null && value instanceof Double d && d < 0) value = 0.0;
        Repeat r = in.repeatOf(e);
        return row(m, e, a.companions(), value, null, null, true, r.times(), r.firstStart(), e.estimated(), a.readingLost(),
                a.recoveredSince() == null ? null : DbTime.fmt(a.recoveredSince()), a.mergedFrom());
    }

    private static AlarmRow endedRow(Mine m, Ended i) {
        AlarmEvent e = i.main();
        Object value = null;
        if (VALUE_TYPES.contains(e.type())) value = SensorTypes.analog(e.sensorType()) ? i.peak() : SensorTypes.alarmText(e.sensorType());
        return row(m, e, i.companions(), value, i.end() == null ? null : DbTime.fmt(i.end()), i.seconds(), false, i.times(), i.firstStart(),
                i.estimated(), false, null, e.mergedFrom());
    }

    private static AlarmRow row(Mine m, AlarmEvent e, List<String> companions, Object value, String end, Long seconds,
            boolean ongoing, int times, LocalDateTime firstStart, boolean estimated, boolean readingLost, String recoveredSince, String mergedFrom) {
        String st = e.sensorType();
        return new AlarmRow(e.key(), m.code(), m.name(), e.type(), Codes.typeName(e.type(), st), level(e.level()),
                e.gas() == null ? null : e.gas().key, List.copyOf(companions), st, SensorTypes.name(st, e.gas()), e.address(),
                value, SensorTypes.unit(e.unit(), st, e.gas()), SensorTypes.analog(st) ? e.alarmValue() : null, DbTime.fmt(e.start()), end,
                seconds, ongoing, e.source(), e.unreported(), ongoing ? null : e.closeReason(), times, DbTime.fmt(firstStart), estimated, readingLost, recoveredSince, mergedFrom,
                e.low() && e.alarmValue() != null, e.sensor(), e.report());
    }

    private static String level(Level lv) {
        return switch (lv) {
            case ALARM -> "alarm";
            case FAULT -> "fault";
            case WARN -> "warn";
            case INFO -> "info";
            case OTHER -> "other";
        };
    }

    // ---- 逐小时、库的状态 ----

    /** 近 24 小时逐小时；授权的矿报警一个都没载入过时，小时照给、数全是 null（不画成一条贴地的 0，第十二轮 #4）。 */
    private static List<HourRow> hours(List<AlarmEvent> events, LocalDateTime now, boolean loaded, Merge merge) {
        List<HourRow> out = new ArrayList<>(HOURS);
        for (Hour h : AlarmTally.hourly(events, now, HOURS, merge)) {
            String label = String.format("%02d时", h.start().getHour());
            out.add(loaded ? new HourRow(label, h.alarm(), h.fault(), h.info(), h.alarmPrev(), h.faultPrev())
                    : new HourRow(label, null, null, null, null, null));
        }
        return out;
    }

    private static List<DbHealth> health(List<DbSnapshot> used) {
        List<DbHealth> out = new ArrayList<>();
        for (DbSnapshot s : used)
            out.add(new DbHealth(s.db(), s.name(), s.realtime().loaded() ? DbTime.fmt(s.now()) : null, part(s.realtime()),
                    part(s.alarms()), part(s.reconcile()), part(s.stats())));
        return out;
    }

    private static PartView part(Part p) {
        return new PartView(p.loaded(), local(p.okAt()), local(p.failAt()), p.errorKind() == null ? null : p.errorKind().name(),
                p.failsInRow());
    }

    private static String local(Instant t) {
        return t == null ? null : DbTime.fmt(LocalDateTime.ofInstant(t, DbTime.ZONE).withNano(0));
    }
}
