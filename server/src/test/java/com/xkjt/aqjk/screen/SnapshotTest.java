package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.YUHUA;
import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.sensor;
import static com.xkjt.aqjk.screen.Fx.stat;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 快照的口径：在线、最高值、进行中、离线矿、分类、曲线。 */
class SnapshotTest {

    private static final LocalDateTime NOW = t("2026-12-10 21:40:00");
    private final SensorRules rules = Fx.rules();
    private final SnapshotBuilder builder = new SnapshotBuilder(rules, CollectProperties.defaults());

    private DbSnapshot build(List<Mine> mines, List<Sensor> sensors, Map<String, LocalDateTime> last, List<Alarm> alarms, StatBook stats) {
        AlarmBook b = new AlarmBook();
        b.replaceAll(alarms);
        Map<String, Sensor> byCode = new java.util.HashMap<>();
        for (Sensor s : sensors) byCode.put(s.code(), s);
        Part ok = Part.NEVER.ok(Instant.now());
        return builder.build(new SnapshotBuilder.Input("sg", "陕甘库", 1, Instant.now(), NOW, mines, sensors, last,
                b.events(byCode::get, rules), stats, ok, ok, ok));
    }

    private static Map<String, LocalDateTime> fresh(String... mines) {
        Map<String, LocalDateTime> m = new java.util.HashMap<>();
        for (String c : mines) m.put(c, NOW.minusSeconds(50));
        return m;
    }

    @Test
    void 在线_断线的测点照样在更新时间也不算有数据() {
        List<Sensor> s = List.of(
                sensor(GJH, "1008", "A", "皮带机头烟雾", null, "004", 128, NOW.minusSeconds(20), null),
                sensor(GJH, "0004", "B", "回风巷一氧化碳", 0.0, null, 0, NOW.minusMinutes(29), 24.0),
                sensor(GJH, "0004", "C", "回风巷一氧化碳2", 0.0, null, 0, NOW.minusMinutes(31), 24.0), // 31 分钟没数据
                sensor(GJH, "0001", "D", "工作面甲烷", 0.2, null, 16, NOW, 1.0)); // 分站故障
        MineFacts m = build(Fx.SG_MINES, s, fresh(GJH, XINAN), List.of(), null).mines().get(GJH);
        assertThat(m.sensors()).isEqualTo(4);
        assertThat(m.sensorsOnline()).isEqualTo(1);
    }

    @Test
    void 最高值_超限的算_标校和管道不算_读数是0不写位置() {
        List<Sensor> s = List.of(
                sensor(XINAN, "0004", "A", "一采区轨道上山回风一氧化碳", 61.0, "001", 1, NOW, 24.0), // 正在超限：要算
                sensor(XINAN, "0004", "B", "3203运输道一氧化碳", 505.0, null, 4, NOW, 24.0), // 标校状态位
                sensor(XINAN, "0004", "C", "皮带一氧化碳", 300.0, "007", 0, NOW, 24.0), // 报警状态是标校
                sensor(XINAN, "0004", "D", "抽采管道一氧化碳", 900.0, null, 0, NOW, 50.0), // 管道
                sensor(XINAN, "0001", "E", "回风甲烷", 0.0, null, 0, NOW, 1.0),
                sensor(XINAN, "0001", "F", "进风甲烷", 0.0, null, 0, NOW, 0.5));
        MineFacts m = build(Fx.SG_MINES, s, fresh(GJH, XINAN), List.of(), null).mines().get(XINAN);
        assertThat(m.coAt().value()).isEqualTo(61.0);
        assertThat(m.coAt().alarm()).isEqualTo(24.0);
        assertThat(m.coAt().address()).isEqualTo("一采区轨道上山回风一氧化碳");
        assertThat(m.ch4At().value()).isZero();
        assertThat(m.ch4At().address()).isNull();
    }

    @Test
    void 进行中_两张表对上才算_老孤儿被新的盖掉_离线矿不算() {
        String smoke = code(GJH, "1008", "0320408D");
        String fan = code(GJH, "1001", "A11TX01");
        String fan2 = code(GJH, "1001", "A11TX02");
        String co = code(XINAN, "0004", "A16TX02");
        List<Sensor> s = List.of(
                sensor(GJH, "1008", "0320408D", "烟雾", null, "004", 128, NOW, null),
                sensor(GJH, "1001", "A11TX01", "局扇", null, "002", 2, NOW, null),
                sensor(GJH, "1001", "A11TX02", "局扇2", null, null, 0, NOW, null),
                sensor(XINAN, "0004", "A16TX02", "回风CO", 61.0, "001", 1, NOW, 24.0));
        List<Alarm> a = List.of(
                alarm("1", smoke, "004", "2026-03-01 08:00:00", null, "x"), // 老孤儿
                alarm("2", smoke, "004", "2026-12-10 21:35:11", null, "x"), // 新的：进行中
                alarm("3", fan, "001", "2026-12-10 21:30:00", null, "x"), // 超限 + 断电一起报；实时表报警状态是 002
                alarm("4", fan, "002", "2026-12-10 21:30:00", null, "x"),
                alarm("5", fan2, "002", "2026-12-10 20:00:00", null, "x"), // 报警表没结束，实时表已经没报警：不算
                alarm("6", co, "001", "2026-12-10 21:38:00", null, "x"));
        Map<String, LocalDateTime> last = fresh(GJH);
        last.put(XINAN, NOW.minusMinutes(11)); // 新安离线
        DbSnapshot snap = build(Fx.SG_MINES, s, last, a, null);
        MineFacts g = snap.mines().get(GJH);
        assertThat(g.offline()).isFalse();
        assertThat(g.ongoing()).extracting(x -> x.event().key())
                .containsExactly(smoke + "|004|2026-12-10 21:35:11", fan + "|002|2026-12-10 21:30:00");
        MineFacts x = snap.mines().get(XINAN);
        assertThat(x.offline()).isTrue();
        assertThat(x.ongoing()).isEmpty();
        assertThat(x.sensorsOnline()).isZero();
        assertThat(x.coAt()).isNull();
        // 老孤儿不在近 49 小时里，也不是进行中：快照里没有
        assertThat(g.events()).extracting(AlarmEvent::start).doesNotContain(t("2026-03-01 08:00:00"));
    }

    @Test
    void 进行中的报警哪怕很久以前开始也给() {
        String smoke = code(GJH, "1008", "0320408D");
        List<Sensor> s = List.of(sensor(GJH, "1008", "0320408D", "烟雾", null, "004", 128, NOW, null));
        DbSnapshot snap = build(Fx.SG_MINES, s, fresh(GJH, XINAN), List.of(alarm("1", smoke, "004", "2026-11-01 08:00:00", null, "x")),
                null);
        assertThat(snap.mines().get(GJH).ongoing()).hasSize(1);
        assertThat(snap.mines().get(GJH).events()).hasSize(1);
    }

    @Test
    void 分类_七类() {
        List<Sensor> s = new ArrayList<>();
        s.add(sensor(YUHUA, "0044", "A", "回风大巷激光甲烷", 0.1, null, 0, NOW, 0.75)); // 玉华的 0044 算甲烷
        s.add(sensor(YUHUA, "0022", "B", "抽放管道甲烷", 30.0, null, 0, NOW, null));
        s.add(sensor(YUHUA, "0003", "C", "工作面温度", 20.0, null, 0, NOW, null));
        s.add(sensor(YUHUA, "0003", "D", "电机温度", 60.0, null, 0, NOW, null));
        s.add(sensor(YUHUA, "1004", "E", "3203回撤工作面风机主扇", null, null, 0, NOW, null));
        s.add(sensor(YUHUA, "1004", "F", "二盘区一号压风机10-K", null, null, 0, NOW, null));
        s.add(sensor(YUHUA, "1004", "G", "1#馈电", null, null, 0, NOW, null));
        s.add(sensor(YUHUA, "1004", "H", "水泵开停", null, null, 0, NOW, null));
        s.add(sensor(YUHUA, "1010", "I", "风机房1号主扇一级", null, null, 0, NOW, null));
        s.add(sensor(YUHUA, "1001", "J", "2406进风巷掘进面主局扇1", null, null, 0, NOW.minusHours(1), null));
        s.add(sensor(YUHUA, "0012", "K", "氧气", 20.5, null, 0, NOW, null));
        MineFacts m = build(Fx.TG_MINES, s, fresh(YUHUA), List.of(), null).mines().get(YUHUA);
        assertThat(m.kinds()).extracting(KindCount::total).containsExactly(1, 0, 1, 1, 2, 1, 2);
        assertThat(m.kinds()).extracting(KindCount::online).containsExactly(1, 0, 1, 1, 1, 1, 2);
        // 别的矿的 0044 不算甲烷
        assertThat(rules.kindOf(GJH, "0044", "氨气")).isNull();
    }

    @Test
    void 曲线_去掉标校时段_没数据的小时是空() {
        String co = code(XINAN, "0004", "A16TX02");
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A16TX02", "回风CO", 0.0, null, 0, NOW, 24.0));
        StatBook st = new StatBook();
        st.merge(List.of(stat(co, "2026-12-10 10:00:00", 505), // 标校
                stat(co, "2026-12-10 10:05:00", 3), stat(co, "2026-12-10 21:00:00", 61), stat(co, "2026-12-10 21:05:00", 289),
                stat(co, "2026-12-10 21:05:00", 100))); // 重复行取大的
        st.markLoaded();
        List<Alarm> a = List.of(alarm("1", co, "007", "2026-12-10 10:01:00", "2026-12-10 10:04:00", "x"));
        MineFacts m = build(Fx.SG_MINES, s, fresh(GJH, XINAN), a, st).mines().get(XINAN);
        assertThat(m.coTrend()).hasSize(24);
        assertThat(m.coTrend().get(23)).isEqualTo(289.0);
        assertThat(m.coTrend().get(12)).isEqualTo(3.0); // 10 点那一小时：标校那段去掉了
        assertThat(m.coTrend().get(11)).isNull();
        assertThat(m.ch4Trend()).containsOnlyNulls();
    }

    @Test
    void 统计没补齐时曲线全是空_不是0() {
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A16TX02", "回风CO", 0.0, null, 0, NOW, 24.0));
        MineFacts m = build(Fx.SG_MINES, s, fresh(GJH, XINAN), List.of(), new StatBook()).mines().get(XINAN);
        assertThat(m.coTrend()).hasSize(24).containsOnlyNulls();
    }
}
