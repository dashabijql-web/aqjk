package com.xkjt.aqjk.oracle;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class DbTimeTest {
    @Test void 怪日期和时间不自动转成月底或下一天() {
        for (String text : new String[] {null, "", "0000-00-00 00:00:00", "0000-01-01 00:00:00",
                "2026-02-29 01:02:03", "2026-02-30 01:02:03", "2026-04-31 23:59:59",
                "2026-12-31 24:00:00", "2026-01-01 00:01:60", "2026-01-01T00:00:00"}) {
            assertThat(DbTime.parse(text)).as("来源时间 %s", text).isNull();
        }
    }

    @Test void 闰日和跨年边界仍能读写并容忍定长列空格() {
        for (String text : new String[] {"2024-02-29 23:59:59", "2026-12-31 23:59:59", "2027-01-01 00:00:00"}) {
            LocalDateTime time = DbTime.parse(" " + text + " ");
            assertThat(time).isNotNull();
            assertThat(DbTime.fmt(time)).isEqualTo(text);
        }
    }
}
