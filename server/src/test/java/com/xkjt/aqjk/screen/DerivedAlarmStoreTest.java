package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;
import com.xkjt.aqjk.screen.RealtimeDetector.Dir;

/**
 * 平台判出的报警写本机库、读回来：每个字段都给不一样的值，写进去逐列对、读出来逐字段对。
 * UPSERT 是一长串按位置的 ?（12-11 Gemini 抽查提的"以后加字段容易数错位"），错一位这里就挂；表加了列、Derived 加了字段没跟着存也挂。
 */
class DerivedAlarmStoreTest {

    private static final String CH4 = code(GJH, "0001", "A1");

    @TempDir Path dir;
    private LocalDb local;
    private DerivedAlarmStore store;

    @BeforeEach
    void open() {
        local = LocalDb.open(dir.resolve("aqjk.db"));
        store = new DerivedAlarmStore(local, "R9");
    }

    @AfterEach
    void close() {
        local.close();
    }

    /** 每个存的字段值都不一样（时刻差 1 秒、数差 0.1），错位一定看得出来 */
    private static Derived full() {
        Derived d = new Derived("STAT|" + CH4 + "|HIGH|2026-12-11 10:00:01", "sg", GJH, CH4, "0001", Codes.T_OVER, Dir.HIGH, SensorKind.CH4,
                t("2026-12-11 10:00:01"), t("2026-12-11 10:00:01"));
        d.source = "STAT_EXTREME";
        d.address = "回风巷甲烷";
        d.unit = "%";
        d.threshold = 1.0;
        d.disThreshold = 0.8;
        d.peak = 1.7;
        d.peakTime = t("2026-12-11 10:00:02");
        d.lastValue = 1.6;
        d.end = t("2026-12-11 10:00:03");
        d.lastSeen = t("2026-12-11 10:00:04");
        d.repeat = 5;
        d.active = false;
        d.closeReason = "STAT_POINT";
        d.ycbj = Ycbj.MERGED;
        d.matchedKey = "K|001";
        d.matchedAt = t("2026-12-11 10:00:05");
        d.backfilled = true;
        d.slotStart = t("2026-12-11 09:55:00");
        d.slotEnd = t("2026-12-11 09:59:59");
        d.estimated = true;
        d.meta = "{\"timeFixedSeconds\":1000000}";
        return d;
    }

    private Map<String, Object> row() {
        List<Map<String, Object>> rows = local.jdbc().queryForList("SELECT * FROM derived_alarm");
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    /** 逐列对（数字按数值比，SQLite 驱动整数有时给 Integer 有时给 Long）；表里每一列都要列出来 */
    private static void sameColumns(Map<String, Object> got, Map<String, Object> want) {
        assertThat(got.keySet()).as("表里的列都要在这里列出来").containsExactlyInAnyOrderElementsOf(want.keySet());
        for (Map.Entry<String, Object> e : want.entrySet()) {
            Object g = got.get(e.getKey()), w = e.getValue();
            if (w instanceof Number wn && g instanceof Number gn) assertThat(gn.doubleValue()).as(e.getKey()).isEqualTo(wn.doubleValue());
            else assertThat(g).as(e.getKey()).isEqualTo(w);
        }
    }

    private static Map<String, Object> expected(Derived d, long id, long created, long updated) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("event_uid", d.uid);
        m.put("db_key", "sg");
        m.put("mine_code", GJH);
        m.put("source_kind", "STAT_EXTREME");
        m.put("target_kind", "SENSOR");
        m.put("sensor_code", CH4);
        m.put("group_id", null);
        m.put("member_codes", null);
        m.put("sensor_type", "0001");
        m.put("address", "回风巷甲烷");
        m.put("unit", "%");
        m.put("alarm_type", Codes.T_OVER);
        m.put("level", "ALARM");
        m.put("limit_dir", "HIGH");
        m.put("threshold_val", 1.0);
        m.put("dis_threshold", 0.8);
        m.put("peak_value", d.peak);
        m.put("peak_time", com.xkjt.aqjk.oracle.DbTime.fmt(d.peakTime));
        m.put("last_value", d.lastValue);
        m.put("start_time", "2026-12-11 10:00:01");
        m.put("end_time", com.xkjt.aqjk.oracle.DbTime.fmt(d.end));
        m.put("last_seen_time", com.xkjt.aqjk.oracle.DbTime.fmt(d.lastSeen));
        m.put("start_ms", DerivedAlarmStore.ms(d.start));
        m.put("end_ms", DerivedAlarmStore.ms(d.end));
        m.put("slot_start", "2026-12-11 09:55:00");
        m.put("slot_end", "2026-12-11 09:59:59");
        m.put("duration_estimated", 1);
        m.put("repeat_count", d.repeat);
        m.put("state", "ENDED");
        m.put("close_reason", d.closeReason);
        m.put("ycbj_match_state", d.ycbj.name());
        m.put("matched_ycbj_key", d.matchedKey);
        m.put("matched_at", DerivedAlarmStore.ms(d.matchedAt));
        m.put("rule_version", "R9");
        m.put("backfilled", 1);
        m.put("meta_json", "{\"timeFixedSeconds\":1000000}");
        m.put("created_at", created);
        m.put("updated_at", updated);
        return m;
    }

    @Test
    void 每个字段写进对的列_再写一次只改该改的列_读回来字段都一样() {
        Derived d = full();
        store.save(List.of(d), 1_000L);
        assertThat(d.id).isNotNull();
        long id = d.id;
        sameColumns(row(), expected(d, id, 1_000L, 1_000L));

        // 再写一次（统计点并进新的一个、矿上后来补传对上了）：同一行，created_at 不变
        d.peak = 1.9;
        d.peakTime = t("2026-12-11 10:00:06");
        d.lastValue = 1.5;
        d.end = t("2026-12-11 10:00:07");
        d.lastSeen = t("2026-12-11 10:00:08");
        d.repeat = 6;
        d.closeReason = "VALUE_RECOVERED";
        d.ycbj = Ycbj.LATE_MERGED;
        d.matchedKey = "K|002";
        d.matchedAt = t("2026-12-11 10:00:09");
        store.save(List.of(d), 2_000L);
        sameColumns(row(), expected(d, id, 1_000L, 2_000L));

        // 读回来：除了只在内存里用的，字段都一样（Derived 加了字段没存也会在这里挂）
        List<Derived> back = store.loadSince("sg", t("2026-12-11 00:00:00"), Fx.rules());
        assertThat(back).hasSize(1);
        assertThat(back.get(0)).usingRecursiveComparison()
                .ignoringFields("detectedAt", "writtenAt", "dirty", "knownEnded", "missing")
                .isEqualTo(d);
    }

    @Test
    void 风机派生记录的无需对矿报警状态可以兼容回读() {
        Derived d = full();
        d.source = "PAIR_LOCAL_FAN";
        d.ycbj = Ycbj.NOT_APPLICABLE;
        store.save(List.of(d), 1_000L);

        List<Derived> back = store.loadSince("sg", t("2026-12-11 00:00:00"), Fx.rules());
        assertThat(back).singleElement().extracting(x -> x.ycbj).isEqualTo(Ycbj.NOT_APPLICABLE);
    }
}
