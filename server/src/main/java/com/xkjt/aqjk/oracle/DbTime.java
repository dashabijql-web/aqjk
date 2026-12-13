package com.xkjt.aqjk.oracle;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;

/**
 * 库里的时间列全是 CHAR(19) 字符串（{@code 2026-12-08 00:00:00}），不是 DATE。
 * 时间条件一律用同样格式的字符串比较、{@code setString} 绑定，<b>不要用 TO_DATE</b>（给整列套转换，索引失效）。
 * 使用严格日历校验（{@link ResolverStyle#STRICT}），防止 2026-02-30 这类非法日期被静默回卷到月末。
 */
public final class DbTime {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);

    private DbTime() {}

    public static String fmt(LocalDateTime t) {
        return FMT.format(t);
    }

    /** 读库里的时间字符串；空的、格式不对的返回 null（解析程序偶尔写出怪东西，不能因为一行坏数据整批失败）。 */
    public static LocalDateTime parse(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.length() != 19) return null;
        try {
            return LocalDateTime.parse(t, FMT);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
