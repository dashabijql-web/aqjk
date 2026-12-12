import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.*;
import java.util.stream.*;

/**
 * A7 对账：首页接口 /api/screen 的数和独立写的核对 SQL 逐项比（计划 A7，做法照第十三轮第 5 题）。
 *
 * <p><b>独立</b>：口径只照 docs/首页接口字段.md 和计划"数据口径"写，不看、不引用后端 screen 包的计算代码；
 * 矿、分类规则抄的是 application.yml 的配置（配置不是计算代码）。只读：三个库用只读账号 AQJK_READ、只读事务。
 *
 * <p><b>夹心法</b>：先取一次接口（snap1），用它的 updateTime（三库合算的"现在"）和各库 health[].dataTime 当"现在"跑 SQL，
 * 再取一次（snap2）。A 档（计数）必须和 snap1 一样；B 档（此刻的状态：在线、进行中、此刻最高值）等于 snap1 或 snap2、
 * 或落在两者之间就算对。差了打印差集（哪边有、哪边没有）。
 *
 * <p><b>平台判的</b>（3.12c，12-12）：平台按实时值、5 分钟统计判出的报警只在后端的本机库 {@code data/aqjk.db} 里，{@code --local=} 给它的路径
 * （核对线上的要先把那份库拷回来；不给就当平台一条没判）。没对上矿上记录的并进计数、进行中、最近结束；另外查一遍"矿上没传"的是不是真没传、
 * "对上了"的矿上那条在不在。
 *
 * <p>用法（在 code/aqjk 目录）：
 * <pre>
 *   java -cp &lt;ojdbc8 的 jar&gt;:&lt;sqlite-jdbc 的 jar&gt; tools/Reconcile.java 账号 [http://localhost:18080] --local=server/data/aqjk.db [--detail] [--gap=180] [--exclude-gas]
 *   java -cp &lt;ojdbc8 的 jar&gt; tools/Reconcile.java --counts 2026-12-04 2026-12-11      不看接口，只数这几天每个矿的报警 / 故障（原始 / 合并后）
 * </pre>
 * {@code --gap}、{@code --exclude-gas} 跟后端配置 aqjk.tally.* 一致（反复报警不到几秒算一次、井下甲烷 / CO 合不合）。
 * 密码从标准输入读一行（不落盘、不打屏）。连内网要直连：命令前加 NO_PROXY='*' no_proxy='*'。
 * 输出最后一行"A 档 x 项不一致、B 档 y 项不一致"；退出码 0 全对、1 有不一致、2 出错。
 */
public class Reconcile {
    // ---------- 配置：抄自 server/src/main/resources/application.yml（aqjk.mines、aqjk.rules） ----------
    record Mine(String code, String name, String db) {}
    static final List<Mine> MINES = List.of(
        new Mine("652201028630", "哈密能源", "xj"), new Mine("652923021494", "天山俄矿", "xj"),
        new Mine("652923021507", "夏阔坦", "xj"), new Mine("654226009814", "赛尔六矿", "xj"),
        new Mine("654226019550", "红山能源", "xj"), new Mine("610301006605", "郭家河", "sg"),
        new Mine("620823009201", "新安", "sg"), new Mine("620823009202", "百贯沟", "sg"),
        new Mine("620823009203", "张双楼", "sg"), new Mine("110201801000", "森泰", "tg"),
        new Mine("141026014453", "玉华", "tg"));
    static final Map<String, String> OWNER = Map.of("xj", "XJLW", "sg", "XKJT", "tg", "MKTG");
    static final Map<String, String> CRED_ROW = Map.of("xj", "新疆联网（新疆库，aqjk 只读）", "sg", "新疆联网（陕甘库，aqjk 只读）", "tg", "托管矿井（aqjk 只读）");
    static final String MD = "/Users/jiangqianli/Documents/xjlw/项目交接-服务器及源码信息.md";
    static final Set<String> METHANE = Set.of("0001", "0011", "0043");
    static final Map<String, Set<String>> METHANE_BY_MINE = Map.of("141026014453", Set.of("0044"));
    static final List<String> PIPE = List.of("管道", "管路", "埋管");
    static final List<String> LOCAL_FAN_WORDS = List.of("局部通风", "局扇", "主扇", "备扇", "主风机", "备风机");
    static final int ONLINE_MIN = 30, OFFLINE_MIN = 10;

    // ---------- 报警口径：docs/首页接口字段.md、计划"数据口径"第 3 条 ----------
    static final Set<String> ALARM = Set.of("001", "002", "003"), FAULT = Set.of("004", "005", "006", "008"), WARN = Set.of("009", "010");
    static final Duration AHEAD = Duration.ofMinutes(5); // 矿上时钟快，开始时间比"现在"晚 5 分钟以内的照算
    static final DateTimeFormatter F = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    static String sensorType(String code) { return code != null && code.length() >= 20 ? code.substring(16, 20) : ""; }
    /** 档：alarm / fault / warn / info / null（标准外）。分站电源 4002 报的 001～003 算故障（用户 12-11 定）。 */
    static String level(String type, String sensor) {
        if (ALARM.contains(type)) return "4002".equals(sensorType(sensor)) ? "fault" : "alarm";
        if (FAULT.contains(type)) return "fault";
        if (WARN.contains(type)) return "warn";
        if ("007".equals(type)) return "info";
        return null;
    }

    static boolean detail, excludeGas;
    static int badA = 0, badB = 0, gapSec = 180;

    public static void main(String[] a) throws Exception {
        if (a.length < 1) { System.err.println("用法见文件头注释"); System.exit(2); }
        String local = null;
        for (String x : a) {
            if (x.startsWith("--local=")) local = x.substring(8);
            if (x.startsWith("--gap=")) gapSec = Integer.parseInt(x.substring(6));
            if (x.equals("--exclude-gas")) excludeGas = true;
        }
        if (a[0].equals("--counts")) { countDays(LocalDate.parse(a[1]), LocalDate.parse(a[2])); return; }
        String user = a[0];
        String base = a.length > 1 && !a[1].startsWith("--") ? a[1] : "http://localhost:18080";
        detail = Arrays.asList(a).contains("--detail");
        String pwd = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
        Http http = new Http(base);
        http.login(user, pwd);
        pwd = null;

        Map<String, Object> s1 = http.screen();
        String nowStr = str(s1.get("updateTime"));
        Map<String, String> dbNow = new HashMap<>();
        for (Object h : list(s1.get("health"))) dbNow.put(str(map(h).get("key")), str(map(h).get("dataTime")));
        System.out.println("接口 updateTime = " + nowStr + "，各库 dataTime = " + dbNow);
        Set<String> scope = new LinkedHashSet<>();
        for (Object m : list(s1.get("mines"))) scope.add(str(map(m).get("code")));
        List<Mine> mines = MINES.stream().filter(m -> scope.contains(m.code())).toList();

        LocalDateTime now = LocalDateTime.parse(nowStr, F);
        Facts facts = new Facts();
        for (String db : List.of("xj", "sg", "tg")) {
            List<Mine> ms = mines.stream().filter(m -> m.db().equals(db)).toList();
            if (ms.isEmpty()) continue;
            String dt = dbNow.get(db);
            if (dt == null) { System.out.println("!! " + db + " 接口里没有 dataTime（库没载入），这个库跳过"); continue; }
            load(db, ms, now, LocalDateTime.parse(dt, F), facts);
        }
        if (local == null) System.out.println("!! 没给 --local，当平台一条报警都没判（后端判出过的话，下面会对不上）");
        else loadLocal(local, scope, facts);
        Map<String, Object> s2 = after(http, facts);

        checkSelf(s1);
        checkLocal(facts, now);
        checkCounts(s1, mines, now, facts);
        checkSensors(s1, s2, mines, facts);
        checkOngoing(s1, s2, mines, facts);
        checkGasNow(s1, s2, mines, facts);
        checkRecent(s1, facts, now);
        System.out.println();
        System.out.println("A 档 " + badA + " 项不一致、B 档 " + badB + " 项不一致");
        System.exit(badA + badB == 0 ? 0 : 1);
    }

    /**
     * 第二次取接口：等到每个库的快照都比查库那一刻新再取（后端 10 秒一轮；马上就取的话，两次多半是同一份旧快照，夹不住——
     * 12-12 11:38 天山俄矿甲烷 0.25 → 0.25、SQL 0.26 就是这样）。最多等 60 秒。
     */
    static Map<String, Object> after(Http http, Facts f) throws Exception {
        for (int i = 0; ; i++) {
            Map<String, Object> s = http.screen();
            List<String> old = new ArrayList<>();
            for (Object o : list(s.get("health"))) {
                String read = f.readAt.get(str(map(o).get("key"))), dt = str(map(o).get("dataTime"));
                if (read != null && (dt == null || dt.compareTo(read) < 0)) old.add(str(map(o).get("key")) + " " + dt);
            }
            if (old.isEmpty()) return s;
            if (i == 30) { System.out.println("!! 等了 60 秒，这几个库的快照还没比查库时新（B 档可能夹不住）：" + old); return s; }
            Thread.sleep(2000);
        }
    }

    // ======================= 取库 =======================
    /** 一条报警。src：MINE 矿上报的（报警表一行）/ REALTIME、STAT 平台判的（本机库 derived_alarm 一行）；times 平台判的一条里越限几次，limit 判定当时的报警值。 */
    record Alarm(String mine, String sensor, String type, String start, String end, String address, Double max, Double min, String src, String uid,
            int times, boolean unreported, String matched, Double limit) {
        String key() { return sensor + "|" + start; }
        String id() { return uid != null ? uid : sensor + "|" + type + "|" + start; }
        boolean platform() { return uid != null; }
        String lv() { return level(type, sensor); }
    }
    record Sensor(String mine, String code, String type, String address, String updValue, Double value, Integer status, String warn, Double alarmMax,
            Double alarmMin) {}
    static class Facts {
        List<Alarm> alarms = new ArrayList<>();      // 开始时间在窗口里的（计数用）
        List<Alarm> open = new ArrayList<>();        // 没结束的（进行中用，不限开始时间）
        List<Alarm> recentCal = new ArrayList<>();   // 近 3 小时开始或结束的标校（此刻最高值排除标校用）
        List<Alarm> ended = new ArrayList<>();       // 近 52 小时结束的（"最近恢复"用）
        List<Alarm> platform = new ArrayList<>();    // 平台判的、没对上矿上记录的（近 60 小时开始的，和没结束的）
        List<Alarm> matched = new ArrayList<>();     // 平台判的、对上了的（同上）
        Map<String, List<Sensor>> sensors = new HashMap<>(); // 矿 -> 有效测点
        Map<String, Boolean> offline = new HashMap<>();
        Map<String, LocalDateTime> dbNow = new HashMap<>();  // 矿 -> 所在库的"现在"
        Map<String, String> readAt = new HashMap<>();        // 库 -> 查完实时表那一刻库的时钟
    }

    static void load(String db, List<Mine> ms, LocalDateTime now, LocalDateTime dbNow, Facts f) throws Exception {
        String o = OWNER.get(db);
        String in = ms.stream().map(m -> "'" + m.code() + "'").collect(Collectors.joining(","));
        // 计数窗口：47 小时前整点（逐小时的前一天）那天的 0 点 → 现在 + 5 分钟。反复报的按自然日合并，所以要从 0 点取起，不然那天接着前面的会被当成新的一次
        LocalDateTime from = now.withMinute(0).withSecond(0).withNano(0).minusHours(47).toLocalDate().atStartOfDay();
        String to = now.plus(AHEAD).format(F);
        Set<Integer> years = new TreeSet<>(List.of(from.getYear(), now.getYear()));
        try (Connection c = connect(db)) {
            for (int y : years) {
                String t = o + ".SENSOR_ALARM_" + y;
                // 报警表不大（一年二三十 MB），STARTTIME 没索引；对账工具一天跑几次，全表扫可以接受
                query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value, min_value from " + t
                        + " where mine_code in (" + in + ") and starttime >= ? and starttime <= ?",
                    r -> f.alarms.add(alarm(r)), from.format(F), to);
                query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value, min_value from " + t
                        + " where mine_code in (" + in + ") and endtime is null", r -> f.open.add(alarm(r)));
                query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value, min_value from " + t
                        + " where mine_code in (" + in + ") and endtime >= ?", r -> f.ended.add(alarm(r)), now.minusHours(52).format(F));
                String cal = dbNow.minusHours(3).format(F);
                query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value, min_value from " + t
                        + " where mine_code in (" + in + ") and exception_type = '007' and (starttime >= ? or endtime >= ?)",
                    r -> f.recentCal.add(alarm(r)), cal, cal);
            }
            query(c, "select mine_code, sensor_code, sensor_type, sensor_address, trim(updatetime_value), sensor_value_num, sensor_status10, trim(warn_status), alarm_max, alarm_min from "
                    + o + ".SENSOR_INFO where is_valid = 'Y' and is_new = 'Y' and mine_code in (" + in + ")",
                r -> f.sensors.computeIfAbsent(r.getString(1), k -> new ArrayList<>()).add(new Sensor(r.getString(1), r.getString(2), r.getString(3),
                    nz(r.getString(4)), r.getString(5), num(r.getString(6)), r.getObject(7) == null ? null : r.getInt(7), r.getString(8), num(r.getString(9)), num(r.getString(10)))));
            query(c, "select to_char(sysdate, 'yyyy-mm-dd hh24:mi:ss') from dual", r -> f.readAt.put(db, r.getString(1)));
            // 矿离线：10 分钟没看到它在动。"在动" = 最后上传（MINE_INFO.LAST_TIME_SERVER）或测点的读数时间有一个是新的——断了再恢复时测点先动、
            // "最后上传"过一阵才跟上（玉华 12-11 00:41、12-12 11:3x 都是这样），只看最后上传会把它多算一阵离线
            Map<String, String> last = new HashMap<>();
            query(c, "select mine_code, trim(last_time_server) from " + o + ".MINE_INFO where mine_code in (" + in + ")", r -> last.merge(r.getString(1), nz(r.getString(2)), (x, y) -> x.compareTo(y) >= 0 ? x : y));
            for (Mine m : ms) {
                String l = Stream.concat(Stream.of(nz(last.get(m.code()))), f.sensors.getOrDefault(m.code(), List.of()).stream().map(x -> nz(x.updValue())))
                        .max(Comparator.naturalOrder()).get();
                f.offline.put(m.code(), l.length() < 19 || LocalDateTime.parse(l.substring(0, 19), F).isBefore(dbNow.minusMinutes(OFFLINE_MIN)));
                f.dbNow.put(m.code(), dbNow);
            }
        }
    }

    static Alarm alarm(ResultSet r) throws SQLException {
        return new Alarm(r.getString(1), r.getString(2), nz(r.getString(3)).trim(), nz(r.getString(4)), r.getString(5) == null || r.getString(5).isBlank() ? null : r.getString(5).trim(), nz(r.getString(6)), num(r.getString(7)), num(r.getString(8)),
                "MINE", null, 1, false, null, null);
    }

    /** 平台判的：后端本机库 derived_alarm（只读打开）。 */
    static void loadLocal(String file, Set<String> scope, Facts f) throws Exception {
        if (!Files.exists(Path.of(file))) throw new FileNotFoundException("没有本机库 " + file);
        long from = System.currentTimeMillis() - 60 * 3600_000L;
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:file:" + Path.of(file).toAbsolutePath() + "?mode=ro");
                PreparedStatement ps = c.prepareStatement("select mine_code, sensor_code, alarm_type, start_time, end_time, address, peak_value, limit_dir,"
                        + " source_kind, event_uid, repeat_count, ycbj_match_state, matched_ycbj_key, threshold_val from derived_alarm where state = 'ACTIVE' or start_ms >= ?")) {
            ps.setLong(1, from);
            try (ResultSet r = ps.executeQuery()) {
                while (r.next()) {
                    if (!scope.contains(r.getString(1))) continue;
                    boolean low = "LOW".equals(r.getString(8));
                    Double peak = num(r.getString(7));
                    String st = r.getString(12);
                    Alarm a = new Alarm(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), nz(r.getString(6)), low ? null : peak,
                            low ? peak : null, "STAT_EXTREME".equals(r.getString(9)) ? "STAT" : "REALTIME", r.getString(10), r.getInt(11),
                            "UNREPORTED".equals(st), r.getString(13), num(r.getString(14)));
                    (st.endsWith("MERGED") ? f.matched : f.platform).add(a);
                }
            }
        }
    }

    /** 同一测点、类型、开始时间有好几行（矿上重传，解析程序新插一行）：留一行，结束了的优先、结束晚的优先；最大最小取几行里最厉害的。 */
    static List<Alarm> uniq(List<Alarm> as) {
        Map<String, Alarm> m = new LinkedHashMap<>();
        for (Alarm a : as) m.merge(a.id(), a, (x, y) -> {
            Alarm w = nz(x.end()).compareTo(nz(y.end())) >= 0 ? x : y;
            return new Alarm(w.mine(), w.sensor(), w.type(), w.start(), w.end(), w.address(), worst(x.max(), y.max(), true), worst(x.min(), y.min(), false), w.src(),
                    w.uid(), w.times(), w.unreported(), w.matched(), w.limit());
        });
        return new ArrayList<>(m.values());
    }
    static Double worst(Double a, Double b, boolean high) {
        if (a == null) return b;
        if (b == null) return a;
        return high ? Math.max(a, b) : Math.min(a, b);
    }

    // ======================= 反复报的算一次（首页接口字段.md"总的规矩"） =======================
    /**
     * 同一测点、同一档，上一条结束到下一条开始不到 gapSec 秒的算一次；按自然日切；没结束的、结束早于开始的只按开始接；标校、预警、（--exclude-gas 时）
     * 井下甲烷 / CO 的报警不合。都先按 (测点, 开始时间) 合：同一时刻的几种类型算一条。开始比现在晚 5 分钟以上的不要，晚 5 分钟以内的当现在。
     */
    static List<List<Alarm>> runs(Collection<Alarm> as, LocalDateTime now) {
        Map<String, TreeMap<String, List<Alarm>>> by = new TreeMap<>(); // 测点|档 → 开始时间 → 那一刻的几条
        for (Alarm a : as) {
            if (a.lv() == null || a.start().length() != 19 || a.start().compareTo(now.plus(AHEAD).format(F)) > 0) continue;
            by.computeIfAbsent(a.sensor() + "|" + a.lv(), k -> new TreeMap<>()).computeIfAbsent(a.start(), k -> new ArrayList<>()).add(a);
        }
        List<List<Alarm>> out = new ArrayList<>();
        for (Map.Entry<String, TreeMap<String, List<Alarm>>> g : by.entrySet()) {
            Alarm one = g.getValue().firstEntry().getValue().get(0);
            boolean merge = gapSec > 0 && ("alarm".equals(one.lv()) || "fault".equals(one.lv())) && !(excludeGas && "alarm".equals(one.lv()) && gasOf(one) != null);
            List<Alarm> cur = null;
            String reach = null, day = null;
            for (Map.Entry<String, List<Alarm>> e : g.getValue().entrySet()) {
                String start = e.getKey(), d = eff(start, now).substring(0, 10);
                boolean join = merge && cur != null && d.equals(day) && LocalDateTime.parse(start, F).isBefore(LocalDateTime.parse(reach, F).plusSeconds(gapSec));
                if (!join) { out.add(cur = new ArrayList<>()); reach = start; day = d; }
                cur.addAll(e.getValue());
                for (Alarm a : e.getValue()) if (a.end() != null && a.end().length() == 19 && a.end().compareTo(reach) > 0) reach = a.end();
            }
        }
        return out;
    }
    /** 归哪天哪小时：比现在晚的当现在 */
    static String eff(String start, LocalDateTime now) { String n = now.format(F); return start.compareTo(n) > 0 ? n : start; }
    /** 这几次里第一条开始时间落在 [lo, hi] 的有几次 */
    static long count(List<List<Alarm>> runs, String lv, LocalDateTime now, String lo, String hi) {
        return runs.stream().filter(r -> lv.equals(r.get(0).lv()) && between(eff(r.get(0).start(), now), lo, hi)).count();
    }
    static String gasOf(Alarm a) {
        String k = kindOf(a.mine(), new Sensor(a.mine(), a.sensor(), sensorType(a.sensor()), a.address(), null, null, null, null, null, null));
        return "ch4".equals(k) || "co".equals(k) ? k : null;
    }

    /** 不看接口，数几天里每个矿每天的报警 / 故障：原始条数 → 合并后的次数（只有矿上报的）。 */
    static void countDays(LocalDate from, LocalDate to) throws Exception {
        Map<String, List<Alarm>> byMine = new HashMap<>();
        for (String db : List.of("xj", "sg", "tg")) {
            List<Mine> ms = MINES.stream().filter(m -> m.db().equals(db)).toList();
            String in = ms.stream().map(m -> "'" + m.code() + "'").collect(Collectors.joining(","));
            try (Connection c = connect(db)) {
                for (int y = from.getYear(); y <= to.getYear(); y++)
                    query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value, min_value from " + OWNER.get(db)
                            + ".SENSOR_ALARM_" + y + " where mine_code in (" + in + ") and starttime >= ? and starttime < ?",
                        r -> { Alarm x = alarm(r); byMine.computeIfAbsent(x.mine(), k -> new ArrayList<>()).add(x); }, from + " 00:00:00", to.plusDays(1) + " 00:00:00");
            }
        }
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            String day = d.toString();
            LocalDateTime end = d.atTime(23, 59, 59);
            StringBuilder b = new StringBuilder(day);
            for (Mine m : MINES) {
                List<Alarm> as = uniq(byMine.getOrDefault(m.code(), List.of()).stream().filter(x -> x.start().startsWith(day)).toList());
                List<List<Alarm>> rs = runs(as, end);
                b.append(String.format(" | %s %d/%d→%d/%d", m.name(), keys(as, x -> "alarm".equals(x.lv())).size(), keys(as, x -> "fault".equals(x.lv())).size(),
                        count(rs, "alarm", end, day, day + " 23:59:59"), count(rs, "fault", end, day, day + " 23:59:59")));
            }
            System.out.println(b);
        }
    }

    // ======================= 比 =======================
    /** JSON 自身闭环：kpi = 各片区相加 = 各矿相加；sensorKinds 全集团 = 各矿相加。 */
    static void checkSelf(Map<String, Object> s) {
        section("A 档 · 接口自身闭环");
        Map<String, Object> kpi = map(s.get("kpi"));
        for (String k : List.of("sensors", "sensorsOnline", "alarmNow", "faultNow", "alarmToday", "faultToday")) {
            Long sumM = sum(list(s.get("mines")), k), sumR = sum(list(s.get("regions")), k);
            eqA("kpi." + k + " = 各矿相加", lng(kpi.get(k)), sumM);
            eqA("kpi." + k + " = 各片区相加", lng(kpi.get(k)), sumR);
        }
        for (Object kind : list(s.get("sensorKinds"))) {
            Map<String, Object> k = map(kind);
            eqA("sensorKinds." + k.get("key") + ".total = 各矿相加", lng(k.get("total")), sum(list(k.get("mines")), "total"));
            eqA("sensorKinds." + k.get("key") + ".online = 各矿相加", lng(k.get("online")), sum(list(k.get("mines")), "online"));
        }
        long ongoingAlarm = 0, ongoingFault = 0;
        for (Object x : list(s.get("alarms"))) {
            Map<String, Object> al = map(x);
            if (!Boolean.TRUE.equals(al.get("ongoing"))) continue;
            String lv = str(al.get("level"));
            if ("alarm".equals(lv) || "warn".equals(lv)) ongoingAlarm++; else if ("fault".equals(lv)) ongoingFault++;
        }
        eqA("alarms[] 进行中报警档 = kpi.alarmNow", lng(kpi.get("alarmNow")), ongoingAlarm);
        eqA("alarms[] 进行中故障档 = kpi.faultNow", lng(kpi.get("faultNow")), ongoingFault);
    }

    /**
     * 平台那层自己对不对：记"矿上没传"的，报警表里确实没有（前后 2 分钟，同一测点的报警档）；记"对上了"的，矿上那条在。
     * 读数超限判的（编号里是 HIGH / LOW），矿上的馈电异常 003 不算：只报着馈电异常的要另报，也不能拿它来对（用户 12-12 定）。
     */
    static void checkLocal(Facts f, LocalDateTime now) {
        section("A 档 · 平台判的（本机库：没对上 " + f.platform.size() + " 条、对上 " + f.matched.size() + " 条）");
        Set<String> ids = Stream.of(f.alarms, f.open, f.ended).flatMap(List::stream).map(Alarm::id).collect(Collectors.toSet());
        for (Alarm p : f.platform) {
            if (!p.unreported() || p.end() == null || LocalDateTime.parse(p.end(), F).isAfter(now.minusMinutes(40))) continue; // 补传的最晚等到对账（30 分钟）才改
            String lo = LocalDateTime.parse(p.start(), F).minusMinutes(2).format(F), hi = LocalDateTime.parse(p.end(), F).plusMinutes(2).format(F);
            List<String> hit = f.alarms.stream().filter(a -> a.sensor().equals(p.sensor()) && "alarm".equals(a.lv()) && !(byValue(p) && "003".equals(a.type())) && between(a.start(), lo, hi)).map(Alarm::id).toList();
            if (!hit.isEmpty()) badA++;
            if (!hit.isEmpty() || detail) System.out.println((hit.isEmpty() ? "   ok  " : "  ✗    ") + p.id() + " 记的是矿上没传" + (hit.isEmpty() ? "" : "，报警表里有 " + hit));
        }
        String from = now.minusHours(40).format(F);
        for (Alarm p : f.matched) {
            if (p.start().compareTo(from) < 0) continue;
            boolean there = p.matched() != null && ids.contains(p.matched()), feed = byValue(p) && p.matched() != null && p.matched().contains("|003|");
            boolean ok = there && !feed;
            if (!ok) badA++;
            if (!ok || detail) System.out.println((ok ? "   ok  " : "  ✗    ") + p.id() + " 对上 " + p.matched() + (ok ? "" : feed ? "，是馈电异常、不该拿来对" : "，报警表里没有这条"));
        }
    }
    /** 平台判的这条是读数到了报警值判的（不是只靠状态位） */
    static boolean byValue(Alarm p) { return p.id().contains("|HIGH|") || p.id().contains("|LOW|"); }

    /** 计数：今日报警 / 故障（合并后的次数、原始条数）、较昨日、逐小时、近 24 小时 CO 超限；平台判的、没对上的并进来。 */
    static void checkCounts(Map<String, Object> s, List<Mine> mines, LocalDateTime now, Facts f) {
        section("A 档 · 计数（现在 = " + now.format(F) + "，反复报的不到 " + gapSec + " 秒算一次）");
        String n = now.format(F), dayStart = now.toLocalDate().atStartOfDay().format(F);
        String yStart = now.toLocalDate().minusDays(1).atStartOfDay().format(F), yEnd = now.minusDays(1).format(F);
        List<Alarm> all = Stream.concat(uniq(f.alarms).stream(), f.platform.stream()).filter(x -> x.start().length() == 19).toList();
        List<List<Alarm>> runs = runs(all, now);
        Map<String, Map<String, Object>> jm = byCode(list(s.get("mines")));
        long yAlarm = 0, rawA = 0, rawF = 0, plat = 0;
        for (Mine m : mines) {
            List<List<Alarm>> rs = runs.stream().filter(r -> r.get(0).mine().equals(m.code())).toList();
            yAlarm += count(rs, "alarm", now, yStart, yEnd);
            Map<String, Object> j = jm.get(m.code());
            eqA(m.name() + " 今日报警", lng(j.get("alarmToday")), count(rs, "alarm", now, dayStart, n), firsts(rs, "alarm", now, dayStart, n));
            eqA(m.name() + " 今日故障", lng(j.get("faultToday")), count(rs, "fault", now, dayStart, n), firsts(rs, "fault", now, dayStart, n));
            // CO 超限只拿超限（001）自己合，不和同一测点的断电、馈电异常接在一起
            List<List<Alarm>> co = runs(all.stream().filter(x -> x.mine().equals(m.code()) && "001".equals(x.type()) && "0004".equals(sensorType(x.sensor()))
                    && "co".equals(gasOf(x))).toList(), now);
            String after = now.minusHours(24).plusSeconds(1).format(F);
            eqA(m.name() + " 近 24 小时 CO 超限", lng(j.get("coAlarm24h")), count(co, "alarm", now, after, n), firsts(co, "alarm", now, after, n));
            Set<String> today = keys(all, x -> x.mine().equals(m.code()) && "alarm".equals(x.lv()) && between(eff(x.start(), now), dayStart, n)
                    && x.start().compareTo(now.plus(AHEAD).format(F)) <= 0);
            rawA += today.size();
            today.removeAll(keys(all, x -> !x.platform() && "alarm".equals(x.lv())));
            plat += today.size();
            rawF += keys(all, x -> x.mine().equals(m.code()) && "fault".equals(x.lv()) && between(eff(x.start(), now), dayStart, n)
                    && x.start().compareTo(now.plus(AHEAD).format(F)) <= 0).size();
        }
        Map<String, Object> kpi = map(s.get("kpi"));
        eqA("kpi.alarmYesterday（昨天 0 点 ～ 现在 − 24 小时）", lng(kpi.get("alarmYesterday")), yAlarm);
        eqA("kpi.alarmTodayRaw（今天报警原始条数）", lng(kpi.get("alarmTodayRaw")), rawA);
        eqA("kpi.faultTodayRaw（今天故障原始条数）", lng(kpi.get("faultTodayRaw")), rawF);
        eqA("kpi.alarmTodayPlatform（其中平台判的）", lng(kpi.get("alarmTodayPlatform")), plat);

        List<Object> tr = list(s.get("trend24h"));
        LocalDateTime cur = now.withMinute(0).withSecond(0).withNano(0);
        for (int i = 0; i < 24 && i < tr.size(); i++) {
            LocalDateTime h = cur.minusHours(23 - i);
            Map<String, Object> j = map(tr.get(i));
            String a0 = h.format(F), a1 = i == 23 ? n : h.plusHours(1).minusSeconds(1).format(F);
            String p0 = h.minusDays(1).format(F), p1 = i == 23 ? now.minusDays(1).format(F) : h.minusDays(1).plusHours(1).minusSeconds(1).format(F);
            String tag = "逐小时 " + str(j.get("hour"));
            for (String[] lv : new String[][]{{"alarm", "alarm", a0, a1}, {"fault", "fault", a0, a1}, {"info", "info", a0, a1}, {"alarmPrev", "alarm", p0, p1}, {"faultPrev", "fault", p0, p1}})
                eqA(tag + " " + lv[0], lng(j.get(lv[0])), count(runs, lv[1], now, lv[2], lv[3]), firsts(runs, lv[1], now, lv[2], lv[3]));
        }
    }
    static Set<String> firsts(List<List<Alarm>> runs, String lv, LocalDateTime now, String lo, String hi) {
        return runs.stream().filter(r -> lv.equals(r.get(0).lv()) && between(eff(r.get(0).start(), now), lo, hi)).map(r -> r.get(0).key() + "×" + r.size())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** 测点：有效测点数、7 类总数（A 档）；在线（B 档，夹心）。 */
    static void checkSensors(Map<String, Object> s1, Map<String, Object> s2, List<Mine> mines, Facts f) {
        section("A 档 · 测点数、7 类总数；B 档 · 在线（夹心）");
        Map<String, Map<String, Object>> j1 = byCode(list(s1.get("mines"))), j2 = byCode(list(s2.get("mines")));
        Map<String, Map<String, Map<String, Object>>> k1 = kinds(s1), k2 = kinds(s2);
        for (Mine m : mines) {
            List<Sensor> ss = distinct(f.sensors.getOrDefault(m.code(), List.of()));
            eqA(m.name() + " 有效测点数", lng(j1.get(m.code()).get("sensors")), (long) ss.size());
            LocalDateTime dn = f.dbNow.get(m.code());
            boolean off = f.offline.getOrDefault(m.code(), false);
            Predicate<Sensor> online = x -> !off && x.updValue() != null && x.updValue().length() >= 19
                    && !LocalDateTime.parse(x.updValue().substring(0, 19), F).isBefore(dn.minusMinutes(ONLINE_MIN))
                    && (x.status() == null || (x.status() & 240) == 0);
            between3(m.name() + " 在线测点数" + (off ? "（离线矿）" : ""), lng(j1.get(m.code()).get("sensorsOnline")), lng(j2.get(m.code()).get("sensorsOnline")), ss.stream().filter(online).count());
            for (String kind : List.of("ch4", "co", "o2", "temp", "fanLocal", "fanMain", "onoff")) {
                List<Sensor> ks = ss.stream().filter(x -> kindOf(m.code(), x).equals(kind)).toList();
                Map<String, Object> a = k1.getOrDefault(kind, Map.of()).get(m.code()), b = k2.getOrDefault(kind, Map.of()).get(m.code());
                if (a == null) continue;
                eqA(m.name() + " " + kind + " 总数", lng(a.get("total")), (long) ks.size());
                between3(m.name() + " " + kind + " 在线", lng(a.get("online")), b == null ? null : lng(b.get("online")), ks.stream().filter(online).count());
            }
        }
    }

    /**
     * 进行中（B 档，首页接口字段.md 的 alarms[] 一节）。矿上报的：这个测点这种类型最新的一条没结束 ∩ 实时表 WARN_STATUS 同类型；平台对上了、按实时值看着没完的
     * （本机库里还 ACTIVE）不看 WARN_STATUS。同一测点 10 分钟内开始的没结束的别的类型并成一件，主报警超限优先、再报警档。平台判的没结束的：同测点矿上正报着
     * 报警档的不另算，矿上只报着故障的合成一件算报警；矿上只报着馈电异常、平台判着读数超限的，是一件、主报警是平台那条、馈电异常做伴生。
     * 有两种要看后端记着的历史、光查库定不了的，给个范围：甲烷 / CO 报着警断了线的（照挂不照挂看断线前那份快照）、矿上报了 24 小时以上而此刻读数正常的
     * （读数正常满 24 小时才退出，从后端启动后算起）。
     */
    static void checkOngoing(Map<String, Object> s1, Map<String, Object> s2, List<Mine> mines, Facts f) {
        section("B 档 · 进行中（夹心）");
        Map<String, Map<String, Object>> j1 = byCode(list(s1.get("mines"))), j2 = byCode(list(s2.get("mines")));
        Map<String, String> newest = new HashMap<>(); // 测点|类型 → 最新一条的开始时间（结束没结束都算）
        for (Alarm a : Stream.of(f.alarms, f.open, f.ended).flatMap(List::stream).toList()) newest.merge(a.sensor() + "|" + a.type(), a.start(), (x, y) -> x.compareTo(y) >= 0 ? x : y);
        Set<String> doneIds = Stream.of(f.alarms, f.ended).flatMap(List::stream).filter(a -> a.end() != null).map(Alarm::id).collect(Collectors.toSet());
        Set<String> confirmed = f.matched.stream().filter(a -> a.end() == null).map(Alarm::matched).collect(Collectors.toSet());
        for (Mine m : mines) {
            if (f.offline.getOrDefault(m.code(), false)) {
                between3(m.name() + " 进行中报警（离线矿）", lng(j1.get(m.code()).get("alarmNow")), lng(j2.get(m.code()).get("alarmNow")), 0);
                continue;
            }
            LocalDateTime dn = f.dbNow.get(m.code());
            Map<String, List<Alarm>> open = uniq(f.open).stream().filter(x -> x.mine().equals(m.code()) && x.start().length() == 19 && !doneIds.contains(x.id())
                    && x.start().equals(newest.get(x.sensor() + "|" + x.type()))).collect(Collectors.groupingBy(Alarm::sensor));
            Map<String, Alarm> plat = f.platform.stream().filter(x -> x.mine().equals(m.code()) && x.end() == null).collect(Collectors.toMap(Alarm::sensor, x -> x, (x, y) -> x));
            long al = 0, fa = 0, alMore = 0, alLess = 0, faMore = 0, faLess = 0;
            List<String> list = new ArrayList<>(), unsure = new ArrayList<>();
            for (Sensor x : distinct(f.sensors.getOrDefault(m.code(), List.of()))) {
                String w = x.warn() == null ? "" : x.warn().trim();
                List<Alarm> mine = open.getOrDefault(x.code(), List.of()).stream().filter(a -> a.lv() != null && !"info".equals(a.lv())).toList();
                Alarm hit = mine.stream().filter(a -> a.type().equals(w)).findFirst().orElse(mine.stream().filter(a -> confirmed.contains(a.id())).findFirst().orElse(null));
                Alarm p = plat.get(x.code());
                String lv = null;
                if (hit != null) {
                    LocalDateTime t0 = LocalDateTime.parse(hit.start(), F);
                    List<Alarm> one = mine.stream().filter(a -> a == hit || confirmed.contains(a.id())
                            || Math.abs(Duration.between(LocalDateTime.parse(a.start(), F), t0).getSeconds()) <= 600).toList();
                    lv = one.stream().filter(a -> "001".equals(a.type())).map(Alarm::lv).findFirst()
                            .orElse("alarm".equals(hit.lv()) ? "alarm" : one.stream().anyMatch(a -> "alarm".equals(a.lv())) ? "alarm" : hit.lv());
                    list.add(hit.id() + (one.size() > 1 ? "（" + one.size() + " 种一件）" : ""));
                }
                boolean broken = (x.status() != null && (x.status() & 240) != 0) || Set.of("004", "005", "006").contains(w);
                boolean gasOpen = mine.stream().anyMatch(a -> "alarm".equals(a.lv()) && gasOf(a) != null);
                if (broken && gasOpen && !"alarm".equals(lv) && p == null) { // 断线照挂
                    unsure.add(x.code() + " 甲烷 / CO 报着警断了线");
                    alMore++;
                    if ("fault".equals(lv)) faLess++;
                } else if (lv != null && p == null && normal(x, dn) && !LocalDateTime.parse(hit.start(), F).isAfter(dn.minusHours(24))) {
                    unsure.add(hit.id() + " 报了 24 小时以上、此刻读数正常");
                    if ("fault".equals(lv)) faLess++; else alLess++;
                }
                if (p != null && !"alarm".equals(lv)) { lv = "alarm"; list.add(p.id()); }
                else if (p != null && byValue(p) && hit != null && "003".equals(hit.type()) && mine.stream().noneMatch(a -> Set.of("001", "002").contains(a.type()))) checkFeed(s1, s2, p);
                if ("alarm".equals(lv) || "warn".equals(lv)) al++; else if ("fault".equals(lv)) fa++;
            }
            range(m.name() + " 进行中报警", lng(j1.get(m.code()).get("alarmNow")), lng(j2.get(m.code()).get("alarmNow")), al - alLess, al + alMore);
            range(m.name() + " 进行中故障", lng(j1.get(m.code()).get("faultNow")), lng(j2.get(m.code()).get("faultNow")), fa - faLess, fa + faMore);
            if (!unsure.isEmpty()) System.out.println("      光查库定不了的（上面给的范围）：" + unsure);
            if (detail && !list.isEmpty()) System.out.println("      SQL 的进行中：" + list);
        }
    }
    /** 矿上只报着馈电异常、平台判着读数超限：接口进行中那一行是平台这条、馈电异常在伴生里（两次取的里有一次对就行） */
    static void checkFeed(Map<String, Object> s1, Map<String, Object> s2, Alarm p) {
        boolean ok = Stream.of(s1, s2).flatMap(s -> list(s.get("alarms")).stream()).map(Reconcile::map)
                .anyMatch(x -> Boolean.TRUE.equals(x.get("ongoing")) && p.id().equals(str(x.get("id"))) && list(x.get("companions")).contains("003"));
        if (!ok) badB++;
        System.out.println((ok ? "   ok  " : "  ✗    ") + p.id() + " 矿上只报着馈电异常：进行中" + (ok ? "以它为主、馈电异常伴生" : "没有以它为主的那一行"));
    }
    /** 此刻读数正常：近 30 分钟有读数，状态位没有超限、断电、标校、故障，有报警值的没到报警值 */
    static boolean normal(Sensor x, LocalDateTime dn) {
        if (x.updValue() == null || x.updValue().length() < 19 || LocalDateTime.parse(x.updValue().substring(0, 19), F).isBefore(dn.minusMinutes(ONLINE_MIN))) return false;
        if (x.status() != null && (x.status() & (1 | 2 | 4 | 240)) != 0) return false;
        return x.value() == null || ((x.alarmMax() == null || x.alarmMax() <= 0 || x.value() < x.alarmMax()) && !lowHit(x, x.value()));
    }
    /** 有下限报警的几类（首页接口字段.md 的 low）：ALARM_MIN > 0、读数到了下限 */
    static final Set<String> LOW = Set.of("0002", "0003", "0006", "0007", "0012", "0049");
    static boolean lowHit(Sensor x, Double v) { return v != null && LOW.contains(nz(x.type())) && x.alarmMin() != null && x.alarmMin() > 0 && v <= x.alarmMin(); }

    /**
     * 此刻甲烷 / CO 最高值（B 档）：井下环境测点（不含管道）、近 30 分钟有数据、状态位不是故障类、不在标校——
     * 标校 = 状态位标校，或没结束的 007 是 2 小时内开始的，或 007 结束不到 2 分钟（读数还没回落）；
     * 但此刻正在超限的（实时表 WARN_STATUS 是 001、报警表有没结束的 001；或平台判着超限的）照算（用户 12-11 定）。负数当 0。离线矿不给。
     */
    static void checkGasNow(Map<String, Object> s1, Map<String, Object> s2, List<Mine> mines, Facts f) {
        section("B 档 · 此刻甲烷 / CO 最高值（夹心）");
        Map<String, Map<String, Object>> j1 = byCode(list(s1.get("mines"))), j2 = byCode(list(s2.get("mines")));
        for (Mine m : mines) {
            LocalDateTime dn = f.dbNow.get(m.code());
            boolean off = f.offline.getOrDefault(m.code(), false);
            Set<String> overNow = f.open.stream().filter(a -> a.mine().equals(m.code()) && "001".equals(a.type())).map(Alarm::sensor).collect(Collectors.toSet());
            Set<String> platOver = Stream.concat(f.platform.stream(), f.matched.stream()).filter(a -> a.mine().equals(m.code()) && a.end() == null && "001".equals(a.type()))
                    .map(Alarm::sensor).collect(Collectors.toSet());
            for (String kind : List.of("ch4", "co")) {
                Double best = null;
                if (!off) for (Sensor x : distinct(f.sensors.getOrDefault(m.code(), List.of()))) {
                    if (!kindOf(m.code(), x).equals(kind) || x.value() == null || x.updValue() == null || x.updValue().length() < 19) continue;
                    if (LocalDateTime.parse(x.updValue().substring(0, 19), F).isBefore(dn.minusMinutes(ONLINE_MIN))) continue;
                    if (x.status() != null && (x.status() & 240) != 0) continue;
                    boolean over = ("001".equals(x.warn() == null ? null : x.warn().trim()) && overNow.contains(x.code())) || platOver.contains(x.code());
                    boolean cal = (x.status() != null && (x.status() & 4) != 0) || f.recentCal.stream().anyMatch(a -> a.sensor().equals(x.code())
                            && (a.end() == null ? !LocalDateTime.parse(a.start(), F).isBefore(dn.minusHours(2)) : !LocalDateTime.parse(a.end(), F).isBefore(dn.minusMinutes(2))));
                    if (cal && !over) continue;
                    double v = Math.max(0, x.value());
                    if (best == null || v > best) best = v;
                }
                String k = kind + "At";
                Double a1 = dbl(map(j1.get(m.code()).get(k)).get("value")), a2 = dbl(map(j2.get(m.code()).get(k)).get("value"));
                boolean ok = Objects.equals(a1, best) || Objects.equals(a2, best)
                        || (a1 != null && a2 != null && best != null && best >= Math.min(a1, a2) - 1e-9 && best <= Math.max(a1, a2) + 1e-9);
                if (!ok) badB++;
                if (!ok || detail) System.out.println((ok ? "   ok  " : "  ✗    ") + m.name() + " " + k + "：接口 " + a1 + " → " + a2 + "，SQL " + best);
            }
        }
    }

    /**
     * 最近结束的前 10 行（A 档，首页接口字段.md"已结束的合成一行行"）：同一时刻开始、都结束了的不同档并给档高的（报警 > 预警 > 故障）做伴生；同一测点同一档反复报的合一行
     * （同今日报警的口径）；里面有一条正在进行的，同类型的前几次归它、别的类型照给一行。主类型 001 优先、再 002、003，行的编号、开始用这种类型最后那条的；
     * 结束 = 这一次里最后结束的，秒数 = 主类型报着的总时长（重叠不重复算）。比：编号、结束、秒数、伴生、几次、第一次开始、来源、读数、报警值、是不是低于下限、从平台哪条接过来。
     */
    static void checkRecent(Map<String, Object> s1, Facts f, LocalDateTime now) {
        section("A 档 · 最近结束的前 10 行");
        Map<String, Set<String>> live = new HashMap<>(); // 测点 → 正在进行的那件事的类型（接口给的；进行中对不对上面 B 档比过）
        Map<String, String> liveId = new HashMap<>();
        for (Object o : list(s1.get("alarms"))) {
            Map<String, Object> x = map(o);
            if (!Boolean.TRUE.equals(x.get("ongoing"))) continue;
            Set<String> t = new HashSet<>(list(x.get("companions")).stream().map(Object::toString).toList());
            t.add(str(x.get("type")));
            String sensor = sensorOf(str(x.get("id")));
            live.put(sensor, t);
            liveId.put(sensor, str(x.get("id")));
        }
        Map<String, Sensor> sensors = new HashMap<>();
        f.sensors.values().forEach(l -> distinct(l).forEach(x -> sensors.put(x.code(), x)));
        Set<String> doneIds = f.ended.stream().map(Alarm::id).collect(Collectors.toSet());
        List<Alarm> all = new ArrayList<>(uniq(Stream.concat(f.ended.stream(), Stream.concat(f.alarms.stream(), f.open.stream()).filter(a -> a.end() == null && !doneIds.contains(a.id()))).toList()));
        all.addAll(f.platform);
        all.removeIf(a -> a.lv() == null || "info".equals(a.lv()) || a.start().length() != 19);
        Map<String, Integer> top = new HashMap<>();
        List<String> rank = List.of("alarm", "warn", "fault");
        for (Alarm a : all) if (a.end() != null) top.merge(a.key(), rank.indexOf(a.lv()), Math::min);
        Map<String, List<Alarm>> absorbed = new HashMap<>();
        List<Alarm> rest = new ArrayList<>();
        for (Alarm a : all) {
            if (a.end() != null && rank.indexOf(a.lv()) > top.get(a.key())) absorbed.computeIfAbsent(a.key(), k -> new ArrayList<>()).add(a);
            else rest.add(a);
        }
        record Row(String id, String end, long sec, String comp, long times, String first, String src, boolean unreported, Double value, Double limit, boolean low, String from) {}
        Map<String, Row> rows = new HashMap<>();
        // 并给超限的断线，超限自己又归了正在报的那一行：断线单独成行
        List<Alarm> back = new ArrayList<>();
        List<List<Alarm>> runs = new ArrayList<>(runs(rest, now));
        for (List<Alarm> run : runs) {
            String sensor = run.get(0).sensor();
            if (run.stream().anyMatch(a -> a.id().equals(liveId.get(sensor))))
                for (Alarm a : run) if (a.end() != null && live.get(sensor).contains(a.type())) back.addAll(Optional.ofNullable(absorbed.remove(a.key())).orElse(List.of()));
        }
        runs.addAll(runs(back, now));
        for (List<Alarm> run : runs) {
            List<Alarm> done = run.stream().filter(a -> a.end() != null).toList();
            String sensor = run.get(0).sensor();
            if (run.stream().anyMatch(a -> a.id().equals(liveId.get(sensor)))) done = done.stream().filter(a -> !live.get(sensor).contains(a.type())).toList();
            if (done.isEmpty()) continue;
            String type = done.stream().map(Alarm::type).min(Comparator.naturalOrder()).get();
            List<Alarm> same = done.stream().filter(a -> a.type().equals(type)).toList();
            Alarm main = same.get(same.size() - 1);
            Set<String> comp = new TreeSet<>();
            Map<String, Integer> times = new HashMap<>();
            String end = "";
            for (Alarm a : done) {
                times.merge(a.start(), a.times(), Math::max);
                List<Alarm> both = new ArrayList<>(absorbed.getOrDefault(a.key(), List.of()));
                both.add(a);
                for (Alarm x : both) { comp.add(x.type()); if (x.end().compareTo(end) > 0) end = x.end(); }
            }
            comp.remove(type);
            long sec = 0;
            LocalDateTime reach = LocalDateTime.MIN;
            for (Alarm a : same) {
                LocalDateTime b = LocalDateTime.parse(a.start(), F), e = LocalDateTime.parse(a.end(), F);
                if (b.isBefore(reach)) b = reach;
                if (e.isAfter(b)) { sec += Duration.between(b, e).getSeconds(); reach = e; }
            }
            Sensor x = sensors.get(sensor);
            boolean low = x != null && low(x, main);
            Double value = null;
            for (Alarm a : done) if ((x != null && low(x, a)) == low) value = worst(value, low ? a.min() : a.max(), !low); // 只比和主报警同一个方向的
            String from = f.matched.stream().filter(p -> main.id().equals(p.matched())).max(Comparator.comparing(Alarm::start)).map(Alarm::id).orElse(null);
            rows.put(main.id(), new Row(main.id(), end, sec, String.join(",", comp),
                    times.values().stream().mapToInt(Integer::intValue).sum(), done.get(0).start(), main.src(), main.unreported(), value,
                    main.platform() ? main.limit() : x == null ? null : low ? x.alarmMin() : x.alarmMax(), low, from));
        }
        int n = 10;
        List<String> ends = rows.values().stream().map(Row::end).sorted(Comparator.reverseOrder()).toList();
        String last = ends.size() >= n ? ends.get(n - 1) : "";
        List<Map<String, Object>> api = list(s1.get("alarms")).stream().map(Reconcile::map).filter(x -> !Boolean.TRUE.equals(x.get("ongoing"))).limit(n).toList();
        for (Map<String, Object> x : api) {
            String id = str(x.get("id"));
            Row r = rows.get(id);
            List<String> diff = new ArrayList<>();
            if (r == null) diff.add("SQL 没有这行");
            else {
                differ(diff, "结束", str(x.get("end")), r.end());
                differ(diff, "秒数", lng(x.get("seconds")), r.sec());
                differ(diff, "伴生", list(x.get("companions")).stream().map(Object::toString).sorted().collect(Collectors.joining(",")), r.comp());
                differ(diff, "几次", lng(x.get("repeatCount")), r.times());
                differ(diff, "第一次", str(x.get("firstStart")), r.first());
                differ(diff, "来源", str(x.get("source")), r.src());
                differ(diff, "小标（矿上没传）", Boolean.TRUE.equals(x.get("unreported")), r.unreported());
                differ(diff, "从平台哪条接过来", str(x.get("mergedFromId")), r.from());
                if (x.get("value") instanceof Number v && sensorType(sensorOf(id)).startsWith("0")) { // 模拟量、接口给了读数的（馈电异常、断线等不给）
                    if (r.value() == null || Math.abs(v.doubleValue() - r.value()) > 1e-6) diff.add("读数 接口 " + v + " SQL " + r.value());
                    differ(diff, "低于下限", Boolean.TRUE.equals(x.get("low")), r.low());
                    differ(diff, "报警值", dbl(x.get("alarmValue")), r.limit());
                }
                if (r.end().compareTo(last) < 0) diff.add("不在最近 " + n + " 行里");
            }
            if (!diff.isEmpty()) badA++;
            if (!diff.isEmpty() || detail) System.out.println((diff.isEmpty() ? "   ok  " : "  ✗    ") + id + " 结束 " + x.get("end") + " ×" + lng(x.get("repeatCount")) + " " + diff);
        }
        if (api.size() < Math.min(n, rows.size())) { badA++; System.out.println("  ✗    接口最近结束只有 " + api.size() + " 行，SQL 有 " + rows.size() + " 行"); }
    }
    static void differ(List<String> out, String what, Object api, Object sql) { if (!Objects.equals(api, sql)) out.add(what + " 接口 " + api + " SQL " + sql); }
    /** 矿上报的超限 / 断电是不是低于下限报的：报警期间最小值到了下限、最大值没到上限 */
    static boolean low(Sensor x, Alarm a) {
        if (a.platform()) return a.min() != null;
        return Set.of("001", "002").contains(a.type()) && lowHit(x, a.min()) && !(x.alarmMax() != null && x.alarmMax() > 0 && a.max() != null && a.max() >= x.alarmMax());
    }
    /** 行的编号里的测点编码：矿上的"测点|类型|开始"，平台的"RT|测点|方向|开始""STAT|测点|…" */
    static String sensorOf(String id) { String[] p = id.split("\\|"); return p[0].equals("RT") || p[0].equals("STAT") ? p[1] : p[0]; }

    // ======================= 分类：抄 aqjk.rules =======================
    static String kindOf(String mine, Sensor x) {
        String t = nz(x.type()), addr = x.address();
        boolean pipe = PIPE.stream().anyMatch(addr::contains);
        if ((METHANE.contains(t) || METHANE_BY_MINE.getOrDefault(mine, Set.of()).contains(t)) && !pipe) return "ch4";
        if ("0004".equals(t) && !pipe) return "co";
        if ("0012".equals(t)) return "o2";
        if ("0003".equals(t) && !addr.contains("电机")) return "temp";
        if ("1001".equals(t)) return "fanLocal";
        if ("1004".equals(t) && LOCAL_FAN_WORDS.stream().anyMatch(addr::contains) && !addr.contains("压风机")) return "fanLocal";
        if ("1010".equals(t)) return "fanMain";
        if ("1004".equals(t) && Stream.of("馈电", "风筒", "调试").noneMatch(addr::contains)) return "onoff";
        return "";
    }
    /** 同一测点编码在实时表里可能有几行（报警值改过等），按编码只留一行。 */
    static List<Sensor> distinct(List<Sensor> ss) {
        Map<String, Sensor> m = new LinkedHashMap<>();
        for (Sensor x : ss) m.merge(x.code(), x, (a, b) -> nz(a.updValue()).compareTo(nz(b.updValue())) >= 0 ? a : b);
        return new ArrayList<>(m.values());
    }

    // ======================= 比较、打印 =======================
    static void section(String t) { System.out.println(); System.out.println("== " + t); }
    static void eqA(String what, Long api, Long sql) { eqA(what, api, sql, null); }
    static void eqA(String what, Long api, Long sql, Set<String> sqlKeys) {
        boolean ok = Objects.equals(api, sql);
        if (!ok) badA++;
        if (!ok || detail) System.out.println((ok ? "   ok  " : "  ✗    ") + what + "：接口 " + api + "，SQL " + sql);
        if (!ok && sqlKeys != null && detail) {
            List<String> ks = new ArrayList<>(sqlKeys); Collections.sort(ks);
            System.out.println("        SQL 数到的（测点|第一条开始×几条）：" + ks);
        }
    }
    /** B 档：SQL 等于前后两次接口之一，或落在两者之间。 */
    static void between3(String what, Long a1, Long a2, long sql) {
        boolean ok = a1 != null && a2 != null && sql >= Math.min(a1, a2) && sql <= Math.max(a1, a2);
        if (!ok) badB++;
        if (!ok || detail) System.out.println((ok ? "   ok  " : "  ✗    ") + what + "：接口 " + a1 + " → " + a2 + "，SQL " + sql);
    }
    /** 同上，SQL 这边是个范围（有的光查库定不了）。 */
    static void range(String what, Long a1, Long a2, long lo, long hi) {
        boolean ok = a1 != null && a2 != null && hi >= Math.min(a1, a2) && lo <= Math.max(a1, a2);
        if (!ok) badB++;
        if (!ok || detail) System.out.println((ok ? "   ok  " : "  ✗    ") + what + "：接口 " + a1 + " → " + a2 + "，SQL " + (lo == hi ? lo : lo + "～" + hi));
    }
    static Set<String> keys(List<Alarm> as, Predicate<Alarm> p) { return as.stream().filter(p).map(Alarm::key).collect(Collectors.toCollection(TreeSet::new)); }
    static boolean between(String t, String lo, String hi) { return t.compareTo(lo) >= 0 && t.compareTo(hi) <= 0; }
    static Map<String, Map<String, Object>> byCode(List<Object> ms) { Map<String, Map<String, Object>> r = new HashMap<>(); for (Object m : ms) r.put(str(map(m).get("code")), map(m)); return r; }
    static Map<String, Map<String, Map<String, Object>>> kinds(Map<String, Object> s) {
        Map<String, Map<String, Map<String, Object>>> r = new HashMap<>();
        for (Object k : list(s.get("sensorKinds"))) r.put(str(map(k).get("key")), byCode(list(map(k).get("mines"))));
        return r;
    }
    static Long sum(List<Object> xs, String k) {
        Long t = null;
        for (Object x : xs) { Long v = lng(map(x).get(k)); if (v != null) t = (t == null ? 0 : t) + v; }
        return t;
    }

    // ======================= 库 =======================
    interface Row { void accept(ResultSet r) throws SQLException; }
    static Connection connect(String db) throws Exception {
        String[] c = null;
        for (String line : Files.readAllLines(Path.of(MD))) {
            if (line.startsWith("| " + CRED_ROW.get(db) + " |")) {
                String[] cells = line.trim().replaceAll("^\\||\\|$", "").split("\\|");
                c = new String[cells.length];
                for (int i = 0; i < cells.length; i++) c[i] = cells[i].trim().replace("`", "");
            }
        }
        if (c == null) throw new IllegalStateException("交接 md 里找不到 " + CRED_ROW.get(db));
        DriverManager.setLoginTimeout(15);
        Connection conn = DriverManager.getConnection(c[1], c[3], c[4]);
        conn.setReadOnly(true);
        conn.setAutoCommit(false);
        try (Statement s = conn.createStatement()) { s.execute("SET TRANSACTION READ ONLY"); }
        return conn;
    }
    static void query(Connection c, String sql, Row row, String... binds) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setQueryTimeout(120);
            ps.setFetchSize(2000);
            for (int i = 0; i < binds.length; i++) ps.setString(i + 1, binds[i]);
            try (ResultSet r = ps.executeQuery()) { while (r.next()) row.accept(r); }
        }
    }

    // ======================= 接口 =======================
    static class Http {
        final String base;
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient c;
        Http(String base) {
            this.base = base.replaceAll("/$", "");
            this.c = HttpClient.newBuilder().cookieHandler(cookies).proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(10)).build();
        }
        String xsrf() {
            return cookies.getCookieStore().getCookies().stream().filter(k -> k.getName().equals("XSRF-TOKEN")).map(HttpCookie::getValue).findFirst().orElse("");
        }
        void login(String user, String pwd) throws Exception {
            c.send(HttpRequest.newBuilder(URI.create(base + "/api/auth/me")).GET().build(), HttpResponse.BodyHandlers.discarding());
            String body = "username=" + URLEncoder.encode(user, StandardCharsets.UTF_8) + "&password=" + URLEncoder.encode(pwd, StandardCharsets.UTF_8);
            HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create(base + "/api/auth/login"))
                    .header("Content-Type", "application/x-www-form-urlencoded").header("X-XSRF-TOKEN", xsrf())
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) { System.err.println("登录失败：HTTP " + r.statusCode() + " " + r.body()); System.exit(2); }
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> screen() throws Exception {
            HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create(base + "/api/screen")).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) { System.err.println("取 /api/screen 失败：HTTP " + r.statusCode() + " " + r.body()); System.exit(2); }
            return (Map<String, Object>) new Json(r.body()).value();
        }
    }

    // ======================= 小 JSON 解析（不引第三方包） =======================
    static class Json {
        final String s; int i;
        Json(String s) { this.s = s; }
        Object value() {
            ws();
            char ch = s.charAt(i);
            if (ch == '{') { i++; Map<String, Object> m = new LinkedHashMap<>(); ws(); if (s.charAt(i) == '}') { i++; return m; }
                while (true) { ws(); String k = string(); ws(); i++; m.put(k, value()); ws(); if (s.charAt(i++) == '}') return m; } }
            if (ch == '[') { i++; List<Object> l = new ArrayList<>(); ws(); if (s.charAt(i) == ']') { i++; return l; }
                while (true) { l.add(value()); ws(); if (s.charAt(i++) == ']') return l; } }
            if (ch == '"') return string();
            if (s.startsWith("null", i)) { i += 4; return null; }
            if (s.startsWith("true", i)) { i += 4; return true; }
            if (s.startsWith("false", i)) { i += 5; return false; }
            int j = i; while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            return Double.parseDouble(s.substring(j, i));
        }
        String string() {
            StringBuilder b = new StringBuilder(); i++;
            while (true) {
                char ch = s.charAt(i++);
                if (ch == '"') return b.toString();
                if (ch == '\\') {
                    char e = s.charAt(i++);
                    switch (e) { case 'n' -> b.append('\n'); case 't' -> b.append('\t'); case 'r' -> b.append('\r'); case 'b' -> b.append('\b'); case 'f' -> b.append('\f');
                        case 'u' -> { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; } default -> b.append(e); }
                } else b.append(ch);
            }
        }
        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
    }
    @SuppressWarnings("unchecked") static Map<String, Object> map(Object o) { return o == null ? Map.of() : (Map<String, Object>) o; }
    @SuppressWarnings("unchecked") static List<Object> list(Object o) { return o == null ? List.of() : (List<Object>) o; }
    static String str(Object o) { return o == null ? null : o.toString(); }
    static Long lng(Object o) { return o == null ? null : Math.round(((Number) o).doubleValue()); }
    static Double dbl(Object o) { return o == null ? null : ((Number) o).doubleValue(); }
    static String nz(String s) { return s == null ? "" : s; }
    static Double num(String s) { try { return s == null ? null : Double.valueOf(s.trim()); } catch (NumberFormatException e) { return null; } }
}
