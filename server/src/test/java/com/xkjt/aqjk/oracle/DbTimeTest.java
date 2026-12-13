package com.xkjt.aqjk.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

/** 严格日期解析测试（ResolverStyle.STRICT）：拦住非法日期，避免静默进位成错误时刻。 */
class DbTimeTest {

    @Test
    void 合法时刻正确解析并格式化() {
        LocalDateTime t = DbTime.parse("2026-12-13 08:30:45");
        assertThat(t).isEqualTo(LocalDateTime.of(2026, 12, 13, 8, 30, 45));
        assertThat(DbTime.fmt(t)).isEqualTo("2026-12-13 08:30:45");

        // 闰年 2 月 29 日合法
        assertThat(DbTime.parse("2024-02-29 23:59:59")).isEqualTo(LocalDateTime.of(2024, 2, 29, 23, 59, 59));
    }

    @Test
    void 非法历法日期严格返回null_不静默修正() {
        // SMART 模式下会被悄悄改成 2 月 28 日或 4 月 30 日；STRICT 下必须返回 null
        assertThat(DbTime.parse("2026-02-30 12:00:00")).isNull();
        assertThat(DbTime.parse("2026-02-29 12:00:00")).isNull();
        assertThat(DbTime.parse("2026-04-31 00:00:00")).isNull();
        assertThat(DbTime.parse("2026-13-01 00:00:00")).isNull();
        assertThat(DbTime.parse("管理员")).isNull();
        assertThat(DbTime.parse("")).isNull();
        assertThat(DbTime.parse(null)).isNull();
    }
}
