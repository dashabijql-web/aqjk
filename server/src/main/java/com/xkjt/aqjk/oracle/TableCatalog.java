package com.xkjt.aqjk.oracle;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一个库的表名单（白名单）。启动时、每天 00:01 / 00:05 / 00:15、遇到 ORA-00942 时从 ALL_TABLES 重新查（见 {@link OracleDb}）：
 * 只查表的主人（解析程序的账号）名下的；用只读账号登录时，ALL_TABLES 里只有授了权的表。
 *
 * <p>分表规则（12-10 只读查过三个库）：原始数据 {@code SENSOR_MONITOR_年月日}、分站 {@code STATION_MONITOR_年月日} 一天一张，
 * 5 分钟统计 {@code SENSOR_STATISTIC_年月} 一月一张，报警 {@code SENSOR_ALARM_年} 一年一张；不带后缀的同名表是空的，不用。
 * 解析程序会<b>提前建好</b>表（日表建到当年 12-31，年表建到 2030），所以"表在"不等于"有数据"；
 * 名单里还有 {@code SENSOR_MONITOR_20220229} 这种不存在的日期，按日期严格校验去掉。
 *
 * <p>跨天 / 月 / 年的查询用 {@link #split} 拆成每张表一段，各查各的、在 Java 里合并，<b>不拼 UNION ALL</b>。
 */
public final class TableCatalog {

    /** 分表的种类。 */
    public enum Family {
        SENSOR_MONITOR(Period.DAY),
        STATION_MONITOR(Period.DAY),
        SENSOR_STATISTIC(Period.MONTH),
        SENSOR_ALARM(Period.YEAR);

        final Period period;

        Family(Period period) {
            this.period = period;
        }
    }

    enum Period {
        DAY(DateTimeFormatter.ofPattern("uuuuMMdd").withResolverStyle(ResolverStyle.STRICT)),
        MONTH(DateTimeFormatter.ofPattern("uuuuMM").withResolverStyle(ResolverStyle.STRICT)),
        YEAR(DateTimeFormatter.ofPattern("uuuu").withResolverStyle(ResolverStyle.STRICT));

        final DateTimeFormatter fmt;

        Period(DateTimeFormatter fmt) {
            this.fmt = fmt;
        }

        LocalDateTime start(LocalDateTime t) {
            return switch (this) {
                case DAY -> t.toLocalDate().atStartOfDay();
                case MONTH -> t.toLocalDate().withDayOfMonth(1).atStartOfDay();
                case YEAR -> t.toLocalDate().withDayOfYear(1).atStartOfDay();
            };
        }

        LocalDateTime next(LocalDateTime start) {
            return switch (this) {
                case DAY -> start.plusDays(1);
                case MONTH -> start.plusMonths(1);
                case YEAR -> start.plusYears(1);
            };
        }

        String suffix(LocalDateTime start) {
            return switch (this) {
                case DAY -> fmt.format(start.toLocalDate());
                case MONTH -> fmt.format(YearMonth.from(start));
                case YEAR -> String.format(Locale.ROOT, "%04d", start.getYear());
            };
        }

        boolean valid(String digits) {
            try {
                switch (this) {
                    case DAY -> LocalDate.parse(digits, fmt);
                    case MONTH -> YearMonth.parse(digits, fmt);
                    case YEAR -> {
                        if (digits.length() != 4) return false;
                    }
                }
                return true;
            } catch (DateTimeException e) {
                return false;
            }
        }
    }

    /** 不分表的几张：实时表、分站信息、矿井信息。 */
    public static final String SENSOR_INFO = "SENSOR_INFO";
    public static final String STATION_INFO = "STATION_INFO";
    public static final String MINE_INFO = "MINE_INFO";
    private static final Set<String> FIXED = Set.of(SENSOR_INFO, STATION_INFO, MINE_INFO);

    private static final Pattern SPLIT_NAME = Pattern.compile("(SENSOR_MONITOR|STATION_MONITOR|SENSOR_STATISTIC|SENSOR_ALARM)_(\\d{4}|\\d{6}|\\d{8})");

    /** 查表名单的 SQL（只查名字；参数是表的主人）。 */
    static final String LIST_SQL = "select table_name from all_tables where owner = ? and (table_name like 'SENSOR\\_%' escape '\\'"
            + " or table_name like 'STATION\\_%' escape '\\' or table_name = 'MINE_INFO')";

    private final String db;
    private final String schema;
    private volatile Set<String> names = Set.of();
    private volatile Instant loadedAt;
    private volatile List<String> missingNow = List.of();
    private Instant lastForced = Instant.EPOCH;

    TableCatalog(String db, String schema) {
        this.db = db;
        this.schema = schema;
    }

    String schema() {
        return schema;
    }

    /**
     * 把 ALL_TABLES 查到的名字过一遍：只留不分表的那几张、和名字合规又是真实日期的分表。
     * 返回留下的个数。
     */
    int replace(Collection<String> raw, Instant now) {
        Set<String> keep = new HashSet<>();
        for (String r : raw) {
            if (r == null) continue;
            String n = r.trim().toUpperCase(Locale.ROOT);
            if (FIXED.contains(n)) {
                keep.add(n);
                continue;
            }
            Matcher m = SPLIT_NAME.matcher(n);
            if (!m.matches()) continue;
            Family f = Family.valueOf(m.group(1));
            String digits = m.group(2);
            if (digits.length() != switch (f.period) { case DAY -> 8; case MONTH -> 6; case YEAR -> 4; }) continue;
            if (f.period.valid(digits)) keep.add(n);
        }
        LocalDateTime t = LocalDateTime.ofInstant(now, DbTime.ZONE);
        List<String> miss = new ArrayList<>();
        for (String f : FIXED) if (!keep.contains(f)) miss.add(f);
        for (Family f : Family.values()) {
            String n = f.name() + "_" + f.period.suffix(f.period.start(t));
            if (!keep.contains(n)) miss.add(n);
        }
        this.names = Collections.unmodifiableSet(keep);
        this.missingNow = List.copyOf(miss);
        this.loadedAt = now; // 最后写：别的线程看到"载入了"时，名单和缺的表都已经是新的
        return keep.size();
    }

    /**
     * 上次载入时就该有、却看不到的表：不分表的那几张，和当天的日表、当月的统计表、当年的报警表。
     * 不是空的就要查：解析程序没建表，或者只读账号没授权（解析程序每年 12-31 白天一次建好下一年的日表）。
     */
    public List<String> missingNow() {
        return missingNow;
    }

    public boolean loaded() {
        return loadedAt != null;
    }

    public Instant loadedAt() {
        return loadedAt;
    }

    public int size() {
        return names.size();
    }

    /** 不分表的表是否已载入且存在。 */
    public boolean hasFixed(String name) {
        return loadedAt != null && FIXED.contains(name) && names.contains(name);
    }

    /** 不分表的那几张（SENSOR_INFO 等）。名单没载入、或库里没有这张表，抛 {@link DbException}。 */
    public Table fixed(String name) {
        requireLoaded();
        if (!FIXED.contains(name)) throw new IllegalArgumentException("不是不分表的表：" + name);
        if (!names.contains(name)) throw new DbException(db, DbException.Kind.MISSING_TABLE, db + " 库没有表 " + name);
        return new Table(schema, name);
    }

    /** 时刻 t 所在的那张分表；表还没建（或名单里没有）就是空。 */
    public Optional<Table> at(Family f, LocalDateTime t) {
        requireLoaded();
        String n = f.name() + "_" + f.period.suffix(f.period.start(t));
        return names.contains(n) ? Optional.of(new Table(schema, n)) : Optional.empty();
    }

    /**
     * 一段时间 [from, to) 拆成每张分表一段。表不在名单上的那段 {@link Part#table()} 是 null
     * （调用方当"这段没有数据"，又和"查到 0 行"分得开）。from ≥ to 时是空列表。
     */
    public List<Part> split(Family f, LocalDateTime from, LocalDateTime to) {
        requireLoaded();
        List<Part> parts = new ArrayList<>();
        if (!from.isBefore(to)) return parts;
        // 防呆：一次最多拆 400 段（日表一年多），再多多半是传错了参数
        LocalDateTime start = f.period.start(from);
        while (start.isBefore(to)) {
            if (parts.size() >= 400) throw new IllegalArgumentException("一次查的时间太长：" + from + " ~ " + to);
            LocalDateTime next = f.period.next(start);
            String n = f.name() + "_" + f.period.suffix(start);
            LocalDateTime a = from.isAfter(start) ? from : start;
            LocalDateTime b = to.isBefore(next) ? to : next;
            parts.add(new Part(names.contains(n) ? new Table(schema, n) : null, n, DbTime.fmt(a), DbTime.fmt(b)));
            start = next;
        }
        return parts;
    }

    /**
     * 拆出来的一段：查 {@code table} 里时间列 ≥ from 且 &lt; to 的行（from、to 是 CHAR(19) 同格式字符串，直接 setString 绑定）。
     *
     * @param table 这段对应的表；null = 名单上没有这张表
     * @param name  这段本该查的表名，不带主人（table 为 null 时写日志用）
     */
    public record Part(Table table, String name, String from, String to) {
        public boolean exists() {
            return table != null;
        }
    }

    /** ORA-00942 时要不要重新查名单：离上次强制重查不到 cooldown 就不查（免得一个坏 SQL 把库刷爆）。 */
    synchronized boolean claimForcedRefresh(Instant now, Duration cooldown) {
        if (Duration.between(lastForced, now).compareTo(cooldown) < 0) return false;
        lastForced = now;
        return true;
    }

    private void requireLoaded() {
        if (loadedAt == null)
            throw new DbException(db, DbException.Kind.UNAVAILABLE, db + " 库的表名单还没载入（库可能连不上）");
    }
}
