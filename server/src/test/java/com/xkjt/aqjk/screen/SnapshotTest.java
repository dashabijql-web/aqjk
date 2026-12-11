package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.YUHUA;
import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.sensor;
import static com.xkjt.aqjk.screen.Fx.stat;
import static com.xkjt.aqjk.screen.Fx.switchSensor;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.screen.DbSnapshot.Part;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 快照的口径：在线、最高值、进行中、离线矿、分类、曲线、没载入过的。方法名里的 #N 是第十一轮存档"逐条对照"的序号。 */
class SnapshotTest {

    private static final LocalDateTime NOW = t("2026-12-10 21:40:00");
    private final SensorRules rules = Fx.rules();
    private final SnapshotBuilder builder = new SnapshotBuilder(rules, CollectProperties.defaults());

    private DbSnapshot build(List<Mine> mines, List<Sensor> sensors, Map<String, LocalDateTime> seen, List<Alarm> alarms, StatBook stats) {
        AlarmBook b = new AlarmBook();
        if (alarms != null) b.replaceAll(alarms);
        Map<String, Sensor> byCode = new HashMap<>();
        if (sensors != null) for (Sensor s : sensors) byCode.put(s.code(), s);
        Part ok = Part.NEVER.ok(Instant.now());
        return builder.build(new SnapshotBuilder.Input("sg", "陕甘库", 1, Instant.now(), NOW, mines, sensors, seen, seen,
                alarms == null ? null : b.events(byCode::get, rules), stats, ok, ok, ok, ok));
    }

    private static Map<String, LocalDateTime> fresh(String... mines) {
        Map<String, LocalDateTime> m = new HashMap<>();
        for (String c : mines) m.put(c, NOW.minusSeconds(50));
        return m;
    }

    private static Map<String, LocalDateTime> sg() {
        return fresh(GJH, XINAN);
    }

    // ---------------- 在线、最高值 ----------------

    @Test
    void 在线_断线的测点照样在更新时间也不算有数据() {
        List<Sensor> s = List.of(
                sensor(GJH, "1008", "A", "皮带机头烟雾", null, "004", 128, NOW.minusSeconds(20), null),
                sensor(GJH, "0004", "B", "回风巷一氧化碳", 0.0, null, 0, NOW.minusMinutes(29), 24.0),
                sensor(GJH, "0004", "C", "回风巷一氧化碳2", 0.0, null, 0, NOW.minusMinutes(31), 24.0), // 31 分钟没数据
                sensor(GJH, "0001", "D", "工作面甲烷", 0.2, null, 16, NOW, 1.0)); // 分站故障
        MineFacts m = build(Fx.SG_MINES, s, sg(), List.of(), null).mines().get(GJH);
        assertThat(m.sensors()).isEqualTo(4);
        assertThat(m.sensorsOnline()).isEqualTo(1);
    }

    @Test
    void 最高值_超限的算_标校和管道不算_读数是0不写位置() {
        List<Sensor> s = List.of(
                sensor(XINAN, "0004", "A", "一采区轨道上山回风一氧化碳", 61.0, "001", 1, NOW, 24.0), // 正在超限：要算
                sensor(XINAN, "0004", "B", "3203运输道一氧化碳", 505.0, null, 4, NOW, 24.0), // 标校状态位
                sensor(XINAN, "0004", "D", "抽采管道一氧化碳", 900.0, null, 0, NOW, 50.0), // 管道
                sensor(XINAN, "0001", "E", "回风甲烷", 0.0, null, 0, NOW, 1.0),
                sensor(XINAN, "0001", "F", "进风甲烷", -0.02, null, 0, NOW, 0.5)); // 零漂负值当 0
        MineFacts m = build(Fx.SG_MINES, s, sg(), List.of(), null).mines().get(XINAN);
        assertThat(m.coAt().value()).isEqualTo(61.0);
        assertThat(m.coAt().alarm()).isEqualTo(24.0);
        assertThat(m.coAt().address()).isEqualTo("一采区轨道上山回风一氧化碳");
        assertThat(m.ch4At().value()).isZero();
        assertThat(m.ch4At().address()).isNull();
        assertThat(m.ch4At().sensor()).isEqualTo(code(XINAN, "0001", "E")); // #20：一样大时按编码稳定选
    }

    @Test
    void 标校判定_8_报警状态卡在007不单独算_看状态位和报警表() {
        String a = code(XINAN, "0004", "A"), b = code(XINAN, "0004", "B"), c = code(XINAN, "0004", "C"), d = code(XINAN, "0004", "D"),
                e = code(XINAN, "0004", "E");
        List<Sensor> s = List.of(
                sensor(XINAN, "0004", "A", "CO-A 卡在007", 20.0, "007", 0, NOW, 24.0), // 3 小时前就标完了，报警状态卡着：照样算
                sensor(XINAN, "0004", "B", "CO-B 标校中", 300.0, null, 0, NOW, 24.0), // 30 分钟前开始、没结束
                sensor(XINAN, "0004", "C", "CO-C 刚标完", 120.0, null, 0, NOW, 24.0), // 1 分钟前结束：读数还没回落
                sensor(XINAN, "0004", "D", "CO-D 标完又超限", 90.0, "001", 1, NOW, 24.0), // 3 分钟前标完、2 分钟后还在超限：要算
                sensor(XINAN, "0004", "E", "CO-E 标完就超限", 95.0, "001", 1, NOW, 24.0)); // 1 分钟前标完、半分钟后报超限：标气余气，不算
        // （12-11 用户定"标校不当报警"后：标校结束 2 分钟内开始的超限当标校引起的，2 分钟后还在超才照真的；原来 #17 是此刻在超限就算）
        List<Alarm> al = List.of(alarm("1", a, "007", "2026-12-10 18:30:00", "2026-12-10 18:35:00", "x"),
                alarm("2", b, "007", "2026-12-10 21:10:00", null, "x"),
                alarm("3", c, "007", "2026-12-10 21:35:00", "2026-12-10 21:39:00", "x"),
                alarm("4", d, "007", "2026-12-10 21:33:00", "2026-12-10 21:37:00", "x"),
                alarm("5", d, "001", "2026-12-10 21:37:30", null, "x"),
                alarm("6", e, "007", "2026-12-10 21:35:00", "2026-12-10 21:39:00", "x"),
                alarm("7", e, "001", "2026-12-10 21:39:30", null, "x"));
        MineFacts m = build(Fx.SG_MINES, s, sg(), al, null).mines().get(XINAN);
        assertThat(m.coAt().sensor()).isEqualTo(d);
        assertThat(m.coAt().value()).isEqualTo(90.0);
        assertThat(m.ongoing()).extracting(l -> l.event().sensor()).containsExactly(d);
        // 去掉 D 再看：A（报警状态卡在 007）要算进来，B、C 不算
        List<Sensor> s2 = s.subList(0, 3);
        MineFacts m2 = build(Fx.SG_MINES, s2, sg(), al.subList(0, 3), null).mines().get(XINAN);
        assertThat(m2.coAt().sensor()).isEqualTo(a);
    }

    // ---------------- 进行中 ----------------

    @Test
    void 进行中_两张表对上才算_老孤儿被新的盖掉_离线矿不算() {
        String smoke = code(GJH, "1008", "0320408D");
        String fan2 = code(GJH, "1001", "A11TX02");
        String co = code(XINAN, "0004", "A16TX02");
        List<Sensor> s = List.of(
                sensor(GJH, "1008", "0320408D", "烟雾", null, "004", 128, NOW, null),
                sensor(GJH, "1001", "A11TX02", "局扇2", null, null, 0, NOW, null),
                sensor(XINAN, "0004", "A16TX02", "回风CO", 61.0, "001", 1, NOW, 24.0));
        List<Alarm> a = List.of(
                alarm("1", smoke, "004", "2026-03-01 08:00:00", null, "x"), // 老孤儿
                alarm("2", smoke, "004", "2026-12-10 21:35:11", null, "x"), // 新的：进行中
                alarm("5", fan2, "002", "2026-12-10 20:00:00", null, "x"), // 报警表没结束，实时表已经没报警：不算
                alarm("6", co, "001", "2026-12-10 21:38:00", null, "x"));
        Map<String, LocalDateTime> seen = fresh(GJH);
        seen.put(XINAN, NOW.minusMinutes(11)); // 新安 11 分钟没看到新数据：离线
        DbSnapshot snap = build(Fx.SG_MINES, s, seen, a, null);
        MineFacts g = snap.mines().get(GJH);
        assertThat(g.offline()).isFalse();
        assertThat(g.ongoing()).extracting(x -> x.event().key()).containsExactly(smoke + "|004|2026-12-10 21:35:11");
        MineFacts x = snap.mines().get(XINAN);
        assertThat(x.offline()).isTrue();
        assertThat(x.ongoing()).isEmpty();
        assertThat(x.sensorsOnline()).isZero();
        assertThat(x.coAt()).isNull();
        // #10：离线前那条 CO 超限留着给 A5 提示
        assertThat(x.gasBeforeOffline()).extracting(l -> l.event().key()).containsExactly(co + "|001|2026-12-10 21:38:00");
        assertThat(g.gasBeforeOffline()).isEmpty();
        // 老孤儿不在近 52 小时里，也不是进行中：快照里没有
        assertThat(g.events()).extracting(AlarmEvent::start).doesNotContain(t("2026-03-01 08:00:00"));
    }

    @Test
    void 进行中_6_超限加断电同一事件_实时表报警状态是哪个都出一条超限() {
        String ch4 = code(XINAN, "0043", "A05TX01");
        List<Alarm> a = List.of(alarm("1", ch4, "001", "2026-12-10 21:30:00", null, "x"),
                alarm("2", ch4, "002", "2026-12-10 21:30:00", null, "x"));
        for (String warn : List.of("002", "001")) {
            List<Sensor> s = List.of(sensor(XINAN, "0043", "A05TX01", "工作面甲烷", 1.6, warn, 3, NOW, 1.0));
            List<LiveAlarm> on = build(Fx.SG_MINES, s, sg(), a, null).mines().get(XINAN).ongoing();
            assertThat(on).hasSize(1);
            assertThat(on.get(0).event().type()).isEqualTo("001");
            assertThat(on.get(0).event().key()).isEqualTo(ch4 + "|001|2026-12-10 21:30:00"); // 不随报警状态来回变
            assertThat(on.get(0).event().gas()).isEqualTo(SensorKind.CH4);
            assertThat(on.get(0).companions()).containsExactly("002");
        }
        // 断电一个人报（没有超限）：照样是进行中，类型是断电
        List<Sensor> s = List.of(sensor(XINAN, "0043", "A05TX01", "工作面甲烷", 1.6, "002", 2, NOW, 1.0));
        List<LiveAlarm> on = build(Fx.SG_MINES, s, sg(), List.of(a.get(1)), null).mines().get(XINAN).ongoing();
        assertThat(on).singleElement().satisfies(l -> assertThat(l.event().type()).isEqualTo("002"));
    }

    @Test
    void 进行中_6_相隔超过10分钟的老超限不算同一事件() {
        String ch4 = code(XINAN, "0043", "A05TX01");
        List<Alarm> a = List.of(alarm("1", ch4, "001", "2026-12-10 20:00:00", null, "x"), // 孤儿
                alarm("2", ch4, "002", "2026-12-10 21:30:00", null, "x"));
        List<Sensor> s = List.of(sensor(XINAN, "0043", "A05TX01", "工作面甲烷", 1.6, "002", 2, NOW, 1.0));
        List<LiveAlarm> on = build(Fx.SG_MINES, s, sg(), a, null).mines().get(XINAN).ongoing();
        assertThat(on).singleElement().satisfies(l -> {
            assertThat(l.event().type()).isEqualTo("002");
            assertThat(l.companions()).isEmpty();
        });
    }

    @Test
    void 进行中_7_标校不算进行中() {
        String co = code(XINAN, "0004", "A");
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A", "CO", 500.0, "007", 4, NOW, 24.0));
        MineFacts m = build(Fx.SG_MINES, s, sg(), List.of(alarm("1", co, "007", "2026-12-10 21:38:00", null, "x")), null).mines()
                .get(XINAN);
        assertThat(m.ongoing()).isEmpty();
    }

    @Test
    void 进行中_开关量文字按标准B2的0和1_不用测点自己写反的描述() {
        // 12-11：陕甘库一个不展示的矿有风门、烟雾的开 / 关描述写反了，读数照样按国家字典（接入细则补充：0、1 意义不可改）
        String door = code(GJH, "1002", "A11TX01");
        List<Sensor> s = List.of(switchSensor(GJH, "1002", "A11TX01", "风门", "1", "001", 1, NOW, "关", "开"));
        LiveAlarm l = build(Fx.SG_MINES, s, sg(), List.of(alarm("1", door, "001", "2026-12-10 21:30:00", null, "x")), null).mines()
                .get(GJH).ongoing().get(0);
        assertThat(l.text()).isEqualTo("开");
        assertThat(l.other()).isEqualTo("1");
        assertThat(SensorTypes.stateText("4002", "2")).isEqualTo("直流供电");
        assertThat(SensorTypes.stateText("0004", "1")).isNull();
        assertThat(SensorTypes.stateText("1001", "x")).isNull();
    }

    @Test
    void 进行中的报警哪怕很久以前开始也给() {
        String smoke = code(GJH, "1008", "0320408D");
        List<Sensor> s = List.of(sensor(GJH, "1008", "0320408D", "烟雾", null, "004", 128, NOW, null));
        DbSnapshot snap = build(Fx.SG_MINES, s, sg(), List.of(alarm("1", smoke, "004", "2026-11-01 08:00:00", null, "x")), null);
        assertThat(snap.mines().get(GJH).ongoing()).hasSize(1);
        assertThat(snap.mines().get(GJH).events()).hasSize(1);
    }

    // ---------------- 标校引起的报警（用户 12-11 定"标校不当报警"） ----------------

    @Test
    void 标校引起的_标校时段里的馈电异常和超限不算不列_今日报警不计() {
        String ch4 = code(XINAN, "0001", "A");
        List<Sensor> s = List.of(sensor(XINAN, "0001", "A", "回风甲烷", 0.02, null, 0, NOW, 1.0));
        List<Alarm> al = List.of(
                alarm("1", ch4, "007", "2026-12-10 10:52:12", "2026-12-10 10:55:34", "x"),
                alarm("2", ch4, "003", "2026-12-10 10:52:12", "2026-12-10 10:55:34", "x"), // 和标校分秒不差（天山俄矿 12-01 那样）
                alarm("3", ch4, "001", "2026-12-10 10:52:00", "2026-12-10 10:52:20", "x", 1.08), // 标校前 12 秒（标气先通上）
                alarm("4", ch4, "001", "2026-12-10 10:56:30", "2026-12-10 10:56:40", "x")); // 结束后 2 分钟内（读数还没回落）
        MineFacts m = build(Fx.SG_MINES, s, sg(), al, null).mines().get(XINAN);
        assertThat(m.events()).extracting(AlarmEvent::type).containsOnly("007");
        assertThat(m.ongoing()).isEmpty();
        assertThat(AlarmTally.day(m.events(), NOW).alarmToday()).isZero();
    }

    @Test
    void 标校引起的_正在标校时报的超限不算进行中() {
        String co = code(XINAN, "0004", "B");
        // 状态位是标校、实时表报警状态是超限（标气 500ppm）
        List<Sensor> s = List.of(sensor(XINAN, "0004", "B", "回风一氧化碳", 500.0, "001", 4, NOW, 24.0));
        List<Alarm> al = List.of(alarm("1", co, "007", "2026-12-10 21:38:00", null, "x"),
                alarm("2", co, "001", "2026-12-10 21:38:10", null, "x"));
        MineFacts m = build(Fx.SG_MINES, s, sg(), al, null).mines().get(XINAN);
        assertThat(m.ongoing()).isEmpty();
        assertThat(m.events()).extracting(AlarmEvent::type).containsOnly("007");
    }

    @Test
    void 标校引起的_标校完了2分钟还没恢复的_结束得比标校晚的_标校前就在报的_都照真报警() {
        String co = code(XINAN, "0004", "B");
        String ch4 = code(XINAN, "0001", "A");
        List<Sensor> s = List.of(sensor(XINAN, "0004", "B", "回风一氧化碳", 60.0, "001", 1, NOW, 24.0),
                sensor(XINAN, "0001", "A", "回风甲烷", 0.1, null, 0, NOW, 1.0));
        List<Alarm> al = List.of(
                alarm("1", co, "007", "2026-12-10 21:30:00", "2026-12-10 21:32:00", "x"),
                alarm("2", co, "001", "2026-12-10 21:31:00", null, "x"), // 标校里开始，21:34 以后还在超：真的
                alarm("3", ch4, "007", "2026-12-10 20:00:00", "2026-12-10 20:03:00", "x"),
                alarm("4", ch4, "001", "2026-12-10 20:02:00", "2026-12-10 20:10:00", "x"), // 结束得比标校时段晚：真的
                alarm("5", ch4, "001", "2026-12-10 19:50:00", "2026-12-10 20:01:00", "x")); // 标校前就开始了：真的
        MineFacts m = build(Fx.SG_MINES, s, sg(), al, null).mines().get(XINAN);
        assertThat(m.ongoing()).hasSize(1);
        assertThat(m.ongoing().get(0).event().sensor()).isEqualTo(co);
        assertThat(m.events().stream().filter(e -> "001".equals(e.type())).count()).isEqualTo(3);
        assertThat(AlarmTally.day(m.events(), NOW).alarmToday()).isEqualTo(3);
    }

    // ---------------- 没载入过的 ----------------

    @Test
    void 没载入过_22_报警没载入是null_实时没载入不算离线() {
        List<Sensor> s = List.of(sensor(GJH, "1008", "A", "烟雾", null, "004", 128, NOW, null));
        MineFacts m = build(Fx.SG_MINES, s, sg(), null, null).mines().get(GJH);
        assertThat(m.alarmsLoaded()).isFalse();
        assertThat(m.events()).isNull();
        assertThat(m.ongoing()).isNull();
        assertThat(m.gasBeforeOffline()).isNull();
        MineFacts r = build(Fx.SG_MINES, null, Map.of(), List.of(), null).mines().get(GJH);
        assertThat(r.realtimeLoaded()).isFalse();
        assertThat(r.offline()).isFalse(); // 不知道，不是离线
        assertThat(r.ongoing()).isNull(); // 没有实时表的报警状态，进行中算不出来
        assertThat(r.events()).isEmpty();
    }

    // ---------------- 分类 ----------------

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
        assertThat(rules.kindOf(GJH, "0044", "氨气")).isNull(); // 别的矿的 0044 不算甲烷
    }

    // ---------------- 曲线 ----------------

    private static StatBook stats(Rows.Stat... rows) {
        StatBook st = new StatBook();
        st.merge(List.of(rows));
        st.markLoaded();
        return st;
    }

    @Test
    void 曲线_去掉标校时段和结束后2分钟_没数据的小时是空() {
        String co = code(XINAN, "0004", "A16TX02");
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A16TX02", "回风CO", 0.0, null, 0, NOW, 24.0));
        StatBook st = stats(stat(co, "2026-12-10 10:00:00", 505), // 标校
                stat(co, "2026-12-10 10:05:00", 80), // 标校结束后 1 分钟还有残气（#17）
                stat(co, "2026-12-10 10:10:00", 3), stat(co, "2026-12-10 21:00:00", 61), stat(co, "2026-12-10 21:05:00", 289),
                stat(co, "2026-12-10 21:05:00", 100)); // 重复行取大的
        List<Alarm> a = List.of(alarm("1", co, "007", "2026-12-10 10:01:00", "2026-12-10 10:04:00", "x"));
        MineFacts m = build(Fx.SG_MINES, s, sg(), a, st).mines().get(XINAN);
        assertThat(m.coTrend()).hasSize(24);
        assertThat(m.coTrend().get(23)).isEqualTo(289.0);
        assertThat(m.coTrend().get(12)).isEqualTo(3.0); // 10 点那一小时：标校和残气那两段去掉了
        assertThat(m.coTrend().get(11)).isNull();
        assertThat(m.ch4Trend().subList(0, 23)).containsOnlyNulls();
        assertThat(m.ch4Trend().get(23)).isNull(); // 没有甲烷测点：当前小时也补不出来
    }

    @Test
    void 曲线_16_几个月前没结束的断线孤儿不能把整条曲线遮掉() {
        String co = code(XINAN, "0004", "A16TX02");
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A16TX02", "回风CO", 0.0, null, 0, NOW, 24.0));
        StatBook st = stats(stat(co, "2026-12-09 23:00:00", 289), stat(co, "2026-12-10 21:30:00", 5));
        List<Alarm> a = List.of(alarm("1", co, "004", "2026-03-01 08:00:00", null, "x"), // 断线孤儿
                alarm("2", co, "007", "2026-12-10 09:00:00", null, "x")); // 标校孤儿（12 小时前开始、没结束）
        MineFacts m = build(Fx.SG_MINES, s, sg(), a, st).mines().get(XINAN);
        assertThat(m.coTrend().get(1)).isEqualTo(289.0);
        assertThat(m.coTrend().get(23)).isEqualTo(5.0);
    }

    @Test
    void 曲线_真在断线的遮到现在() {
        String co = code(XINAN, "0004", "A16TX02");
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A16TX02", "回风CO", 0.0, "004", 128, NOW, 24.0));
        StatBook st = stats(stat(co, "2026-12-10 21:30:00", 999)); // 断线时的乱数
        List<Alarm> a = List.of(alarm("1", co, "004", "2026-12-10 21:20:00", null, "x"));
        MineFacts m = build(Fx.SG_MINES, s, sg(), a, st).mines().get(XINAN);
        assertThat(m.coTrend().get(23)).isNull(); // 断线测点也不算此刻最高值（不在线），当前小时没得补
    }

    @Test
    void 曲线_18_当前小时补上此刻最高值和超限峰值() {
        String co = code(XINAN, "0004", "A16TX02");
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A16TX02", "回风CO", 61.0, "001", 1, NOW, 24.0));
        StatBook st = stats(stat(co, "2026-12-10 20:30:00", 3)); // 21 点还没有统计
        MineFacts m = build(Fx.SG_MINES, s, sg(), List.of(), st).mines().get(XINAN);
        assertThat(m.coTrend().get(23)).isEqualTo(61.0);
        List<Alarm> a = List.of(alarm("1", co, "001", "2026-12-10 21:01:00", "2026-12-10 21:20:00", "x", 289.0));
        MineFacts m2 = build(Fx.SG_MINES, s, sg(), a, st).mines().get(XINAN);
        assertThat(m2.coTrend().get(23)).isEqualTo(289.0);
        assertThat(m2.coTrend().get(22)).isEqualTo(3.0);
    }

    @Test
    void 曲线_当前小时不认没结束的孤儿超限_也不认标校时触发的超限() {
        // 12-11 0 点连真库：新安 9 月、张双楼 5 月有没结束的 CO 超限（标校通气触发，峰值 500、503），当前小时被补成 500
        String co = code(XINAN, "0004", "A11TX03");
        String co2 = code(XINAN, "0004", "A16TX02");
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A11TX03", "皮带机头CO", 0.0, null, 0, NOW, 24.0),
                sensor(XINAN, "0004", "A16TX02", "回风CO", 0.0, null, 0, NOW, 24.0));
        StatBook st = stats(stat(co, "2026-12-10 21:10:00", 1), stat(co2, "2026-12-10 21:00:00", 505)); // 21 点那段是标校
        List<Alarm> a = List.of(alarm("1", co, "001", "2026-09-21 18:12:59", null, "x", 500.0), // 孤儿超限
                alarm("2", co2, "007", "2026-12-10 21:01:00", "2026-12-10 21:04:00", "x"),
                alarm("3", co2, "001", "2026-12-10 21:01:30", "2026-12-10 21:03:30", "x", 505.0)); // 标校触发的超限
        MineFacts m = build(Fx.SG_MINES, s, sg(), a, st).mines().get(XINAN);
        assertThat(m.coTrend().get(23)).isEqualTo(1.0);
        // 真在超限的（实时表报警状态对上）照样补进去
        List<Sensor> s2 = List.of(sensor(XINAN, "0004", "A11TX03", "皮带机头CO", 30.0, "001", 1, NOW, 24.0));
        List<Alarm> a2 = List.of(alarm("1", co, "001", "2026-12-10 20:50:00", null, "x", 61.0));
        MineFacts m2 = build(Fx.SG_MINES, s2, sg(), a2, st).mines().get(XINAN);
        assertThat(m2.coTrend().get(23)).isEqualTo(61.0);
    }

    @Test
    void 统计没补齐时曲线全是空_不是0() {
        List<Sensor> s = List.of(sensor(XINAN, "0004", "A16TX02", "回风CO", 0.0, null, 0, NOW, 24.0));
        MineFacts m = build(Fx.SG_MINES, s, sg(), List.of(), new StatBook()).mines().get(XINAN);
        assertThat(m.coTrend()).hasSize(24).containsOnlyNulls();
    }
}
