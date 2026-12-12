package com.xkjt.aqjk.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.oracle.TableCatalog.Part;

class TableCatalogTest {

    private static TableCatalog loaded() {
        TableCatalog c = new TableCatalog("xj", "XJLW");
        int n = c.replace(List.of(
                "SENSOR_INFO", "STATION_INFO", "MINE_INFO",
                "SENSOR_MONITOR_20261209", "SENSOR_MONITOR_20261210",
                "SENSOR_MONITOR_20220229", // 库里真有这张，日期不存在
                "SENSOR_MONITOR", "SENSOR_ALARM", // 不带后缀的空表
                "SENSOR_INFO_BAK20230507",
                "SENSOR_ALARM_2026", "SENSOR_ALARM_2027", "SENSOR_ALARM_20261",
                "SENSOR_STATISTIC_202612", "SENSOR_STATISTIC_202701", "SENSOR_STATISTIC_202613",
                "STATION_MONITOR_20261210",
                "sensor_alarm_2025 ", "SENSOR_ALARM_2025X", "SENSOR_ALARM_2025; DROP TABLE X"),
                Instant.now());
        assertEquals(11, n);
        return c;
    }

    @Test
    void keepsOnlyValidNames() {
        TableCatalog c = loaded();
        assertTrue(c.at(Family.SENSOR_ALARM, LocalDateTime.of(2025, 3, 1, 0, 0)).isPresent()); // 小写、带空格的也认
        assertTrue(c.at(Family.SENSOR_MONITOR, LocalDateTime.of(2026, 12, 10, 23, 59, 59)).isPresent());
        assertFalse(c.at(Family.SENSOR_MONITOR, LocalDateTime.of(2026, 12, 11, 0, 0)).isPresent());
        assertFalse(c.at(Family.SENSOR_MONITOR, LocalDateTime.of(2022, 3, 1, 0, 0)).isPresent());
        assertEquals("XJLW.SENSOR_INFO", c.fixed(TableCatalog.SENSOR_INFO).name());
        assertEquals("SENSOR_INFO", c.fixed(TableCatalog.SENSOR_INFO).bare());
    }

    @Test
    void notLoadedIsUnavailable() {
        TableCatalog c = new TableCatalog("sg", "XKJT");
        DbException e = assertThrows(DbException.class, () -> c.at(Family.SENSOR_ALARM, LocalDateTime.now()));
        assertEquals(DbException.Kind.UNAVAILABLE, e.kind());
        assertEquals("sg", e.db());
    }

    @Test
    void missingFixedTable() {
        TableCatalog c = new TableCatalog("tg", "MKTG");
        c.replace(List.of("SENSOR_INFO"), Instant.now());
        assertEquals(DbException.Kind.MISSING_TABLE, assertThrows(DbException.class, () -> c.fixed(TableCatalog.STATION_INFO)).kind());
        assertThrows(IllegalArgumentException.class, () -> c.fixed("SENSOR_MONITOR_20261210"));
    }

    @Test
    void splitAcrossMidnight() {
        List<Part> parts = loaded().split(Family.SENSOR_MONITOR, LocalDateTime.of(2026, 12, 9, 23, 0), LocalDateTime.of(2026, 12, 11, 1, 0));
        assertEquals(3, parts.size());
        assertEquals(new Part(parts.get(0).table(), "SENSOR_MONITOR_20261209", "2026-12-09 23:00:00", "2026-12-10 00:00:00"), parts.get(0));
        assertEquals("2026-12-10 00:00:00", parts.get(1).from());
        assertEquals("2026-12-11 00:00:00", parts.get(1).to());
        assertTrue(parts.get(1).exists());
        assertFalse(parts.get(2).exists()); // 12-11 的表还没有：这段算没数据
        assertEquals("SENSOR_MONITOR_20261211", parts.get(2).name());
        assertEquals("2026-12-11 01:00:00", parts.get(2).to());
    }

    @Test
    void splitMonthsAndYears() {
        TableCatalog c = loaded();
        List<Part> m = c.split(Family.SENSOR_STATISTIC, LocalDateTime.of(2026, 12, 31, 23, 0), LocalDateTime.of(2027, 1, 1, 0, 10));
        assertEquals(List.of("SENSOR_STATISTIC_202612", "SENSOR_STATISTIC_202701"), m.stream().map(Part::name).toList());
        // 1 月初查近 48 小时报警要连上一年的表
        List<Part> y = c.split(Family.SENSOR_ALARM, LocalDateTime.of(2026, 12, 30, 12, 0), LocalDateTime.of(2027, 1, 1, 12, 0));
        assertEquals(List.of("SENSOR_ALARM_2026", "SENSOR_ALARM_2027"), y.stream().map(Part::name).toList());
        assertEquals("2027-01-01 00:00:00", y.get(0).to());
        assertTrue(y.stream().allMatch(Part::exists));
    }

    @Test
    void 年末提前刷新并保留次日重试() throws Exception {
        var before = LocalDateTime.of(2026,12,31,23,54);
        var after = LocalDateTime.of(2027,1,1,0,0);
        var triggers = new java.util.TreeSet<LocalDateTime>();
        for (var timer : OracleDbs.class.getMethod("dailyRefresh").getAnnotationsByType(Scheduled.class)) {
            assertEquals("Asia/Shanghai",timer.zone());
            var plan=CronExpression.parse(timer.cron());
            for (var t=plan.next(before); t!=null && t.isBefore(after.plusHours(1)); t=plan.next(t)) triggers.add(t);
        }
        assertEquals(List.of(before.plusMinutes(1),after.plusSeconds(5),after.plusMinutes(1),after.plusMinutes(5),
                after.plusMinutes(15)),List.copyOf(triggers));
        var c = loaded();
        assertTrue(c.at(Family.SENSOR_MONITOR,after).isEmpty());
        c.replace(List.of("SENSOR_MONITOR_20261231","SENSOR_MONITOR_20270101","STATION_MONITOR_20270101"),
                triggers.first().atZone(DbTime.ZONE).toInstant());
        assertTrue(c.split(Family.SENSOR_MONITOR,after.minusSeconds(1),after.plusSeconds(1)).stream().allMatch(Part::exists));
        assertTrue(c.at(Family.STATION_MONITOR,after).isPresent());
    }

    @Test
    void emptyOrHugeRanges() {
        TableCatalog c = loaded();
        LocalDateTime t = LocalDateTime.of(2026, 12, 10, 8, 0);
        assertTrue(c.split(Family.SENSOR_MONITOR, t, t).isEmpty());
        assertTrue(c.split(Family.SENSOR_MONITOR, t, t.minusHours(1)).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> c.split(Family.SENSOR_MONITOR, t.minusYears(2), t));
    }

    @Test
    void forcedRefreshCooldown() {
        TableCatalog c = new TableCatalog("xj", "XJLW");
        Instant t = Instant.parse("2026-12-10T12:00:00Z");
        assertTrue(c.claimForcedRefresh(t, Duration.ofSeconds(60)));
        assertFalse(c.claimForcedRefresh(t.plusSeconds(59), Duration.ofSeconds(60)));
        assertTrue(c.claimForcedRefresh(t.plusSeconds(60), Duration.ofSeconds(60)));
    }
}
