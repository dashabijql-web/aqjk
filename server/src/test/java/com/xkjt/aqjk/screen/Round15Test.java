package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmTally.Merge;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Dir;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 第十五轮（部署前审 3.1～3.12 的代码，docs/布局评审-Gemini-第十五轮.md）查出来的，一条一个：先照它说的次序复现，再改代码。
 * 方法名开头的 nXX 是存档里"逐条对照"的序号。
 */
class Round15Test extends CollectorTestBase {

    private static final String D = "2026-12-11 ";
    private static final String HAMI = "652201028630";
    private static final String WIND = code(GJH, "0002", "W1"), TEMP = code(GJH, "0003", "T1"), SMOKE = code(GJH, "1008", "Y1");

    private final RealtimeDetector det = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
    private final List<AlarmEvent> ycbj = new ArrayList<>();

    private static Sensor s(String code, Double v, int status, String at, Double max, Double min, String vt, String warn) {
        return new Sensor(code, code.substring(0, 12), "S1", Codes.typeFromCode(code), "位置" + code.substring(16), max, "", v, null, warn, status,
                t(D + at), null, null, min, null, null, null, vt);
    }

    private static Sensor ch4(String at, double v, int status) {
        return s(CH4, v, status, at, 1.0, null, "MN", null);
    }

    private static AlarmEvent alarm(String sensor, String type, String start, String end) {
        return new AlarmEvent(sensor + "|" + type + "|" + D + start, sensor.substring(0, 12), sensor, Codes.typeFromCode(sensor), null, type, t(D + start),
                end == null ? null : t(D + end), end != null, "地址", "%", null, null);
    }

    private void run(String now, Sensor... sensors) {
        run(now, Set.of(), sensors);
    }

    private void run(String now, Set<String> offline, Sensor... sensors) {
        Derived.saved(det.cycle(t(D + now), List.of(sensors), offline, ycbj, x -> null), t(D + now));
    }

    private List<Derived> active() {
        return det.current().stream().filter(d -> d.active).toList();
    }

    // ================= 用户 12-12 定：哈密的标校记录结束后 4 分钟内 =================

    /** 12-09 哈密"42205采面回风一氧化碳"的真数据：矿上标校 11:08:56～11:11:52，实时晚近 3 分钟；11:15:36 标校位没了、读数还是 141 */
    @Test
    void 哈密标校记录结束4分钟内的实时超限当标校残留_别的矿照旧判_过了4分钟照判() {
        for (String mine : List.of(HAMI, GJH)) {
            String co = code(mine, "0004", "A37");
            RealtimeDetector d = new RealtimeDetector("xj", Fx.rules(), DetectProperties.defaults());
            List<AlarmEvent> cal = List.of(alarm(co, "007", "11:08:56", "11:11:52"));
            Object[][] real = { { "11:13:36", 502.0, 4 }, { "11:14:36", 141.0, 4 }, { "11:15:36", 141.0, 0 }, { "11:16:36", 0.0, 0 } };
            for (Object[] r : real)
                d.cycle(t(D + r[0]).plusSeconds(5), List.of(s(co, (Double) r[1], (Integer) r[2], (String) r[0], 24.0, null, "MN", null)), Set.of(), cal, x -> null);
            if (mine.equals(HAMI)) assertThat(d.current()).isEmpty();
            else assertThat(d.current()).as("别的矿：标校只认实时状态位，前后不留余量").hasSize(1);
        }
        String co = code(HAMI, "0004", "A37");
        RealtimeDetector d = new RealtimeDetector("xj", Fx.rules(), DetectProperties.defaults());
        List<AlarmEvent> cal = List.of(alarm(co, "007", "11:08:56", "11:11:52"));
        d.cycle(t(D + "11:11:45"), List.of(s(co, 141.0, 0, "11:11:40", 24.0, null, "MN", null)), Set.of(), cal, x -> null);
        assertThat(d.current()).as("标校记录结束以前的读数照判（只放宽结束以后的）").hasSize(1);
        RealtimeDetector d2 = new RealtimeDetector("xj", Fx.rules(), DetectProperties.defaults());
        d2.cycle(t(D + "11:15:58"), List.of(s(co, 141.0, 0, "11:15:53", 24.0, null, "MN", null)), Set.of(), cal, x -> null);
        assertThat(d2.current()).as("过了 4 分钟照判").hasSize(1);
    }

    // ================= 1 实时判定器 =================

    @Test
    void n01_只靠状态位的结束3分钟内读数真超限_另开一条_不来回开关() {
        run("10:00:05", ch4("10:00:00", 0.5, Codes.ST_OVER));
        run("10:01:05", ch4("10:01:00", 0.5, Codes.ST_OVER));
        run("10:02:05", ch4("10:02:00", 0.5, 0));
        assertThat(det.current()).singleElement().satisfies(d -> assertThat(d.closeReason).isEqualTo("VALUE_RECOVERED"));
        for (int i = 0; i < 6; i++) run("10:03:" + (i < 1 ? "05" : i + "5"), ch4("10:03:00", 1.5, 0)); // 同一条读数，每 10 秒看一次
        assertThat(active()).singleElement().satisfies(d -> {
            assertThat(d.dir).isEqualTo(Dir.HIGH);
            assertThat(d.repeat).isEqualTo(1);
            assertThat(d.start).isEqualTo(t(D + "10:03:00"));
        });
    }

    @Test
    void n02_超上限恢复3分钟内又低于下限_另开一条() {
        run("10:00:05", s(WIND, 6.5, 0, "10:00:00", 6.0, 0.25, "MN", null));
        run("10:01:05", s(WIND, 3.0, 0, "10:01:00", 6.0, 0.25, "MN", null));
        for (int i = 0; i < 4; i++) run("10:02:" + i + "5", s(WIND, 0.1, 0, "10:02:00", 6.0, 0.25, "MN", null));
        assertThat(active()).singleElement().satisfies(d -> {
            assertThat(d.dir).isEqualTo(Dir.LOW);
            assertThat(d.repeat).isEqualTo(1);
        });
    }

    @Test
    void n03_对上的那条恢复了_矿上结束100秒后又超一下矿上没报_新开一条不接着隐藏的() {
        run("10:00:05", ch4("10:00:00", 1.5, 0));
        ycbj.add(alarm(CH4, "001", "10:00:20", null));
        run("10:00:25", ch4("10:00:00", 1.5, 0));
        assertThat(active()).singleElement().satisfies(d -> assertThat(d.ycbj).isEqualTo(Ycbj.MERGED));
        ycbj.set(0, alarm(CH4, "001", "10:00:20", "10:01:00"));
        run("10:01:05", ch4("10:01:00", 0.2, 0));
        run("10:02:45", ch4("10:02:40", 1.8, 0));
        assertThat(active()).as("这一轮就要看得到").singleElement().satisfies(d -> {
            assertThat(d.unmatched()).isTrue();
            assertThat(d.start).isEqualTo(t(D + "10:02:40"));
        });
        run("10:03:05", ch4("10:03:00", 0.2, 0)); // 只超了一个点
        assertThat(det.current()).anyMatch(d -> d.unmatched() && d.start.equals(t(D + "10:02:40")));
    }

    @Test
    void n04_矿的钟比库快100秒130秒_矿上正报着的不另开_先判出来的照样对得上_不误收() {
        for (int fast : new int[] { 100, 130 }) {
            LocalDateTime now = t(D + "10:00:00");
            String at = DbTime.fmt(now.plusSeconds(fast)).substring(11);
            List<AlarmEvent> open = List.of(alarm(CH4, "001", at, null));
            RealtimeDetector a = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
            a.cycle(now, List.of(ch4(at, 1.5, 0)), Set.of(), open, x -> null);
            assertThat(a.current()).as("快 %d 秒，矿上正报着", fast).isEmpty();

            RealtimeDetector b = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
            b.cycle(now, List.of(ch4(at, 1.5, 0)), Set.of(), List.of(), x -> null);
            b.cycle(now.plusSeconds(10), List.of(ch4(at, 1.5, 0)), Set.of(), open, x -> null);
            b.cycle(now.plusSeconds(20), List.of(ch4(at, 1.5, 0)), Set.of(), open, x -> null);
            assertThat(b.current()).as("快 %d 秒，平台先判出", fast).singleElement().satisfies(d -> {
                assertThat(d.ycbj).isEqualTo(Ycbj.MERGED);
                assertThat(d.active).isTrue();
            });
        }
    }

    @Test
    void n05_矿离线收了尾_恢复时测点还是离线前那条读数_不拿它重开_来了新读数再开_编号不一样() {
        run("10:00:05", ch4("10:00:00", 1.5, 0));
        String uid = active().get(0).uid;
        for (int m = 1; m <= 9; m++) run("10:0" + m + ":05", ch4("10:00:00", 1.5, 0));
        run("10:11:05", Set.of(GJH), ch4("10:00:00", 1.5, 0));
        run("10:11:15", Set.of(GJH), ch4("10:00:00", 1.5, 0));
        run("10:12:05", ch4("10:00:00", 1.5, 0)); // 同矿别的测点先传上来
        assertThat(active()).isEmpty();
        run("10:13:05", ch4("10:13:00", 1.5, 0));
        assertThat(active()).singleElement().satisfies(d -> assertThat(d.uid).isNotEqualTo(uid));
    }

    @Test
    void n06_测点闪失两轮又带着同一条读数回来_不出现两条一样编号的() {
        run("10:00:05", ch4("10:00:00", 1.5, 0));
        run("10:00:15");
        run("10:00:25");
        run("10:00:35", ch4("10:00:00", 1.5, 0));
        assertThat(det.current().stream().map(d -> d.uid).distinct().count()).isEqualTo(det.current().size());
        run("10:01:05", ch4("10:01:00", 1.5, 0));
        assertThat(active()).singleElement().satisfies(d -> assertThat(d.start).isEqualTo(t(D + "10:01:00")));
    }

    @Test
    void n07_只靠状态位的_矿离线恢复后_从新读数重新数() {
        Sensor a = s(SMOKE, null, Codes.ST_OVER, "10:00:00", null, null, "KG", null), b = s(SMOKE, null, Codes.ST_OVER, "10:01:00", null, null, "KG", null);
        run("10:00:05", a);
        run("10:01:05", b);
        assertThat(active()).hasSize(1);
        run("10:12:05", Set.of(GJH), b);
        run("10:13:05", s(SMOKE, null, Codes.ST_OVER, "10:13:00", null, null, "KG", null));
        run("10:14:05", s(SMOKE, null, Codes.ST_OVER, "10:14:00", null, null, "KG", null));
        assertThat(active()).singleElement().satisfies(d -> assertThat(d.start).isEqualTo(t(D + "10:13:00")));
    }

    @Test
    void n08_报着的时候测点改了属性_不再判它也要收尾() {
        run("10:00:05", ch4("10:00:00", 1.5, 0));
        run("10:01:05", s(CH4, 1.5, 0, "10:01:00", 1.0, null, null, null)); // 值类型变空了
        assertThat(det.current()).singleElement().satisfies(d -> assertThat(d.closeReason).isEqualTo("RULE_CHANGED"));
    }

    @Test
    void n09_实时表报警状态卡在断线上_断线早结束了_真超限照判() {
        ycbj.add(alarm(CH4, "004", "08:00:00", "08:10:00"));
        run("10:00:05", s(CH4, 1.5, 0, "10:00:00", 1.0, null, "MN", Codes.T_BREAK));
        assertThat(active()).hasSize(1);
        RealtimeDetector d2 = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
        d2.cycle(t(D + "10:00:05"), List.of(s(CH4, 1.5, 0, "10:00:00", 1.0, null, "MN", Codes.T_BREAK)), Set.of(),
                List.of(alarm(CH4, "004", "08:00:00", null)), x -> null);
        assertThat(d2.current()).as("断线真在报着的照旧不判").isEmpty();
    }

    // ================= 重启、对账把另开的那条并错 =================

    @Test
    void n10_矿上只报了10秒就结束_100秒后读数还超另开的_重启和对账都不拿那条短的来对() {
        src.full.add(Fx.alarm("9001", CH4, Codes.T_OVER, D + "10:00:50", D + "10:01:00", D + "10:01:05"));
        reading(D + "10:01:05", D + "10:01:00", 1.5);
        DbCollector c = collector();
        c.realtimeCycle();
        assertThat(rows()).isEmpty();
        reading(D + "10:02:45", D + "10:02:40", 1.5);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "PENDING"));
        reading(D + "10:03:05", D + "10:03:00", 1.5);
        DbCollector c2 = collector(); // 重启
        c2.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "PENDING"));
        reading(D + "10:04:35", D + "10:04:30", 0.2);
        c2.realtimeCycle();
        reading(D + "10:30:05", D + "10:30:00", 0.2);
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
        DbCollector c3 = collector();
        c3.realtimeCycle();
        reading(D + "10:31:05", D + "10:31:00", 0.2);
        c3.realtimeCycle();
        c3.reconcile();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "UNREPORTED").containsEntry("state", "ENDED"));
    }

    @Test
    void n11_矿上漏传一条长的第二天补传_开始早得多也对得上_没结束的老孤儿不拿来对() {
        reading(D + "10:00:30", D + "10:00:20", 1.5);
        DbCollector c = collector();
        c.realtimeCycle();
        reading(D + "10:02:30", D + "10:02:20", 0.2);
        c.realtimeCycle();
        reading(D + "10:10:30", D + "10:10:20", 0.2);
        c.realtimeCycle();
        src.full.add(Fx.alarm("8001", CH4, Codes.T_OVER, "2026-11-20 08:00:00", null, "2026-11-20 08:00:05")); // 几周前没结束的孤儿
        c.reconcile();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "UNREPORTED"));
        src.full.add(Fx.alarm("9001", CH4, Codes.T_OVER, D + "09:50:00", D + "10:02:00", "2026-12-12 09:00:00"));
        c.reconcile();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "LATE_MERGED"));
    }

    // ================= 2 统计判定器 =================

    @Test
    void n12_平台那条已经对上矿上的_两分半后统计又判出矿上没报的_另开_不并进隐藏的那条() {
        DbCollector c = collector();
        reading(D + "10:00:30", D + "10:00:00", 1.2);
        c.realtimeCycle();
        c.statsCycle();
        src.changes.add(Fx.alarm("9001", CH4, Codes.T_OVER, D + "10:00:10", D + "10:00:30", D + "10:00:35"));
        reading(D + "10:00:50", D + "10:00:45", 0.2);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "MERGED"));
        reading(D + "10:10:00", D + "10:09:50", 0.2);
        store.saveWatermark("sg", src.dbNow(), 0, null, 0);
        src.full.addAll(src.changes);
        DbCollector c2 = collector();
        c2.realtimeCycle();
        c2.statsCycle();
        src.stats.add(stat(D + "10:00:00", D + "10:03:00", 2.5));
        c2.statsCycle();
        assertThat(rows()).hasSize(2).anySatisfy(x -> assertThat(x).containsEntry("source_kind", "STAT_EXTREME").containsEntry("peak_value", 2.5)
                .containsEntry("ycbj_match_state", "UNREPORTED"));
    }

    @Test
    void n13_统计里先低于下限两分钟内又超上限_两条都判出() {
        StatDetector st = new StatDetector("sg", Fx.rules(), DetectProperties.defaults());
        Sensor wind = s(WIND, 3.0, 0, "10:20:00", 6.0, 0.25, "MN", null);
        List<Derived> out = st.cycle(t(D + "10:20:00"), List.of(
                new Stat(WIND, GJH, t(D + "10:00:00"), t(D + "10:05:00"), 6.4, t(D + "10:02:30"), 0.1, t(D + "10:01:00"), 3.0)), Map.of(WIND, wind),
                List.of(), new StatDetector.Lookup() {
                    @Override
                    public List<Reading> readings(String sensor, LocalDateTime from, LocalDateTime to) {
                        return List.of();
                    }

                    @Override
                    public List<Derived> nearby(String sensor, LocalDateTime from, LocalDateTime to) {
                        return List.of();
                    }
                });
        assertThat(out).extracting(d -> d.dir).containsExactlyInAnyOrder(Dir.HIGH, Dir.LOW);
    }

    @Test
    void n14_报警增量取不到的时候_统计先不判_实时照判但不说矿上没传_恢复后对上() {
        DbCollector c = collector();
        reading(D + "10:00:30", D + "10:00:20", 0.2);
        c.realtimeCycle();
        c.statsCycle();
        src.alarmError = new DbException("sg", DbException.Kind.TIMEOUT, "超时");
        src.stats.add(stat(D + "09:50:00", D + "09:52:00", 1.6)); // 其实是标校（下面 09:51 那条），这会儿还没取到
        for (int i = 0; i < 16; i++) { // 4 分钟
            String at = DbTime.fmt(t(D + "10:00:45").plusSeconds(15L * i));
            reading(at, at, 1.5);
            c.realtimeCycle();
        }
        c.statsCycle();
        assertThat(rows()).as("矿上报没报不知道：读数超着照样上屏，但别说矿上没传；统计等报警取到了再判").singleElement()
                .satisfies(x -> assertThat(x).containsEntry("source_kind", "REALTIME_VALUE").containsEntry("ycbj_match_state", "PENDING"));
        assertThat(snap.get().mines().get(GJH).ongoing()).hasSize(1);

        src.alarmError = null;
        src.changes.add(Fx.alarm("9001", CH4, Codes.T_OVER, D + "10:00:40", null, D + "10:00:45"));
        src.changes.add(Fx.alarm("9002", CH4, Codes.T_CALIBRATE, D + "09:51:00", D + "09:53:00", D + "09:53:05"));
        reading(D + "10:05:30", D + "10:05:25", 1.5);
        c.realtimeCycle();
        c.statsCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("ycbj_match_state", "MERGED"));
    }

    @Test
    void n15_本机库里已经对上的_旧对象晚写回来不退成没对上() {
        Derived d = new Derived("RT|" + CH4 + "|HIGH|" + D + "10:00:00", "sg", GJH, CH4, "0001", Codes.T_OVER, Dir.HIGH, SensorKind.CH4, t(D + "10:00:00"),
                t(D + "10:00:00"));
        d.lastSeen = d.end = t(D + "10:01:00");
        d.active = false;
        d.closeReason = "VALUE_RECOVERED";
        d.ycbj = Ycbj.UNREPORTED;
        d.peak = 1.2;
        store.save(List.of(d), 1);
        Derived late = store.loadSince("sg", t(D + "00:00:00"), Fx.rules()).get(0);
        late.ycbj = Ycbj.LATE_MERGED;
        late.matchedKey = "K";
        late.matchedAt = t(D + "10:30:00");
        store.save(List.of(late), 2);
        d.peak = 1.9; // 老对象补了峰值，上次没写成，现在才写
        store.save(List.of(d), 3);
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("peak_value", 1.9).containsEntry("ycbj_match_state", "LATE_MERGED")
                .containsEntry("matched_ycbj_key", "K"));
    }

    // ================= 3 停机补算 =================

    @Test
    void n16_补算到一半_跨段的历史报警不上屏_补完此刻还超着的才上() {
        ArrayDeque<Runnable> queue = new ArrayDeque<>();
        store.saveWatermark("sg", t(D + "09:00:30"), 0, null, 0);
        minutes(D + "08:26:00", D + "09:05:00", 0.2);
        minutes(D + "09:05:00", D + "09:07:00", 1.5); // 段在 09:05:30 切开
        minutes(D + "09:07:00", D + "10:00:00", 0.2);
        src.full.add(Fx.alarm("9001", CH4, Codes.T_OVER, D + "09:05:40", D + "09:07:00", D + "09:07:05")); // 矿上 40 秒后就报了
        reading(D + "10:00:30", D + "10:00:20", 0.2);
        DbCollector c = collector(queue::add);
        c.realtimeCycle();
        List<Integer> ongoing = new ArrayList<>();
        while (!queue.isEmpty()) {
            queue.poll().run();
            c.realtimeCycle(); // 段与段之间实时一轮照常出快照
            ongoing.add(snap.get().mines().get(GJH).ongoing().size());
        }
        assertThat(ongoing).hasSizeGreaterThan(10).containsOnly(0);

        reading(D + "10:02:00", D + "10:01:55", 1.5);
        c.realtimeCycle();
        assertThat(snap.get().mines().get(GJH).ongoing()).hasSize(1);
    }

    @Test
    void n16b_补算中途出错等着重试的时候_回放到一半的也不上屏() {
        store.saveWatermark("sg", t(D + "09:00:30"), 0, null, 0);
        minutes(D + "08:26:00", D + "09:20:00", 0.2);
        minutes(D + "09:20:00", D + "09:40:00", 1.5);
        minutes(D + "09:40:00", D + "10:00:00", 0.2);
        src.failMonitorFrom = t(D + "09:30:00");
        reading(D + "10:00:30", D + "10:00:20", 0.2);
        DbCollector c = collector();
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("state", "ACTIVE"));
        assertThat(snap.get().mines().get(GJH).ongoing()).isEmpty();
    }

    @Test
    void n17_重启前刚判出的_日表缺了那条读数_别的测点带着扫一遍时不拿更早的正常读数收它() {
        DbCollector c = collector();
        reading(D + "10:00:30", D + "10:00:20", 0.2);
        c.realtimeCycle();
        reading(D + "10:00:50", D + "10:00:45", 0.3);
        c.realtimeCycle();
        reading(D + "10:01:10", D + "10:01:05", 1.5);
        c.realtimeCycle();
        src.monitor.removeIf(m -> m.time().equals(t(D + "10:01:05"))); // 日表里没有这条
        for (int i = 0; i < 60; i++) src.monitor.add(new Monitor(TEMP, t(D + "10:01:10").plusSeconds(10L * i), 0, "20"));
        minutes(D + "10:02:05", D + "10:30:00", 1.5);
        reading(D + "10:30:10", D + "10:30:05", 1.5);
        src.sensors.add(s(TEMP, 20.0, 0, "10:30:00", 30.0, null, "MN", null));
        collector().realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", D + "10:01:05").containsEntry("repeat_count", 1)
                .containsEntry("state", "ACTIVE"));
    }

    @Test
    void n18_温度报着断了线收了尾就重启_补算重新喂到最后那条超限的_不又开一条() {
        Sensor hot1 = s(TEMP, 35.0, 0, "10:00:20", 30.0, null, "MN", null), hot2 = s(TEMP, 35.0, 0, "10:01:20", 30.0, null, "MN", null),
                cut = s(TEMP, 0.0, Codes.ST_SENSOR_FAULT, "10:01:25", 30.0, null, "MN", null);
        DbCollector c = collector();
        String[] at = { "10:00:30", "10:01:22", "10:01:28" };
        Sensor[] seq = { hot1, hot2, cut };
        for (int i = 0; i < 3; i++) {
            reading(D + at[i], D + "09:59:00", 0.2);
            src.last.put(GJH, t(D + at[i]));
            src.sensors.add(seq[i]);
            c.realtimeCycle();
        }
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("close_reason", "SENSOR_FAULT").containsEntry("end_time", D + "10:01:20"));
        src.monitor.add(new Monitor(TEMP, t(D + "10:00:20"), 0, "35"));
        src.monitor.add(new Monitor(TEMP, t(D + "10:01:20"), 0, "35"));
        for (int m = 2; m < 30; m++) src.monitor.add(new Monitor(TEMP, t(D + "10:00:25").plusMinutes(m), Codes.ST_SENSOR_FAULT, "0"));
        reading(D + "10:30:10", D + "10:30:05", 0.2);
        src.sensors.add(s(TEMP, 0.0, Codes.ST_SENSOR_FAULT, "10:30:00", 30.0, null, "MN", null));
        collector().realtimeCycle();
        assertThat(rows()).hasSize(1);
    }

    @Test
    void n19_日表补完_统计还在一段段补的时候_实时已经接着判() {
        ArrayDeque<Runnable> queue = new ArrayDeque<>();
        store.saveWatermark("sg", t(D + "04:00:30"), 0, null, 0);
        reading(D + "10:00:30", D + "10:00:20", 0.2);
        DbCollector c = collector(queue::add);
        c.realtimeCycle();
        while (src.calls.stream().noneMatch(x -> x.startsWith("stats "))) queue.poll().run(); // 日表补完，统计刚取了第一段
        reading(D + "10:00:40", D + "10:00:38", 1.5);
        c.realtimeCycle();
        assertThat(queue).as("统计还没补完").isNotEmpty();
        assertThat(snap.get().mines().get(GJH).ongoing()).hasSize(1);
    }

    @Test
    void n20_停了4小时_补到一半超时重试_前半段的统计也要补判() {
        store.saveWatermark("sg", t(D + "06:00:30"), 0, null, 0);
        src.stats.add(stat(D + "06:20:00", D + "06:22:00", 1.6));
        src.failMonitorFrom = t(D + "08:30:00");
        reading(D + "10:00:30", D + "10:00:20", 0.2);
        DbCollector c = collector();
        c.realtimeCycle();
        src.failMonitorFrom = null;
        reading(D + "10:01:40", D + "10:01:35", 0.2);
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("start_time", D + "06:22:00").containsEntry("source_kind", "STAT_EXTREME"));
    }

    // ================= 4 写本机库 =================

    private static Derived fresh(String sensor, String start) {
        Derived d = new Derived("RT|" + sensor + "|HIGH|" + start, "sg", sensor.substring(0, 12), sensor, "0001", Codes.T_OVER, Dir.HIGH, null, t(start), t(start));
        d.lastSeen = t(start);
        d.peak = 1.5;
        return d;
    }

    @Test
    void n21_一批里有一条违反约束的_别的照样写进去_下一轮不再连累() {
        Derived bad = new Derived("RT|X|HIGH|1", "sg", "123", "X", "0001", Codes.T_OVER, Dir.HIGH, null, t(D + "10:00:00"), t(D + "10:00:00")); // 矿编码不是 12 位
        Derived a = fresh(CH4, D + "10:00:00"), b = fresh(code(XINAN, "0001", "B1"), D + "10:00:10");
        store.save(List.of(a, bad, b), 1);
        assertThat(rows()).extracting(x -> x.get("event_uid")).containsExactly(a.uid, b.uid);
        assertThat(bad.id).isNull();
        assertThat(b.id).isNotNull();
    }

    @Test
    void n22_整批没写成_内存里不留假的库编号() {
        // 第一条写得下、第二条（说明文字特别长）写到一半磁盘满
        Derived a = fresh(CH4, D + "10:00:00"), b = fresh(code(XINAN, "0001", "B1"), D + "10:00:10");
        b.address = "长".repeat(400_000);
        Long pages = local.jdbc().queryForObject("PRAGMA page_count", Long.class);
        local.jdbc().queryForObject("PRAGMA max_page_count = " + (pages + 8), Long.class);
        assertThatThrownBy(() -> store.save(List.of(a, b), 1)).isInstanceOf(RuntimeException.class); // SQLite 磁盘满时自己先回滚了
        assertThat(rows()).isEmpty();
        assertThat(a.id).isNull();
        local.jdbc().queryForObject("PRAGMA max_page_count = 1000000", Long.class);
        store.save(List.of(a, b), 2);
        assertThat(rows()).extracting(x -> ((Number) x.get("id")).longValue()).containsExactly(a.id, b.id);
    }

    // ================= 7、8 进行中、列表 =================

    @Test
    void n23_平台判的持续两天多刚恢复_进最近恢复() {
        Derived d = fresh(CH4, "2026-12-09 01:00:00");
        d.ycbj = Ycbj.UNREPORTED;
        store.save(List.of(d), 1);
        reading(D + "10:00:30", D + "10:00:20", 0.2);
        DbCollector c = collector();
        c.realtimeCycle();
        assertThat(rows()).singleElement().satisfies(x -> assertThat(x).containsEntry("state", "ENDED"));
        clock.plus(Duration.ofMinutes(10));
        c.realtimeCycle();
        c.reconcile();
        assertThat(snap.get().mines().get(GJH).events()).anyMatch(e -> e.key().equals(d.uid) && e.ended());
    }

    @Test
    void n24_低于下限的和馈电异常合成一行_读数不被馈电异常的0改掉() {
        String o2 = code(GJH, "0012", "O1");
        AlarmEvent feed = new AlarmEvent("a", GJH, o2, "0012", null, "003", t(D + "10:00:00"), t(D + "10:00:30"), true, "", "%", 0.0, 18.5);
        AlarmEvent low = new AlarmEvent("b", GJH, o2, "0012", null, "001", t(D + "10:01:00"), t(D + "10:02:00"), true, "", "%", 17.5, 18.5,
                AlarmEvent.MINE, null, 1, false, false, null, true);
        Incidents in = new Incidents(List.of(feed, low), List.of(), t(D + "12:00:00"), new Merge(Duration.ofMinutes(3), false));
        assertThat(in.ended()).singleElement().satisfies(e -> assertThat(e.peak()).isEqualTo(17.5));
    }

    @Test
    void n25_同一时刻的超限和断线_超限并进正在报的那行_断线不凭空消失() {
        AlarmEvent a = alarm(CH4, "001", "10:00:00", "10:01:00"), b = alarm(CH4, "004", "10:00:00", "10:01:00"), now = alarm(CH4, "001", "10:02:00", null);
        Incidents in = new Incidents(List.of(a, b, now), List.of(new MineFacts.LiveAlarm(now, List.of(), 1.5, null, null, false, null, null)), t(D + "10:03:00"),
                new Merge(Duration.ofMinutes(3), false));
        assertThat(in.repeatOf(now).times()).isEqualTo(2);
        assertThat(in.ended()).singleElement().satisfies(e -> assertThat(e.main().type()).isEqualTo("004"));
        // 并给超限的断线结束得更晚：这一行的结束跟着它
        Incidents in2 = new Incidents(List.of(a, alarm(CH4, "004", "10:00:00", "10:05:00")), List.of(), t(D + "12:00:00"), new Merge(Duration.ofMinutes(3), false));
        assertThat(in2.ended()).singleElement().satisfies(e -> assertThat(e.end()).isEqualTo(t(D + "10:05:00")));
    }

    @Test
    void n26_统计判出的甲烷超限排在40条以外_一小时内的照给() {
        String co = code(XINAN, "0004", "C1");
        List<AlarmEvent> es = new ArrayList<>();
        for (int i = 0; i < 45; i++) es.add(alarm(code(XINAN, "0001", "Z" + i), "004", "11:%02d:00".formatted(i), "11:%02d:30".formatted(i)));
        for (String[] x : new String[][] { { "10:50:00", "true" }, { "10:10:00", "true" }, { "10:52:00", "false" } })
            es.add(new AlarmEvent("STAT|" + co + x[0], XINAN, co + x[0], "0004", SensorKind.CO, "001", t(D + x[0]), t(D + x[0]), true, "", "ppm", 40.0, 24.0,
                    AlarmEvent.STAT, "STAT_POINT", 1, true, Boolean.parseBoolean(x[1]), null, false));
        DbSnapshot.Part ok = DbSnapshot.Part.NEVER.ok(java.time.Instant.now());
        LocalDateTime now = t(D + "11:46:00");
        Map<String, LocalDateTime> seen = Map.of(XINAN, now, GJH, now);
        DbSnapshot d = new SnapshotBuilder(Fx.rules(), CollectProperties.defaults()).build(new SnapshotBuilder.Input("sg", "陕甘库", 1, java.time.Instant.now(), now,
                Fx.SG_MINES, List.of(), seen, seen, es, new StatBook(), ok, ok, ok, ok));
        List<ScreenView.AlarmRow> rows = new ScreenProjector(() -> List.of(d), ScreenProjectorTest.PROPS).build(List.of(d), Set.of(XINAN)).alarms();
        assertThat(rows).hasSize(41);
        assertThat(rows.get(40).id()).as("一小时内、矿上没传的才补；一小时前的、对上了的不补").isEqualTo("STAT|" + co + "10:50:00");
    }

    @Test
    void n27_甲烷报着_读数半小时没更新了_此刻读数不可信_给峰值() {
        reading(D + "10:00:30", D + "10:00:20", 1.5);
        DbCollector c = collector();
        c.realtimeCycle();
        for (int m = 1; m <= 32; m++) { // 同矿别的测点在传，这个测点停了
            clock.plus(Duration.ofMinutes(1));
            src.last.replaceAll((k, v) -> src.dbNow());
            c.realtimeCycle();
        }
        assertThat(snap.get().mines().get(GJH).ongoing()).singleElement().satisfies(a -> assertThat(a.readingLost()).isTrue());
    }

    @Test
    void n27b_矿上报着的也一样() {
        LocalDateTime now = t(D + "12:00:00");
        Map<String, LocalDateTime> seen = Map.of(XINAN, now, GJH, now);
        DbSnapshot.Part ok = DbSnapshot.Part.NEVER.ok(java.time.Instant.now());
        for (String at : new String[] { "11:20:00", "11:59:00" }) {
            DbSnapshot d = new SnapshotBuilder(Fx.rules(), CollectProperties.defaults()).build(new SnapshotBuilder.Input("sg", "陕甘库", 1, java.time.Instant.now(),
                    now, Fx.SG_MINES, List.of(s(CH4, 1.5, Codes.ST_OVER, at, 1.0, null, "MN", "001")), seen, seen, List.of(alarm(CH4, "001", "11:10:00", null)),
                    new StatBook(), ok, ok, ok, ok));
            assertThat(d.mines().get(GJH).ongoing()).singleElement().satisfies(a -> assertThat(a.readingLost()).isEqualTo(at.equals("11:20:00")));
        }
    }

    @Test
    void n28_一大批候选查日表太慢_超过时限先停_下一轮接着判_内存里看到过故障位的不用查() {
        DbCollector c = collector();
        reading(D + "10:00:30", D + "10:00:20", 0.2);
        c.realtimeCycle();
        c.statsCycle();
        for (int i = 0; i < 5; i++) src.stats.add(stat(D + "09:%02d:00".formatted(20 + i * 5), D + "09:%02d:30".formatted(20 + i * 5), 1.6));
        src.readingCost = Duration.ofSeconds(4); // 一次 4 秒：第 2 次以后就超过 6 秒了
        c.statsCycle();
        assertThat(rows()).hasSize(2);
        clock.plus(Duration.ofSeconds(10));
        c.realtimeCycle();
        c.statsCycle();
        assertThat(rows()).hasSize(4);
        clock.plus(Duration.ofSeconds(10));
        c.realtimeCycle();
        c.statsCycle();
        assertThat(rows()).hasSize(5);

        // 内存里看到过它在那段带着故障位
        src.readingCost = Duration.ZERO;
        reading(D + "10:10:30", D + "10:10:20", 0.0, Codes.ST_SENSOR_FAULT);
        c.realtimeCycle();
        reading(D + "10:11:30", D + "10:11:20", 0.2);
        c.realtimeCycle();
        src.stats.add(stat(D + "10:10:00", D + "10:12:30", 1.9));
        reading(D + "10:16:30", D + "10:16:20", 0.2);
        long before = src.calls.stream().filter(x -> x.startsWith("readings ")).count();
        c.realtimeCycle();
        c.statsCycle();
        assertThat(src.calls.stream().filter(x -> x.startsWith("readings ")).count()).isEqualTo(before);
        assertThat(rows()).hasSize(5);
    }
}
