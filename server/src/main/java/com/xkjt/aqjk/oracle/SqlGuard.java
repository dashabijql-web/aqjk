package com.xkjt.aqjk.oracle;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 只放行查询：三个库的账号权限很大（能删表、能改别人的数据），连接虽然每次都 {@code SET TRANSACTION READ ONLY}，
 * 代码这一层再挡一道——SQL 必须以 SELECT / WITH 开头、不能有分号、不能 FOR UPDATE。
 */
final class SqlGuard {

    private static final Pattern LEADING_COMMENTS = Pattern.compile("^(\\s+|/\\*.*?\\*/|--[^\\n]*(\\n|$))+", Pattern.DOTALL);
    private static final Pattern FOR_UPDATE = Pattern.compile("\\bfor\\s+update\\b");
    private static final Pattern QUERY_START = Pattern.compile("^(select|with)\\b");

    private SqlGuard() {}

    static void check(String sql) {
        if (sql == null) throw new IllegalArgumentException("SQL 是空的");
        String s = LEADING_COMMENTS.matcher(sql).replaceFirst("").toLowerCase(Locale.ROOT);
        if (!QUERY_START.matcher(s).find())
            throw new IllegalArgumentException("只许查询（SELECT / WITH 开头）：" + head(sql));
        if (s.indexOf(';') >= 0) throw new IllegalArgumentException("SQL 里不能有分号：" + head(sql));
        if (FOR_UPDATE.matcher(s).find()) throw new IllegalArgumentException("不许 FOR UPDATE：" + head(sql));
    }

    private static String head(String sql) {
        String one = sql.replaceAll("\\s+", " ").trim();
        return one.length() > 120 ? one.substring(0, 120) + "…" : one;
    }
}
