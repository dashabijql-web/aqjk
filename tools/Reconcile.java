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
 * <p>用法（在 code/aqjk 目录）：
 * <pre>
 *   java -cp ~/.m2/repository/com/oracle/database/jdbc/ojdbc8/19.33.0.0/ojdbc8-19.33.0.0.jar tools/Reconcile.java 账号 [http://localhost:18080] [--detail]
 * </pre>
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

    static boolean detail;
    static int badA = 0, badB = 0;

    public static void main(String[] a) throws Exception {
        if (a.length < 1) { System.err.println("用法见文件头注释"); System.exit(2); }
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
        Map<String, Object> s2 = http.screen();

        checkSelf(s1);
        checkCounts(s1, mines, now, facts);
        checkSensors(s1, s2, mines, facts);
        checkOngoing(s1, s2, mines, facts);
        checkGasNow(s1, s2, mines, facts);
        checkRecent(s1, s2, facts);
        System.out.println();
        System.out.println("A 档 " + badA + " 项不一致、B 档 " + badB + " 项不一致");
        System.exit(badA + badB == 0 ? 0 : 1);
    }

    // ======================= 取库 =======================
    record Alarm(String mine, String sensor, String type, String start, String end, String address, Double max) {
        String key() { return sensor + "|" + start; }
    }
    record Sensor(String mine, String code, String type, String address, String updValue, Double value, Integer status, String warn, Double alarmMax) {}
    static class Facts {
        List<Alarm> alarms = new ArrayList<>();      // 开始时间在窗口里的（计数用）
        List<Alarm> open = new ArrayList<>();        // 没结束的（进行中用，不限开始时间）
        List<Alarm> recentCal = new ArrayList<>();   // 近 3 小时开始或结束的标校（此刻最高值排除标校用）
        List<Alarm> ended = new ArrayList<>();       // 近 52 小时结束的（"最近恢复"用）
        Map<String, List<Sensor>> sensors = new HashMap<>(); // 矿 -> 有效测点
        Map<String, Boolean> offline = new HashMap<>();
        Map<String, LocalDateTime> dbNow = new HashMap<>();  // 矿 -> 所在库的"现在"
    }

    static void load(String db, List<Mine> ms, LocalDateTime now, LocalDateTime dbNow, Facts f) throws Exception {
        String o = OWNER.get(db);
        String in = ms.stream().map(m -> "'" + m.code() + "'").collect(Collectors.joining(","));
        // 计数窗口：昨天 0 点（较昨日）和 47 小时前整点（逐小时的前一天）里早的那个 → 现在 + 5 分钟
        LocalDateTime hour = now.withMinute(0).withSecond(0).withNano(0);
        LocalDateTime from = min(now.toLocalDate().minusDays(1).atStartOfDay(), hour.minusHours(47));
        String to = now.plus(AHEAD).format(F);
        Set<Integer> years = new TreeSet<>(List.of(from.getYear(), now.getYear()));
        try (Connection c = connect(db)) {
            for (int y : years) {
                String t = o + ".SENSOR_ALARM_" + y;
                // 报警表不大（一年二三十 MB），STARTTIME 没索引；对账工具一天跑几次，全表扫可以接受
                query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value from " + t
                        + " where mine_code in (" + in + ") and starttime >= ? and starttime <= ?",
                    r -> f.alarms.add(alarm(r)), from.format(F), to);
                query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value from " + t
                        + " where mine_code in (" + in + ") and endtime is null", r -> f.open.add(alarm(r)));
                query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value from " + t
                        + " where mine_code in (" + in + ") and endtime >= ?", r -> f.ended.add(alarm(r)), now.minusHours(52).format(F));
                String cal = dbNow.minusHours(3).format(F);
                query(c, "select mine_code, sensor_code, exception_type, trim(starttime), trim(endtime), sensor_address, max_value from " + t
                        + " where mine_code in (" + in + ") and exception_type = '007' and (starttime >= ? or endtime >= ?)",
                    r -> f.recentCal.add(alarm(r)), cal, cal);
            }
            query(c, "select mine_code, sensor_code, sensor_type, sensor_address, trim(updatetime_value), sensor_value_num, sensor_status10, trim(warn_status), alarm_max from "
                    + o + ".SENSOR_INFO where is_valid = 'Y' and is_new = 'Y' and mine_code in (" + in + ")",
                r -> f.sensors.computeIfAbsent(r.getString(1), k -> new ArrayList<>()).add(new Sensor(r.getString(1), r.getString(2), r.getString(3),
                    nz(r.getString(4)), r.getString(5), num(r.getString(6)), r.getObject(7) == null ? null : r.getInt(7), r.getString(8), num(r.getString(9)))));
            // 矿离线：服务器多久没收到这个矿的文件（MINE_INFO.LAST_TIME_SERVER，按库的时钟）
            Map<String, String> last = new HashMap<>();
            query(c, "select mine_code, trim(last_time_server) from " + o + ".MINE_INFO where mine_code in (" + in + ")", r -> last.merge(r.getString(1), nz(r.getString(2)), (x, y) -> x.compareTo(y) >= 0 ? x : y));
            for (Mine m : ms) {
                String l = last.get(m.code());
                f.offline.put(m.code(), l == null || l.length() < 19 || LocalDateTime.parse(l.substring(0, 19), F).isBefore(dbNow.minusMinutes(OFFLINE_MIN)));
                f.dbNow.put(m.code(), dbNow);
            }
        }
    }

    static Alarm alarm(ResultSet r) throws SQLException {
        return new Alarm(r.getString(1), r.getString(2), nz(r.getString(3)).trim(), nz(r.getString(4)), r.getString(5) == null || r.getString(5).isBlank() ? null : r.getString(5).trim(), nz(r.getString(6)), num(r.getString(7)));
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

    /** 计数：今日报警 / 故障、较昨日、逐小时、近 24 小时 CO 超限。按 (测点, 开始时间) 去重。 */
    static void checkCounts(Map<String, Object> s, List<Mine> mines, LocalDateTime now, Facts f) {
        section("A 档 · 计数（现在 = " + now.format(F) + "）");
        String dayStart = now.toLocalDate().atStartOfDay().format(F), ahead = now.plus(AHEAD).format(F);
        String yStart = now.toLocalDate().minusDays(1).atStartOfDay().format(F), yEnd = now.minusDays(1).format(F);
        Map<String, Map<String, Object>> jm = byCode(list(s.get("mines")));
        long yAlarm = 0;
        for (Mine m : mines) {
            List<Alarm> mine = f.alarms.stream().filter(x -> x.mine().equals(m.code()) && x.start().length() == 19).toList();
            Set<String> at = keys(mine, x -> "alarm".equals(level(x.type(), x.sensor())) && between(x.start(), dayStart, ahead));
            Set<String> ft = keys(mine, x -> "fault".equals(level(x.type(), x.sensor())) && between(x.start(), dayStart, ahead));
            yAlarm += keys(mine, x -> "alarm".equals(level(x.type(), x.sensor())) && between(x.start(), yStart, yEnd)).size();
            Map<String, Object> j = jm.get(m.code());
            eqA(m.name() + " 今日报警", lng(j.get("alarmToday")), (long) at.size(), at, mine);
            eqA(m.name() + " 今日故障", lng(j.get("faultToday")), (long) ft.size(), ft, mine);
            Set<String> co = keys(mine, x -> "001".equals(x.type()) && "0004".equals(sensorType(x.sensor())) && PIPE.stream().noneMatch(x.address()::contains)
                    && between(x.start(), now.minusHours(24).format(F), ahead));
            eqA(m.name() + " 近 24 小时 CO 超限", lng(j.get("coAlarm24h")), (long) co.size(), co, mine);
        }
        eqA("kpi.alarmYesterday（昨天 0 点 ～ 现在 − 24 小时）", lng(map(s.get("kpi")).get("alarmYesterday")), yAlarm);

        List<Object> tr = list(s.get("trend24h"));
        LocalDateTime cur = now.withMinute(0).withSecond(0).withNano(0);
        List<Alarm> all = f.alarms.stream().filter(x -> x.start().length() == 19).toList();
        for (int i = 0; i < 24 && i < tr.size(); i++) {
            LocalDateTime h = cur.minusHours(23 - i);
            Map<String, Object> j = map(tr.get(i));
            String a0 = h.format(F), a1 = i == 23 ? ahead : h.plusHours(1).minusSeconds(1).format(F);
            String p0 = h.minusDays(1).format(F), p1 = i == 23 ? now.minusDays(1).format(F) : h.minusDays(1).plusHours(1).minusSeconds(1).format(F);
            String tag = "逐小时 " + str(j.get("hour"));
            for (String[] lv : new String[][]{{"alarm", "alarm", a0, a1}, {"fault", "fault", a0, a1}, {"info", "info", a0, a1}, {"alarmPrev", "alarm", p0, p1}, {"faultPrev", "fault", p0, p1}}) {
                Set<String> k = keys(all, x -> lv[1].equals(level(x.type(), x.sensor())) && between(x.start(), lv[2], lv[3]));
                eqA(tag + " " + lv[0], lng(j.get(lv[0])), (long) k.size(), k, all);
            }
        }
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

    /** 进行中（B 档）：报警表没结束 ∩ 实时表 WARN_STATUS 同类型 ∩ 测点有效 ∩ 矿在线；同一测点 10 分钟内开始的没结束的别的类型并成一件；按主报警的档数。 */
    static void checkOngoing(Map<String, Object> s1, Map<String, Object> s2, List<Mine> mines, Facts f) {
        section("B 档 · 进行中（夹心）");
        Map<String, Map<String, Object>> j1 = byCode(list(s1.get("mines"))), j2 = byCode(list(s2.get("mines")));
        for (Mine m : mines) {
            if (f.offline.getOrDefault(m.code(), false)) { between3(m.name() + " 进行中报警（离线矿）", lng(j1.get(m.code()).get("alarmNow")), lng(j2.get(m.code()).get("alarmNow")), 0); continue; }
            Map<String, List<Alarm>> open = f.open.stream().filter(x -> x.mine().equals(m.code()) && x.start().length() == 19)
                    .collect(Collectors.groupingBy(Alarm::sensor));
            long al = 0, fa = 0;
            List<String> list = new ArrayList<>();
            for (Sensor x : distinct(f.sensors.getOrDefault(m.code(), List.of()))) {
                String w = x.warn() == null ? null : x.warn().trim();
                String lv = w == null ? null : level(w, x.code());
                if (lv == null || "info".equals(lv)) continue;
                List<Alarm> mine = open.getOrDefault(x.code(), List.of());
                Optional<Alarm> hit = mine.stream().filter(a -> a.type().equals(w)).max(Comparator.comparing(Alarm::start));
                if (hit.isEmpty()) continue;
                // 一件事的主报警：同一测点 10 分钟内开始的没结束的里有超限就是超限（档跟主报警）
                LocalDateTime t0 = LocalDateTime.parse(hit.get().start(), F);
                boolean over = mine.stream().anyMatch(a -> "001".equals(a.type()) && Math.abs(Duration.between(LocalDateTime.parse(a.start(), F), t0).toMinutes()) <= 10);
                String mainLv = over ? level("001", x.code()) : lv;
                if ("alarm".equals(mainLv) || "warn".equals(mainLv)) al++; else if ("fault".equals(mainLv)) fa++;
                list.add(x.code() + "|" + w + "|" + hit.get().start());
            }
            between3(m.name() + " 进行中报警", lng(j1.get(m.code()).get("alarmNow")), lng(j2.get(m.code()).get("alarmNow")), al);
            between3(m.name() + " 进行中故障", lng(j1.get(m.code()).get("faultNow")), lng(j2.get(m.code()).get("faultNow")), fa);
            if (detail && !list.isEmpty()) System.out.println("      SQL 的进行中：" + list);
        }
    }

    /**
     * 此刻甲烷 / CO 最高值（B 档）：井下环境测点（不含管道）、近 30 分钟有数据、状态位不是故障类、不在标校——
     * 标校 = 状态位标校，或没结束的 007 是 2 小时内开始的，或 007 结束不到 2 分钟（读数还没回落）；
     * 但此刻正在超限的（实时表 WARN_STATUS 是 001、报警表有没结束的 001）照算（用户 12-11 定）。负数当 0。离线矿不给。
     */
    static void checkGasNow(Map<String, Object> s1, Map<String, Object> s2, List<Mine> mines, Facts f) {
        section("B 档 · 此刻甲烷 / CO 最高值（夹心）");
        Map<String, Map<String, Object>> j1 = byCode(list(s1.get("mines"))), j2 = byCode(list(s2.get("mines")));
        for (Mine m : mines) {
            LocalDateTime dn = f.dbNow.get(m.code());
            boolean off = f.offline.getOrDefault(m.code(), false);
            Set<String> overNow = f.open.stream().filter(a -> a.mine().equals(m.code()) && "001".equals(a.type())).map(Alarm::sensor).collect(Collectors.toSet());
            for (String kind : List.of("ch4", "co")) {
                Double best = null;
                if (!off) for (Sensor x : distinct(f.sensors.getOrDefault(m.code(), List.of()))) {
                    if (!kindOf(m.code(), x).equals(kind) || x.value() == null || x.updValue() == null || x.updValue().length() < 19) continue;
                    if (LocalDateTime.parse(x.updValue().substring(0, 19), F).isBefore(dn.minusMinutes(ONLINE_MIN))) continue;
                    if (x.status() != null && (x.status() & 240) != 0) continue;
                    boolean over = "001".equals(x.warn() == null ? null : x.warn().trim()) && overNow.contains(x.code());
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

    /** 最近结束的前 5 条（A 档）：按结束时间新的在前；同一测点同一开始时间的几条合成一条、超限为主；标校不算。比编号、结束时间、持续秒数、伴生类型。 */
    static void checkRecent(Map<String, Object> s1, Map<String, Object> s2, Facts f) {
        section("A 档 · 最近结束的前 5 条");
        Map<String, List<Alarm>> grp = new LinkedHashMap<>();
        for (Alarm a : f.ended) {
            String lv = level(a.type(), a.sensor());
            if (lv == null || "info".equals(lv) || a.start().length() != 19 || a.end().length() != 19) continue;
            grp.computeIfAbsent(a.key(), k -> new ArrayList<>()).add(a);
        }
        List<String[]> rows = new ArrayList<>(); // id, end, seconds, companions
        for (List<Alarm> g : grp.values()) {
            Alarm main = g.stream().filter(a -> "001".equals(a.type())).findFirst().orElse(g.get(0));
            String comp = g.stream().filter(a -> a != main).map(Alarm::type).distinct().sorted().collect(Collectors.joining(","));
            long sec = Duration.between(LocalDateTime.parse(main.start(), F), LocalDateTime.parse(main.end(), F)).getSeconds();
            rows.add(new String[]{main.sensor() + "|" + main.type() + "|" + main.start(), main.end(), String.valueOf(sec), comp});
        }
        rows.sort(Comparator.comparing((String[] r) -> r[1]).reversed());
        List<Map<String, Object>> api = list(s1.get("alarms")).stream().map(Reconcile::map).filter(x -> !Boolean.TRUE.equals(x.get("ongoing"))).limit(5).toList();
        Map<String, String[]> byId = new HashMap<>();
        for (String[] r : rows) byId.put(r[0], r);
        String fifth = rows.size() >= 5 ? rows.get(4)[1] : "";
        for (Map<String, Object> x : api) {
            String id = str(x.get("id"));
            String[] r = byId.get(id);
            String comp = list(x.get("companions")).stream().map(Object::toString).sorted().collect(Collectors.joining(","));
            boolean ok = r != null && r[1].equals(str(x.get("end"))) && r[2].equals(String.valueOf(lng(x.get("seconds")))) && r[3].equals(comp)
                    && r[1].compareTo(fifth) >= 0;
            if (!ok) badA++;
            if (!ok || detail) System.out.println((ok ? "   ok  " : "  ✗    ") + id + "：接口 结束 " + x.get("end") + " 持续 " + lng(x.get("seconds")) + " 伴生[" + comp + "]，SQL "
                    + (r == null ? "没有这条" : "结束 " + r[1] + " 持续 " + r[2] + " 伴生[" + r[3] + "]" + (r[1].compareTo(fifth) < 0 ? "（不在前 5）" : "")));
        }
        if (api.size() < Math.min(5, rows.size())) { badA++; System.out.println("  ✗    接口最近结束只有 " + api.size() + " 条，SQL 有 " + rows.size() + " 条"); }
    }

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
    static void eqA(String what, Long api, Long sql) { eqA(what, api, sql, null, null); }
    static void eqA(String what, Long api, Long sql, Set<String> sqlKeys, List<Alarm> rows) {
        boolean ok = Objects.equals(api, sql);
        if (!ok) badA++;
        if (!ok || detail) System.out.println((ok ? "   ok  " : "  ✗    ") + what + "：接口 " + api + "，SQL " + sql);
        if (!ok && sqlKeys != null && detail) {
            List<String> ks = new ArrayList<>(sqlKeys); Collections.sort(ks);
            System.out.println("        SQL 数到的（测点|开始）：" + ks);
        }
    }
    /** B 档：SQL 等于前后两次接口之一，或落在两者之间。 */
    static void between3(String what, Long a1, Long a2, long sql) {
        boolean ok = a1 != null && a2 != null && sql >= Math.min(a1, a2) && sql <= Math.max(a1, a2);
        if (!ok) badB++;
        if (!ok || detail) System.out.println((ok ? "   ok  " : "  ✗    ") + what + "：接口 " + a1 + " → " + a2 + "，SQL " + sql);
    }
    static Set<String> keys(List<Alarm> as, Predicate<Alarm> p) { return as.stream().filter(p).map(Alarm::key).collect(Collectors.toCollection(TreeSet::new)); }
    static boolean between(String t, String lo, String hi) { return t.compareTo(lo) >= 0 && t.compareTo(hi) <= 0; }
    static LocalDateTime min(LocalDateTime a, LocalDateTime b) { return a.isBefore(b) ? a : b; }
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
