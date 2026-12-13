package com.xkjt.aqjk.screen;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleProperties;
import com.xkjt.aqjk.oracle.Table;
import com.xkjt.aqjk.oracle.TableCatalog;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 只读离线回放。每次只开一个库，统计每次一小时，日表每次 15 分钟，按天落压缩文件。输出目录在仓库外。 */
@EnabledIfSystemProperty(named = "aqjk.gas.replay", matches = "true")
class GasReplayLiveTest {
    private static AqjkProperties properties() {
        return new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj", new Db("新疆库", null, null, null, "新疆联网（新疆库，aqjk 只读）", "XJLW"),
                "sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"),
                "tg", new Db("托管库", null, null, null, "托管矿井（aqjk 只读）", "MKTG")), ScreenLiveTest.MINES, Fx.rawRules(), List.of());
    }

    private static Path output(LocalDateTime end) throws Exception {
        Path dir = Path.of(System.getProperty("aqjk.gas.dir")).toRealPath();
        if (dir.startsWith(Path.of("..").toRealPath())) throw new IllegalArgumentException("回放数据不能写入仓库");
        Path marker = dir.resolve("window.txt");
        if (!Files.exists(marker)) {
            try (var contents = Files.list(dir)) {
                if (contents.findAny().isPresent()) throw new IllegalStateException("新窗口须使用空目录");
            }
            Files.writeString(marker, end.toLocalDate().toString(), java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        if (!Files.readString(marker).trim().equals(end.toLocalDate().toString()))
            throw new IllegalStateException("禁止拼接不同回放日期的缓存");
        return dir;
    }

    // 单独查离线窗口，不能按运行当天推算年表。起点前还要覆盖原始值的 7 小时和遮挡的 15 分钟。
    static final String EVENT_SQL = "select /*+ FULL(a) */ " + OracleSource.ALARM_COLS + " from %s a"
            + " where a.MINE_CODE in (%s) and (a.STARTTIME >= ? or a.ENDTIME is null or a.ENDTIME >= ?)";

    static List<Table> eventTables(TableCatalog tables, LocalDateTime start, LocalDateTime now) {
        var result = new ArrayList<Table>();
        // 另向前查一个年表，保留上年开始、本年结束的长事件。窗口所需的年表看不到时停止提取。
        tables.at(Family.SENSOR_ALARM, start.minusDays(2).minusYears(1)).ifPresent(result::add);
        for (var part : tables.split(Family.SENSOR_ALARM, start.minusDays(2), now.plusSeconds(1))) {
            if (!part.exists()) throw new IllegalStateException("缺报警年表 " + part.name());
            result.add(part.table());
        }
        if (now.plusDays(1).getYear() != now.getYear())
            tables.at(Family.SENSOR_ALARM, now.plusDays(1)).ifPresent(result::add);
        return result;
    }

    static Object[] eventParams(List<String> codes, LocalDateTime start) {
        var params = new ArrayList<>(codes);
        params.add(DbTime.fmt(start.minusDays(2)));
        params.add(DbTime.fmt(start.minusHours(7).minusMinutes(15)));
        return params.toArray();
    }

    private static List<Alarm> eventRows(OracleDb db, List<Mine> mines, LocalDateTime start, LocalDateTime now) {
        var tables = eventTables(db.tables(), start, now);
        var params = eventParams(mines.stream().map(Mine::code).toList(), start);
        var marks = String.join(",", Collections.nCopies(mines.size(), "?"));
        return db.online("F0 回放遮挡", session -> {
            var rows = new ArrayList<Alarm>();
            for (var table : tables)
                session.each(EVENT_SQL.formatted(table.name(), marks), OracleSource.alarmInto(rows), params);
            return rows;
        });
    }

    @Test
    void extract() throws Exception {
        var props = properties();
        LocalDateTime end = LocalDate.parse(System.getProperty("aqjk.gas.end")).atStartOfDay();
        LocalDateTime start = end.minusDays(30);
        Path dir = output(end);
        var rules = new SensorRules(props.rules());
        var cp = CollectProperties.defaults();
        var settings = new DbSettings(props);
        for (String key : List.of("tg", "sg", "xj")) {
            if (Files.exists(dir.resolve(key + "-stats-" + end.toLocalDate() + ".tsv.gz"))) continue;
            var conn = settings.all().get(key);
            var mines = props.mines().stream().filter(m -> m.db().equals(key)).toList();
            try (var db = new OracleDb(conn, OracleProperties.defaults())) {
                db.refreshTablesAsync("F0 回放");
                for (int i = 0; i < 120 && !db.tables().loaded(); i++) Thread.sleep(100);
                var src = new OracleSource(db, mines, cp.alarmWindowDays(), rules.gasTypes(mines.stream().map(Mine::code).toList()));
                var rt = src.realtime(null);
                if (rt.now().isBefore(end.plusMinutes(75))) throw new IllegalStateException("末日统计尚未齐备");
                Map<String, Sensor> sensors = new HashMap<>();
                for (var s : rt.sensors()) if (rules.envGas(s.mine(), s.type(), s.address()) != null) sensors.put(s.code(), s);
                if (sensors.isEmpty()) throw new IllegalStateException("无有效气体测点");
                Path cached = dir.resolve(key + "-points.tsv.gz");
                if (Files.exists(cached)) {
                    Map<String, String> old = new HashMap<>();
                    try (var r = reader(cached)) {
                        for (String line; (line = r.readLine()) != null;) {
                            String[] fields = line.split("\\t", -1);
                            old.put(fields[1], fields[0]);
                        }
                    }
                    if (!old.keySet().equals(sensors.keySet()) || old.entrySet().stream()
                            .anyMatch(e -> !e.getValue().equals(sensors.get(e.getKey()).mine())))
                        throw new IllegalStateException("测点已变动，不能混用两批数据");
                }
                write(dir, key + "-points", w -> {
                    for (var s : sensors.values()) row(w, s.mine(), s.code(), rules.envGas(s.mine(), s.type(), s.address()),
                            s.address(), s.alarmMax(), s.unit(), rt.now());
                });
                var book = new AlarmBook();
                book.replaceAll(eventRows(db, mines, start, rt.now()));
                var events = book.events(sensors::get, rules);
                var keys = new SnapshotBuilder(rules, cp).mineLive(rt.sensors(), events, rt.now(), null, Map.of(), Set.of()).keys();
                var closed = SnapshotBuilder.closeOrphans(events, keys, rt.now(), DetectProperties.defaults().calibrateStuck());
                write(dir, key + "-events", w -> {
                    for (var e : closed) {
                        var point = sensors.get(e.sensor());
                        if (point != null && point.mine().equals(e.mine())) row(w, e.sensor(), e.type(), e.start(), e.until(rt.now()));
                    }
                });
                if (Boolean.getBoolean("aqjk.gas.eventsOnly")) continue;
                for (var day = start.minusDays(1); !day.isAfter(end); day = day.plusDays(1)) {
                    var from = day.isBefore(start) ? start.minusHours(8) : day;
                    var to = day.equals(end) ? end.plusHours(1) : day.plusDays(1);
                    if (db.tables().split(Family.SENSOR_STATISTIC, from, to).stream().anyMatch(part -> !part.exists()))
                        throw new IllegalStateException(key + " 统计分表缺失 " + from);
                    write(dir, key + "-stats-" + day.toLocalDate(), w -> {
                        for (var h = from; h.isBefore(to); h = h.plusHours(1)) {
                            for (var r : src.stats(h, h.plusHours(1), true)) {
                                var sensor = sensors.get(r.sensor());
                                if (sensor == null || !sensor.mine().equals(r.mine())) continue;
                                var usable = StatDetector.sane(r) ? StatDetector.usableTime(r.maxTime(), r, rt.now()) : null;
                                row(w, r.sensor(), r.start(), r.end(), r.min(), r.avg(), r.max(), r.maxTime(), usable);
                            }
                            Thread.sleep(180);
                        }
                    });
                }
            }
        }
    }

    /** F 阈值摸底。复用已有采集 SQL，不导出人员、原因和处置。与 F0 原始提取分开写。 */
    @Test
    @EnabledIfSystemProperty(named = "aqjk.anomalies.replay", matches = "true")
    void distributions() throws Exception {
        var props = properties();
        var end = LocalDate.parse(System.getProperty("aqjk.gas.end")).atStartOfDay();
        var start = end.minusDays(30);
        var dir = output(end);
        var rules = new SensorRules(props.rules());
        var settings = new DbSettings(props);
        for (String key : List.of("tg", "sg", "xj")) {
            var mines = props.mines().stream().filter(m -> m.db().equals(key)).toList();
            try (var db = new OracleDb(settings.all().get(key), OracleProperties.defaults())) {
                db.refreshTablesAsync("异常分布");
                for (int i = 0; i < 120 && !db.tables().loaded(); i++) Thread.sleep(100);
                var src = new OracleSource(db, mines, 35, rules.gasTypes(mines.stream().map(Mine::code).toList()));
                var rt = src.realtime(null);
                if (rt.now().isBefore(end)) throw new IllegalStateException("时段尚未结束");
                Map<String, Sensor> sensors = new HashMap<>();
                for (var s : rt.sensors()) sensors.put(s.code(), s);
                var book = new AlarmBook();
                book.replaceAll(src.alarmsFull(start.minusDays(1)).rows());
                var events = book.events(sensors::get, rules);
                write(dir, key + "-distribution", w -> {
                    for (var s : sensors.values()) row(w, "sensor", s.mine(), s.code(), s.type(),
                            rules.kindOf(s.mine(), s.type(), s.address()), s.address(), s.valueTime(), rt.now());
                    for (var e : events) {
                        var point = sensors.get(e.sensor());
                        if (point == null || !point.mine().equals(e.mine()) || e.start().isBefore(start) || !e.start().isBefore(end)) continue;
                        if (Codes.T_BREAK.equals(e.type()) || Codes.T_OVER.equals(e.type()) && e.level() == Codes.Level.ALARM)
                            row(w, "event", e.mine(), e.sensor(), e.type(), e.start(), e.end(), e.low());
                    }
                });
            }
        }
    }

    private static BufferedReader reader(Path file) throws Exception {
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8));
    }

    static final String RAW = "select /*+ INDEX(m (UPDATETIME)) */ m.SENSOR_CODE, m.UPDATETIME, m.STATUS, m.SENSOR_VALUE from %s m"
            + " where m.MINE_CODE in (%s) and substr(m.SENSOR_CODE,17,4) in (%s) and m.UPDATETIME >= ? and m.UPDATETIME < ?";

    private record Sample(String sensor, String time, String status, String value) {}

    /** 郭家河同一时段会散落在前后日表。单独取相邻表，按原始时刻放入本日的 15 分钟段。 */
    private static List<Sample> adjacentGas(OracleDb db, com.xkjt.aqjk.oracle.TableCatalog.Part part,
            Set<String> sensors) {
        var rows = new ArrayList<Sample>();
        if (sensors.stream().noneMatch(code -> code.startsWith(MonitorDays.MINE))) return rows;
        for (var other : MonitorDays.neighbors(db.tables(), part)) {
            var sql = OracleSource.MONITOR_SQL.formatted(other.table().name(), "?");
            db.online("F0 郭家河相邻日表", s -> {
                s.each(sql, rs -> {
                    String code=rs.getString(1);
                    if (code!=null && code.startsWith(MonitorDays.MINE) && sensors.contains(code))
                        rows.add(new Sample(code,rs.getString(2),rs.getString(3),rs.getString(4)));
                },other.from(),other.to(),MonitorDays.MINE);
                return null;
            });
        }
        return rows;
    }

    /** 以已落盘的测点清单为准。前后扩展，供首尾小时的台阶比较及 15 分钟遮挡。保留空值和非零状态，离线筛选时必须断开。 */
    @Test
    @EnabledIfSystemProperty(named = "aqjk.gas.raw", matches = "true")
    void raw() throws Exception {
        var props = properties();
        var settings = new DbSettings(props);
        LocalDateTime end = LocalDate.parse(System.getProperty("aqjk.gas.end")).atStartOfDay();
        LocalDateTime start = end.minusDays(30);
        Path dir = output(end);
        for (String key : List.of("tg", "sg", "xj")) {
            if (!System.getProperty("aqjk.gas.db", key).equals(key)) continue;
            if (!Files.exists(dir.resolve(key + "-stats-" + end.toLocalDate() + ".tsv.gz")))
                throw new IllegalStateException(key + " 请先完成统计提取");
            Map<String, List<String>> points = new TreeMap<>();
            try (var r = reader(dir.resolve(key + "-points.tsv.gz"))) {
                for (String line; (line = r.readLine()) != null;) {
                    String[] p = line.split("\\t", -1);
                    if (props.mines().stream().noneMatch(m -> m.db().equals(key) && m.code().equals(p[0]))
                            || !p[1].startsWith(p[0])) throw new IllegalStateException("测点与矿不匹配");
                    points.computeIfAbsent(p[0], k -> new ArrayList<>()).add(p[1]);
                }
            }
            if (points.isEmpty()) throw new IllegalStateException("测点清单为空");
            try (var db = new OracleDb(settings.all().get(key), OracleProperties.defaults())) {
                db.refreshTablesAsync("F0 原始读数");
                for (int i = 0; i < 120 && !db.tables().loaded(); i++) Thread.sleep(100);
                for (var part : db.tables().split(Family.SENSOR_MONITOR, start.minusHours(7), end.plusMinutes(75))) {
                    if (!part.exists()) throw new IllegalStateException("缺日表 " + part.from());
                    String date = part.from().substring(0, 10);
                    boolean edge = date.equals(start.minusDays(1).toLocalDate().toString()) || date.equals(end.toLocalDate().toString());
                    if (!edge && Boolean.getBoolean("aqjk.gas.edgesOnly")) continue;
                    var sensors = Set.copyOf(points.values().stream().flatMap(List::stream).toList());
                    if (Boolean.getBoolean("aqjk.gas.neighborsOnly")) {
                        if (points.containsKey(MonitorDays.MINE)) write(dir, key+"-neighbors-"+date, w -> {
                            for (var r : adjacentGas(db,part,sensors)) row(w,r.sensor(),r.time(),r.status(),r.value());
                        });
                        continue;
                    }
                    write(dir, key + (edge ? "-edge-" : "-raw-") + date, w -> {
                        var types = new SensorRules(props.rules()).gasTypes(List.copyOf(points.keySet()));
                        var extra = adjacentGas(db,part,sensors);
                        String sql = RAW.formatted(part.table().name(), String.join(",", Collections.nCopies(points.size(), "?")),
                                String.join(",", Collections.nCopies(types.size(), "?")));
                        var stop = DbTime.parse(part.to());
                        for (var t = DbTime.parse(part.from()); t.isBefore(stop); t = t.plusMinutes(15)) {
                            var until = t.plusMinutes(15).isAfter(stop) ? stop : t.plusMinutes(15);
                            List<String> params = new ArrayList<>(points.keySet());
                            params.addAll(types);
                            params.add(DbTime.fmt(t));
                            params.add(DbTime.fmt(until));
                            var rows = db.online("F0 原始读数", s -> s.list(sql, rs -> new Sample(rs.getString(1),
                                    rs.getString(2), rs.getString(3), rs.getString(4)), params.toArray()));
                            if (!extra.isEmpty()) {
                                String a=DbTime.fmt(t), b=DbTime.fmt(until);
                                for (var r : extra) if (r.time().compareTo(a)>=0 && r.time().compareTo(b)<0) rows.add(r);
                            }
                            rows.sort(Comparator.comparing(Sample::sensor).thenComparing(Sample::time));
                            for (var r : rows) if (sensors.contains(r.sensor())) row(w, r.sensor(), r.time(), r.status(), r.value());
                            Thread.sleep(220);
                        }
                    });
                }
            }
        }
    }

    private interface Writer { void run(BufferedWriter w) throws Exception; }

    private static void write(Path dir, String name, Writer job) throws Exception {
        Path target = dir.resolve(name + ".tsv.gz");
        if (Files.exists(target)) return;
        Path tmp = dir.resolve(name + ".partial");
        try (var w = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(tmp)), StandardCharsets.UTF_8))) {
            job.run(w);
        }
        Files.move(tmp, target);
        System.out.printf("F0 %s %d bytes%n", name, Files.size(target));
    }

    private static void row(BufferedWriter out, Object... values) throws Exception {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) out.write('\t');
            if (values[i] == null) continue;
            out.write(values[i] instanceof LocalDateTime t ? DbTime.fmt(t) : values[i].toString().replace('\t', ' ').replace('\n', ' ').replace('\r', ' '));
        }
        out.newLine();
    }
}
