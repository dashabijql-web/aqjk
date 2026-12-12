package com.xkjt.aqjk.screen;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.config.DbSettings.Conn;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleProperties;
import com.xkjt.aqjk.screen.AlarmTally.Day;
import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;

/**
 * 连三个真库跑一遍采集（只读，用新平台的只读账号 AQJK_READ），把每个矿算出来的数打出来，好和另外手写的核对 SQL 对。平时不跑；Mac 上手动：
 * {@code cd server && mvn -q test -Dtest=ScreenLiveTest -Daqjk.live=true}
 */
@EnabledIfSystemProperty(named = "aqjk.live", matches = "true")
class ScreenLiveTest {

    /** 和 application.yml 的 aqjk.mines 一样。 */
    static final List<Mine> MINES = List.of(
            new Mine("652201028630", "哈密能源", "xj", "xj", null), new Mine("652923021494", "天山俄矿", "xj", "xj", null),
            new Mine("652923021507", "夏阔坦", "xj", "xj", null), new Mine("654226009814", "赛尔六矿", "xj", "xj", null),
            new Mine("654226019550", "红山能源", "xj", "xj", null), new Mine("610301006605", "郭家河", "sg", "sg", null),
            new Mine("620823009201", "新安", "sg", "sg", null), new Mine("620823009202", "百贯沟", "sg", "sg", null),
            new Mine("620823009203", "张双楼", "xz", "sg", null), new Mine("110201801000", "森泰", "tg", "tg", null),
            new Mine("141026014453", "玉华", "tg", "tg", null));

    @Test
    void collectAllThree() throws Exception {
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj", new Db("新疆库", null, null, null, "新疆联网（新疆库，aqjk 只读）", "XJLW"),
                "sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"),
                "tg", new Db("托管库", null, null, null, "托管矿井（aqjk 只读）", "MKTG")), MINES, Fx.rawRules(), List.of());
        SensorRules rules = new SensorRules(props.rules());
        CollectProperties cp = CollectProperties.defaults();
        for (Conn c : new DbSettings(props).all().values()) {
            List<Mine> mines = MINES.stream().filter(m -> m.db().equals(c.key())).toList();
            try (OracleDb db = new OracleDb(c, OracleProperties.defaults())) {
                db.refreshTablesAsync("测试");
                for (int i = 0; i < 100 && !db.tables().loaded(); i++) Thread.sleep(100);
                assertTrue(db.tables().loaded(), db.name() + " 表名单没载入");
                AtomicReference<DbSnapshot> ref = new AtomicReference<>();
                OracleSource src = new OracleSource(db, mines, cp.alarmWindowDays(), rules.gasTypes(mines.stream().map(Mine::code).toList()));
                // 实时值判报警也跑（只在内存里判、不写本机库），打印此刻判出了什么
                DbCollector col = new DbCollector(c.key(), c.name(), mines, src, rules, cp, DetectProperties.defaults(), null,
                        Clock.systemDefaultZone(), Runnable::run, ref::set);
                long t0 = System.nanoTime();
                col.realtimeCycle(); // 第一轮：全量 + 实时
                long t1 = System.nanoTime();
                col.realtimeCycle(); // 第二轮：实时 + 增量
                long t2 = System.nanoTime();
                col.statsCycle(); // 补 24 小时统计
                long t3 = System.nanoTime();
                col.statsCycle(); // 之后每 5 分钟那种
                long t4 = System.nanoTime();
                col.reconcile();
                long t5 = System.nanoTime();
                DbSnapshot s = ref.get();
                System.out.printf("%n===== %s 库时钟 %s｜全量+实时 %d ms｜实时+增量 %d ms｜补统计 %d ms｜统计回看 %d ms｜对账 %d ms%n", s.name(),
                        DbTime.fmt(s.now()), ms(t0, t1), ms(t1, t2), ms(t2, t3), ms(t3, t4), ms(t4, t5));
                System.out.printf("实时 %s｜报警 %s｜统计 %s%n", s.realtime(), s.alarms(), s.stats());
                assertTrue(s.realtime().loaded() && s.alarms().loaded() && s.stats().loaded(), s.name() + " 有一类没载入");
                var events = s.mines().values().stream().flatMap(m -> m.events().stream()).filter(AlarmEvent::fromMine).toList();
                System.out.printf("REPORT %s 事件 %d 有原因或措施 %d 有录入时间 %d%n", c.key(), events.size(),
                        events.stream().filter(e -> e.report() != null).count(),
                        events.stream().filter(e -> e.report() != null && e.report().enteredAt() != null).count());
                for (var m : s.mines().values()) {
                    assertTrue(m.points().size() == m.sensors());
                    assertTrue(m.points().stream().filter(MinePoints.Point::online).count() == m.sensorsOnline());
                    assertTrue(m.stationStatus() != null && m.stationStatus().size() == m.stations());
                    System.out.printf("DETAIL %s 测点 %d/%d 分站 %d 其中未匹配 %d 过期 %d%n", m.name(), m.sensorsOnline(), m.sensors(),
                            m.stations(), m.stationStatus().stream().filter(x -> "未匹配".equals(x.note())).count(),
                            m.stationStatus().stream().filter(x -> "数据过期".equals(x.note())).count());
                }
                print(s);
                checkNewColumns(src, s.now());
                var sensorsNow = src.realtime(null).sensors();
                var over = sensorsNow.stream().filter(x -> "MN".equals(x.valueType()) && x.value() != null && x.alarmMax() != null
                        && x.alarmMax() > 0 && x.value() >= x.alarmMax()).toList();
                long cal = over.stream().filter(x -> (x.status() & Codes.ST_CALIBRATE) != 0).count();
                long bad = over.stream().filter(x -> (x.status() & Codes.ST_NOT_REAL) != 0).count();
                long warned = over.stream().filter(x -> x.warn() != null).count();
                long p4002 = over.stream().filter(x -> Codes.FAULT_SENSOR_TYPES.contains(x.type())).count();
                System.out.printf("此刻读数 ≥ 报警值的模拟量 %d 个：带标校位 %d、带故障位 %d、矿上正报着（WARN_STATUS）%d、分站电源 %d%n",
                        over.size(), cal, bad, warned, p4002);
                for (var x : over) System.out.printf("   · %s %s 读数 %s 报警值 %s 状态位 %d 矿上 %s 读数时间 %s%n", x.mine(), x.address(), x.value(),
                        x.alarmMax(), x.status(), x.warn(), DbTime.fmt(x.valueTime()));
                // 3.9d：没结束的矿上记录里，此刻不算进行中、给平台判定时当它在开始那一刻结束的（孤儿）
                var raw = col.mineEvents();
                var view = col.eventsForDetectors();
                long open = raw.stream().filter(e -> !e.ended() && !Codes.T_CALIBRATE.equals(e.type())).count();
                long closed = 0, calCapped = 0;
                for (int i = 0; i < raw.size(); i++) {
                    if (raw.get(i).ended() || !view.get(i).ended()) continue;
                    if (Codes.T_CALIBRATE.equals(raw.get(i).type())) calCapped++;
                    else closed++;
                }
                System.out.printf("没结束的矿上记录（不含标校）%d 条，其中孤儿（不算进行中、开始 10 分钟以上）%d 条；没结束的标校封顶 30 分钟的 %d 条%n", open,
                        closed, calCapped);
                var found = col.detector().current();
                System.out.printf("实时值判出（此刻内存里）%d 条%n", found.size());
                for (var d : found)
                    System.out.printf("   %s %s %s 开始 %s 峰值 %s（报警值 %s）%s %s%n", d.mine, d.address, d.dir, DbTime.fmt(d.start), d.peak,
                            d.threshold, d.active ? "进行中" : "结束 " + d.closeReason, d.ycbj);
            }
        }
    }

    /** 实时值判报警要的新列（12-11 加）：实时表的报警下限、解除值、断电值、值类型，统计的极值时刻、最小值、平均值，三个库都取得到 */
    private static void checkNewColumns(OracleSource src, LocalDateTime now) {
        var sensors = src.realtime(null).sensors();
        long min = sensors.stream().filter(x -> x.alarmMin() != null && x.alarmMin() > 0).count();
        long dis = sensors.stream().filter(x -> x.disAlarmMax() != null).count();
        long cut = sensors.stream().filter(x -> x.cutoffMax() != null).count();
        var types = sensors.stream().collect(Collectors.groupingBy(x -> String.valueOf(x.valueType()), java.util.TreeMap::new, Collectors.counting()));
        var all = src.stats(now.minusMinutes(30), now.plusMinutes(5), false);
        var gas = src.stats(now.minusMinutes(30), now.plusMinutes(5), true);
        long withTimes = all.stream().filter(x -> x.maxTime() != null && x.minTime() != null && x.min() != null && x.avg() != null).count();
        System.out.printf("新列：测点 %d，报警下限 > 0 的 %d、有解除上限 %d、有断电值 %d、值类型 %s｜统计近 30 分钟 全部 %d 行（极值时刻、最小、平均都有的 %d）、只甲烷 CO %d 行%n",
                sensors.size(), min, dis, cut, types, all.size(), withTimes, gas.size());
        assertTrue(!all.isEmpty() && withTimes > all.size() * 0.99, "统计新列取不全");
        assertTrue(gas.size() < all.size(), "只取甲烷 CO 的应该更少");
        // 定点查日表（统计判报警看"那 5 分钟里有没有标校"用）：挑几个最近有读数的模拟量测点，查近 15 分钟
        var picked = sensors.stream().filter(x -> "MN".equals(x.valueType()) && x.valueTime() != null && x.valueTime().isAfter(now.minusMinutes(5)))
                .limit(3).toList();
        for (var x : picked) {
            long t0 = System.nanoTime();
            var rd = src.readings(x.code(), now.minusMinutes(15), now.plusMinutes(1));
            System.out.printf("日表定点查 %s %s：近 15 分钟 %d 条，%d ms，状态位 %s%n", x.code(), x.address(), rd.size(), (System.nanoTime() - t0) / 1_000_000,
                    rd.stream().map(r -> r.status()).distinct().toList());
        }
        assertTrue(picked.isEmpty() || picked.stream().anyMatch(x -> !src.readings(x.code(), now.minusMinutes(15), now.plusMinutes(1)).isEmpty()),
                "最近有读数的测点日表里却查不到");
    }

    /**
     * 拿某一天的 5 分钟统计（全部模拟量）回放统计判定，看照现在的规则会判出几条（报警值用此刻实时表的，矿上报的用内存里近 35 天的）。
     * {@code mvn -q test -Dtest=ScreenLiveTest#replayStatsOneDay -Daqjk.live=true -Daqjk.replay.day=2026-12-10}
     */
    @Test
    void replayStatsOneDay() throws Exception {
        String day = System.getProperty("aqjk.replay.day", "2026-12-10");
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj", new Db("新疆库", null, null, null, "新疆联网（新疆库，aqjk 只读）", "XJLW"),
                "sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"),
                "tg", new Db("托管库", null, null, null, "托管矿井（aqjk 只读）", "MKTG")), MINES, Fx.rawRules(), List.of());
        SensorRules rules = new SensorRules(props.rules());
        CollectProperties cp = CollectProperties.defaults();
        LocalDateTime from = LocalDateTime.parse(day + "T00:00:00"), to = from.plusDays(1);
        for (Conn c : new DbSettings(props).all().values()) {
            List<Mine> mines = MINES.stream().filter(m -> m.db().equals(c.key())).toList();
            try (OracleDb db = new OracleDb(c, OracleProperties.defaults())) {
                db.refreshTablesAsync("测试");
                for (int i = 0; i < 100 && !db.tables().loaded(); i++) Thread.sleep(100);
                OracleSource src = new OracleSource(db, mines, cp.alarmWindowDays(), rules.gasTypes(mines.stream().map(Mine::code).toList()));
                var sensors = src.realtime(null).sensors();
                Map<String, Rows.Sensor> byCode = new java.util.HashMap<>();
                for (var x : sensors) byCode.put(x.code(), x);
                AlarmBook book = new AlarmBook();
                var load = src.alarmsFull(from.minusDays(1));
                book.replaceAll(load.rows());
                var events = detectorView(book.events(byCode::get, rules), sensors, rules, cp, load.now());
                List<Rows.Stat> rows = new ArrayList<>();
                for (LocalDateTime h = from; h.isBefore(to); h = h.plusHours(1)) rows.addAll(src.stats(h, h.plusHours(1), false));
                int[] lookups = {0};
                StatDetector det = new StatDetector(c.key(), rules, DetectProperties.defaults());
                var out = det.cycle(to.plusHours(1), rows, byCode, events, new StatDetector.Lookup() {
                    @Override
                    public List<Rows.Reading> readings(String sensor, LocalDateTime f, LocalDateTime t) {
                        lookups[0]++;
                        return src.readings(sensor, f, t);
                    }

                    @Override
                    public List<RealtimeDetector.Derived> nearby(String sensor, LocalDateTime f, LocalDateTime t) {
                        return List.of();
                    }
                });
                long over = rows.stream().filter(r -> {
                    var x = byCode.get(r.sensor());
                    return x != null && r.max() != null && x.alarmMax() != null && x.alarmMax() > 0 && r.max() >= x.alarmMax();
                }).count();
                System.out.printf("%n===== %s %s 统计 %d 行，最大值 ≥ 报警值 %d 行，查日表 %d 次，判出 %d 条%n", c.name(), day, rows.size(), over, lookups[0], out.size());
                for (var d : out) {
                    var cal = events.stream().filter(e -> e.sensor().equals(d.sensor) && Codes.T_CALIBRATE.equals(e.type())
                            && !e.start().isAfter(d.start) && !e.until(to.plusHours(1)).isBefore(d.start)).findFirst();
                    System.out.printf("   %s %s %s %s 峰值 %s（报警值 %s）矿上标的时段 %s～%s ×%d %s%s｜极值时刻在矿上标校记录里：%s%n", d.mine, d.address, d.dir,
                            DbTime.fmt(d.start), d.peak, d.threshold, DbTime.fmt(d.slotStart), DbTime.fmt(d.slotEnd), d.repeat, d.ycbj,
                            d.meta == null ? "" : " " + d.meta, cal.map(e -> "是（" + DbTime.fmt(e.start()) + " 起）").orElse("否"));
                }
            }
        }
    }

    /**
     * 矿上报的反复报警按不同间隔合并，某一天（到某一刻）今日报警 / 故障各是多少（3.7b 和 12-11 手写 SQL 的五档对照表对数；给领导的表也用它）。
     * {@code mvn -q test -Dtest=ScreenLiveTest#replayMergeOneDay -Daqjk.live=true -Daqjk.replay.day=2026-12-10 -Daqjk.replay.until=23:59:59}
     * （间隔可用 {@code -Daqjk.replay.gaps=0,30,60,120,180,300} 换）
     */
    @Test
    void replayMergeOneDay() throws Exception {
        String day = System.getProperty("aqjk.replay.day", "2026-12-10");
        String until = System.getProperty("aqjk.replay.until", "23:59:59");
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj", new Db("新疆库", null, null, null, "新疆联网（新疆库，aqjk 只读）", "XJLW"),
                "sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"),
                "tg", new Db("托管库", null, null, null, "托管矿井（aqjk 只读）", "MKTG")), MINES, Fx.rawRules(), List.of());
        SensorRules rules = new SensorRules(props.rules());
        CollectProperties cp = CollectProperties.defaults();
        LocalDateTime from = LocalDateTime.parse(day + "T00:00:00"), now = LocalDateTime.parse(day + "T" + until);
        int[] gaps = java.util.Arrays.stream(System.getProperty("aqjk.replay.gaps", "0,30,60,120,180,300").split(",")).mapToInt(Integer::parseInt).toArray();
        int[] alarmAll = new int[gaps.length], faultAll = new int[gaps.length];
        int[] gasApart = new int[2];
        Map<String, String> perMine = new java.util.LinkedHashMap<>();
        for (Conn c : new DbSettings(props).all().values()) {
            List<Mine> mines = MINES.stream().filter(m -> m.db().equals(c.key())).toList();
            try (OracleDb db = new OracleDb(c, OracleProperties.defaults())) {
                db.refreshTablesAsync("测试");
                for (int i = 0; i < 100 && !db.tables().loaded(); i++) Thread.sleep(100);
                OracleSource src = new OracleSource(db, mines, cp.alarmWindowDays(), rules.gasTypes(mines.stream().map(Mine::code).toList()));
                Map<String, Rows.Sensor> byCode = new java.util.HashMap<>();
                for (var x : src.realtime(null).sensors()) byCode.put(x.code(), x);
                AlarmBook book = new AlarmBook();
                book.replaceAll(src.alarmsFull(from.minusDays(1)).rows());
                // 只要到 until 为止开始的（比 until 晚 5 分钟以内的也不要：AlarmTally 会把它们当"现在"）
                List<AlarmEvent> events = book.events(byCode::get, rules).stream().filter(e -> !e.start().isAfter(now)).toList();
                for (Mine m : mines) {
                    List<AlarmEvent> ev = events.stream().filter(e -> e.mine().equals(m.code())).toList();
                    StringBuilder sb = new StringBuilder();
                    for (int g : gaps) {
                        Day d = AlarmTally.day(ev, now, new Merge(java.time.Duration.ofSeconds(g), false));
                        sb.append(String.format("%5d/%-4d", d.alarmToday(), d.faultToday()));
                    }
                    perMine.put(m.name(), sb.toString());
                }
                for (int i = 0; i < gaps.length; i++) {
                    Day d = AlarmTally.day(events, now, new Merge(java.time.Duration.ofSeconds(gaps[i]), false));
                    alarmAll[i] += d.alarmToday();
                    faultAll[i] += d.faultToday();
                }
                Day g = AlarmTally.day(events, now, new Merge(java.time.Duration.ofSeconds(180), true));
                gasApart[0] += g.alarmToday();
                gasApart[1] += g.faultToday();
            }
        }
        System.out.printf("%n===== %s 00:00～%s 矿上报的：今日报警 / 故障（间隔 %s 秒）%n", day, until, java.util.Arrays.toString(gaps));
        perMine.forEach((k, v) -> System.out.printf("   %-6s %s%n", k, v));
        System.out.printf("   合计 报警 %s｜故障 %s%n", java.util.Arrays.toString(alarmAll), java.util.Arrays.toString(faultAll));
        System.out.printf("   3 分钟 + 甲烷 / CO 报警不合并：报警 %d｜故障 %d%n", gasApart[0], gasApart[1]);
    }

    /**
     * 停机补算（3.8）拿真库回放一段：日表 15 分钟一段取、按读数回放实时判定（只在内存里，不写本机库），打出每段耗时、判出了什么。
     * {@code mvn -q test -Dtest=ScreenLiveTest#replayGap -Daqjk.live=true -Daqjk.replay.from="2026-12-11 08:00:00" -Daqjk.replay.to="2026-12-11 12:00:00"}
     * （{@code -Daqjk.replay.dbs=tg} 只跑某几个库）
     */
    @Test
    void replayGap() throws Exception {
        LocalDateTime from = DbTime.parse(System.getProperty("aqjk.replay.from", "2026-12-11 08:00:00"));
        LocalDateTime to = DbTime.parse(System.getProperty("aqjk.replay.to", "2026-12-11 12:00:00"));
        List<String> only = List.of(System.getProperty("aqjk.replay.dbs", "xj,sg,tg").split(","));
        // 对照用：报警值乘这个数（比如 0.3，看回放在真数据上判不判得出东西；只在内存里）
        double scale = Double.parseDouble(System.getProperty("aqjk.replay.scale", "1"));
        Duration slice = Duration.parse(System.getProperty("aqjk.replay.slice", "PT5M"));
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj", new Db("新疆库", null, null, null, "新疆联网（新疆库，aqjk 只读）", "XJLW"),
                "sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"),
                "tg", new Db("托管库", null, null, null, "托管矿井（aqjk 只读）", "MKTG")), MINES, Fx.rawRules(), List.of());
        SensorRules rules = new SensorRules(props.rules());
        CollectProperties cp = CollectProperties.defaults();
        DetectProperties dp = DetectProperties.defaults();
        for (Conn c : new DbSettings(props).all().values()) {
            if (!only.contains(c.key())) continue;
            List<Mine> mines = MINES.stream().filter(m -> m.db().equals(c.key())).toList();
            try (OracleDb db = new OracleDb(c, OracleProperties.defaults())) {
                db.refreshTablesAsync("测试");
                for (int i = 0; i < 100 && !db.tables().loaded(); i++) Thread.sleep(100);
                OracleSource src = new OracleSource(db, mines, cp.alarmWindowDays(), rules.gasTypes(mines.stream().map(Mine::code).toList()));
                var sensors = src.realtime(null).sensors().stream().map(x -> scale == 1 || x.alarmMax() == null ? x
                        : new Rows.Sensor(x.code(), x.mine(), x.station(), x.type(), x.address(), x.alarmMax() * scale, x.unit(), x.value(), x.other(),
                                x.warn(), x.status(), x.valueTime(), x.onDes(), x.offDes(), x.alarmMin(), null, x.disAlarmMin(), x.cutoffMax(),
                                x.valueType())).toList();
                Map<String, Rows.Sensor> byCode = new java.util.HashMap<>();
                for (var x : sensors) byCode.put(x.code(), x);
                AlarmBook book = new AlarmBook();
                var load = src.alarmsFull(from.minusDays(1));
                book.replaceAll(load.rows());
                var events = detectorView(book.events(byCode::get, rules), sensors, rules, cp, load.now());
                RealtimeDetector det = new RealtimeDetector(c.key(), rules, dp);
                MonitorBackfill g = new MonitorBackfill(det, rules, mines, sensors, from, to, dp.calibrateStuck().plusMinutes(5));
                Map<String, RealtimeDetector.Derived> all = new java.util.LinkedHashMap<>();
                long query = 0, replay = 0, maxQuery = 0;
                int slices = 0, maxRows = 0;
                for (LocalDateTime a = g.warmFrom; a.isBefore(to); a = a.plus(slice)) {
                    LocalDateTime b = a.plus(slice).isAfter(to) ? to : a.plus(slice);
                    long t0 = System.nanoTime();
                    var rows = src.monitor(a, b);
                    long t1 = System.nanoTime();
                    for (var d : g.feed(rows, b, events)) all.put(d.uid, d);
                    long t2 = System.nanoTime();
                    RealtimeDetector.Derived.saved(new ArrayList<>(all.values()), b);
                    query += t1 - t0;
                    replay += t2 - t1;
                    maxQuery = Math.max(maxQuery, t1 - t0);
                    maxRows = Math.max(maxRows, rows.size());
                    slices++;
                }
                for (var d : det.current()) all.put(d.uid, d);
                System.out.printf("%n===== %s %s～%s：%d 段，读数 %d 条（一段最多 %d 行），取日表共 %d ms（一段最长 %d ms），回放共 %d ms，%d 步%n", c.name(),
                        DbTime.fmt(from), DbTime.fmt(to), slices, g.rows, maxRows, query / 1_000_000, maxQuery / 1_000_000, replay / 1_000_000, g.steps);
                var byState = all.values().stream().collect(Collectors.groupingBy(d -> d.ycbj, java.util.TreeMap::new, Collectors.counting()));
                System.out.printf("判出 %d 条：%s%n", all.size(), byState);
                for (var d : all.values().stream().limit(15).toList())
                    System.out.printf("   %s %s %s %s～%s 峰值 %s（报警值 %s）%s %s%n", d.mine, d.address, d.dir, DbTime.fmt(d.start),
                            d.end == null ? "进行中" : DbTime.fmt(d.end), d.peak, d.threshold, d.closeReason == null ? "" : d.closeReason, d.ycbj);
            }
        }
    }

    /**
     * 平台判定看的矿上报警：和采集器一样（3.9d），没结束、此刻不算进行中、开始 10 分钟以上的孤儿当它在开始那一刻结束，没结束的标校最多算 30 分钟。
     * {@code -Daqjk.replay.orphans=old} 照 3.9 以前（没结束的一律当矿上正报着），对照用。
     */
    private static List<AlarmEvent> detectorView(List<AlarmEvent> events, List<Rows.Sensor> sensors, SensorRules rules, CollectProperties cp,
            LocalDateTime now) {
        if ("old".equals(System.getProperty("aqjk.replay.orphans"))) return events;
        var live = new SnapshotBuilder(rules, cp).mineLive(sensors, events, now, null, Map.of(), Set.of()).keys();
        var view = SnapshotBuilder.closeOrphans(events, live, now, DetectProperties.defaults().calibrateStuck());
        long n = 0;
        for (int i = 0; i < events.size(); i++) if (!events.get(i).ended() && view.get(i).ended()) n++;
        System.out.printf("（矿上没结束的记录里当孤儿 / 标校封顶的 %d 条）%n", n);
        return view;
    }

    private static long ms(long a, long b) {
        return (b - a) / 1_000_000;
    }

    private static void print(DbSnapshot s) {
        LocalDateTime now = s.now();
        for (MineFacts m : s.mines().values()) {
            Merge merge = TallyProperties.defaults().merge();
            Day d = AlarmTally.day(m.events(), now, merge);
            System.out.printf("-- %s %s 最后上传 %s（看到在动 %s）%s｜测点 %d/%d｜分站 %d｜%s%n", m.name(), m.code(),
                    m.lastUpload() == null ? "无" : DbTime.fmt(m.lastUpload()), m.lastSeen() == null ? "无" : DbTime.fmt(m.lastSeen()),
                    m.offline() ? "（离线）" : "", m.sensorsOnline(), m.sensors(),
                    m.stations(), m.kinds().stream().map(k -> k.kind().label + " " + k.online() + "/" + k.total())
                            .collect(Collectors.joining("、")));
            System.out.printf("   甲烷最高 %s｜CO 最高 %s%n", m.ch4At(), m.coAt());
            System.out.printf("   今日报警 %d 次（原始 %d 条，昨日同时 %d）故障 %d 次（原始 %d 条，昨日同时 %d）｜近 24 小时 CO 超限 %d｜快照里报警 %d 条%n",
                    d.alarmToday(), d.alarmTodayRaw(), d.alarmYesterday(), d.faultToday(), d.faultTodayRaw(), d.faultYesterday(),
                    AlarmTally.gasOver(m.events(), SensorKind.CO, now, 24, merge), m.events().size());
            for (LiveAlarm a : m.ongoing())
                System.out.printf("   进行中 %s %s%s %s %s 开始 %s 读数 %s/%s %s%s%s%n", a.event().source(), a.event().type(), a.companions(),
                        a.event().sensor(), a.event().address(), DbTime.fmt(a.event().start()), a.value(), a.other(), a.text() == null ? "" : a.text(),
                        a.readingLost() ? " 读数不可信（峰值 " + a.event().maxValue() + "）" : "",
                        a.recoveredSince() == null ? "" : " 读数正常从 " + DbTime.fmt(a.recoveredSince()));
            for (LiveAlarm a : m.gasBeforeOffline())
                System.out.printf("   离线前没恢复的气体报警 %s %s 开始 %s%n", a.event().type(), a.event().address(), DbTime.fmt(a.event().start()));
            for (AlarmEvent e : m.events())
                if (e.low()) System.out.printf("   低于下限报的 %s %s 开始 %s 最低 %s 下限 %s%n", e.type(), e.address(), DbTime.fmt(e.start()), e.maxValue(),
                        e.alarmValue());
            System.out.printf("   甲烷曲线 %s%n   CO 曲线   %s%n", m.ch4Trend(), m.coTrend());
        }
        List<MineFacts> all = new ArrayList<>(s.mines().values());
        List<AlarmEvent> ev = all.stream().flatMap(m -> m.events().stream()).toList();
        System.out.printf("全库近 24 小时逐小时（报警/故障/标校｜前一天报警/故障）：%s%n", AlarmTally.hourly(ev, now, 24, TallyProperties.defaults().merge()).stream()
                .map(h -> h.start().getHour() + "时 " + h.alarm() + "/" + h.fault() + "/" + h.info() + "｜" + h.alarmPrev() + "/" + h.faultPrev())
                .collect(Collectors.joining("，")));
        printRows(s);
    }

    /** 列表合成一行行（3.10）：合成前后各几行、反复最多的几行；今天开始的报警档，行数（已结束 + 进行中）和今日报警次数对得上 */
    private static void printRows(DbSnapshot s) {
        Merge m3 = TallyProperties.defaults().merge();
        List<String> top = new ArrayList<>();
        int before = 0, after = 0;
        for (MineFacts m : s.mines().values()) {
            Incidents in = new Incidents(m.events(), m.ongoing(), s.now(), m3);
            before += new Incidents(m.events(), m.ongoing(), s.now(), Merge.NONE).ended().size();
            after += in.ended().size();
            LocalDateTime today = s.now().truncatedTo(java.time.temporal.ChronoUnit.DAYS);
            long rows = in.ended().stream().filter(e -> e.main().level() == Codes.Level.ALARM && !e.firstStart().isBefore(today)).count()
                    + m.ongoing().stream().filter(a -> a.event().level() == Codes.Level.ALARM && !in.repeatOf(a.event()).firstStart().isBefore(today)).count();
            int count = AlarmTally.day(m.events(), s.now(), m3).alarmToday();
            System.out.printf("   %s 今天的报警行 %d、今日报警 %d 次%s%n", m.name(), rows, count, rows == count ? "" : "  ← 不一样");
            in.ended().stream().filter(e -> e.times() > 1).sorted((a, b) -> b.times() - a.times()).limit(3).forEach(e -> top.add(String.format(
                    "   ×%d %s %s%s %s %s～%s 共 %s 秒 峰值 %s", e.times(), m.name(), e.main().type(), e.companions(), e.main().address(),
                    DbTime.fmt(e.firstStart()), e.end() == null ? "?" : DbTime.fmt(e.end()), e.seconds(), e.peak())));
        }
        System.out.printf("已结束的 %d 行 → 合成 %d 行；反复的：%n%s%n", before, after, String.join("\n", top));
        ScreenView v = new ScreenProjector(() -> List.of(s), new AqjkProperties(null, Map.of(), MINES, Fx.rawRules(), ScreenProjectorTest.REGIONS))
                .build(List.of(s), s.mines().keySet());
        System.out.printf("接口：kpi %s%n", v.kpi());
        for (var r : v.alarms().stream().limit(6).toList()) System.out.println("   " + r);
    }
}
