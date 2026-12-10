package com.xkjt.aqjk.oracle;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SqlGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "select 1 from dual",
            "  SELECT * FROM SENSOR_INFO WHERE MINE_CODE = ?",
            "with a as (select 1 x from dual) select x from a",
            "/* 实时表 */ select 1 from dual",
            "-- 注释\nselect 1 from dual",
            "select update_time from sensor_info", // 列名里带 update 不算
    })
    void allowsQueries(String sql) {
        assertDoesNotThrow(() -> SqlGuard.check(sql));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "delete from sensor_info",
            "update sensor_info set is_valid = 'N'",
            "insert into t select 1 from dual",
            "merge into t using dual on (1=1) when matched then update set a = 1",
            "drop table sensor_info",
            "alter session set nls_date_format = 'yyyy'",
            "begin null; end;",
            "select 1 from dual; delete from t",
            "select * from sensor_info for update",
            "select * from sensor_info FOR\n UPDATE nowait",
            "/* select */ delete from t",
            "selectx from t", // 第十一轮 #25：开头要是整个词
            "without_clause as (select 1 from dual) select * from without_clause",
            "",
    })
    void rejectsEverythingElse(String sql) {
        assertThrows(IllegalArgumentException.class, () -> SqlGuard.check(sql));
    }
}
