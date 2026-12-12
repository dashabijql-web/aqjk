package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;
import com.xkjt.aqjk.screen.RealtimeDetector.Dir;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 实时值判报警（计划"实时值判出的报警也算"3.5）：口径是第十四轮"用户的决定"。 */
class RealtimeDetectorTest {

    private static final String CH4 = code(GJH, "0001", "A1");
    private static final String TEMP = code(GJH, "0003", "T1");
    private static final String O2 = code(GJH, "0012", "O1");
    private static final String SMOKE = code(GJH, "1008", "Y1");
    private static final String FAN = code(GJH, "1001", "F1");

    private final RealtimeDetector det = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
    private final List<AlarmEvent> ycbj = new ArrayList<>();
    private LocalDateTime calSince;

    // ------------------------------------------------------------------ 造数

    /** 甲烷：报警值 1.0、解除值 0.8 */
    private static Sensor ch4(String time, double v, int status) {
        return s(CH4, "0001", "回风巷甲烷", v, status, time, 1.0, null, 0.8, null, "MN", null);
    }

    private static Sensor s(String code, String type, String addr, Double v, int status, String time, Double max, Double min, Double disMax,
            Double disMin, String vt, String warn) {
        return new Sensor(code, GJH, GJH + "-S1", type, addr, max, "%", v, null, warn, status, t(time), null, null, min, disMax, disMin, null, vt);
    }

    private List<Derived> run(String now, Sensor... sensors) {
        return run(now, Set.of(), sensors);
    }

    private List<Derived> run(String now, Set<String> offline, Sensor... sensors) {
        List<Derived> dirty = det.cycle(t(now), List.of(sensors), offline, ycbj, x -> calSince);
        Derived.saved(dirty, t(now));
        return dirty;
    }

    private Derived only() {
        assertThat(det.current()).hasSize(1);
        return det.current().get(0);
    }

    private static AlarmEvent ycbj(String sensor, String type, String start, String end) {
        return new AlarmEvent(sensor + "|" + type + "|" + start, GJH, sensor, Codes.typeFromCode(sensor), null, type, t(start),
                end == null ? null : t(end), end != null, "地址", "%", null, null);
    }

    // ------------------------------------------------------------------ 读数超报警值

    @Test
    void 甲烷超报警值_开一条_峰值跟着涨_回到解除值以下结束() {
        assertThat(run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 0.5, 0))).isEmpty();
        List<Derived> w = run("2026-12-11 10:01:05", ch4("2026-12-11 10:01:00", 1.0, 0)); // 等于报警值就算（≥）
        assertThat(w).hasSize(1);
        Derived d = only();
        assertThat(d.uid).isEqualTo("RT|" + CH4 + "|HIGH|2026-12-11 10:01:00");
        assertThat(d.sourceKind()).isEqualTo("REALTIME_VALUE");
        assertThat(d.alarmType).isEqualTo(Codes.T_OVER);
        assertThat(d.gas).isEqualTo(SensorKind.CH4);
        assertThat(d.threshold).isEqualTo(1.0);
        assertThat(d.ycbj).isEqualTo(Ycbj.PENDING);
        run("2026-12-11 10:02:05", ch4("2026-12-11 10:02:00", 1.3, 0));
        assertThat(d.peak).isEqualTo(1.3);
        assertThat(d.peakTime).isEqualTo(t("2026-12-11 10:02:00"));
        run("2026-12-11 10:03:05", ch4("2026-12-11 10:03:00", 0.9, 0)); // 低于报警值、还没到解除值以下：还算报着
        assertThat(d.active).isTrue();
        run("2026-12-11 10:04:05", ch4("2026-12-11 10:04:00", 0.7, 0));
        assertThat(d.active).isFalse();
        assertThat(d.end).isEqualTo(t("2026-12-11 10:04:00"));
        assertThat(d.closeReason).isEqualTo("VALUE_RECOVERED");
        assertThat(d.peak).isEqualTo(1.3);
    }

    @Test
    void 恢复后3分钟内又超算同一次_超过3分钟另开一条() {
        run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 1.2, 0));
        run("2026-12-11 10:01:05", ch4("2026-12-11 10:01:00", 0.5, 0));
        Derived d = only();
        run("2026-12-11 10:03:05", ch4("2026-12-11 10:03:00", 1.1, 0)); // 结束后 2 分钟又超
        assertThat(only()).isSameAs(d);
        assertThat(d.active).isTrue();
        assertThat(d.repeat).isEqualTo(2);
        assertThat(d.end).isNull();
        run("2026-12-11 10:04:05", ch4("2026-12-11 10:04:00", 0.5, 0));
        run("2026-12-11 10:08:05", ch4("2026-12-11 10:08:00", 1.1, 0)); // 结束后 4 分钟：另开
        Derived d2 = only(); // 旧的那条写过库、也等完了矿上的记录，不再放内存
        assertThat(d2).isNotSameAs(d);
        assertThat(d2.start).isEqualTo(t("2026-12-11 10:08:00"));
        assertThat(d2.repeat).isEqualTo(1);
        assertThat(d.repeat).isEqualTo(2);
        assertThat(d.end).isEqualTo(t("2026-12-11 10:04:00"));
    }

    @Test
    void 低于下限_氧气算_甲烷读数0不算_下限是0的不算() {
        run("2026-12-11 10:00:05",
                s(O2, "0012", "工作面氧气", 18.5, 0, "2026-12-11 10:00:00", null, 18.5, null, 19.0, "MN", null),
                s(CH4, "0001", "甲烷", 0.0, 0, "2026-12-11 10:00:00", 1.0, 0.5, null, null, "MN", null),
                s(TEMP, "0003", "温度", 1.0, 0, "2026-12-11 10:00:00", 30.0, 0.0, null, null, "MN", null));
        Derived d = only();
        assertThat(d.sensor).isEqualTo(O2);
        assertThat(d.dir).isEqualTo(Dir.LOW);
        assertThat(d.threshold).isEqualTo(18.5);
        run("2026-12-11 10:01:05", s(O2, "0012", "工作面氧气", 18.8, 0, "2026-12-11 10:01:00", null, 18.5, null, 19.0, "MN", null));
        assertThat(d.active).as("高于下限、还没到解除值 19.0").isTrue();
        run("2026-12-11 10:02:05", s(O2, "0012", "工作面氧气", 19.5, 0, "2026-12-11 10:02:00", null, 18.5, null, 19.0, "MN", null));
        assertThat(d.active).isFalse();
    }

    // ------------------------------------------------------------------ 标校

    @Test
    void 标校位带着不判_没进标校状态就超的照报_标校开始时结束() {
        run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 2.0, Codes.ST_CALIBRATE));
        run("2026-12-11 10:01:05", ch4("2026-12-11 10:01:00", 2.0, Codes.ST_CALIBRATE | Codes.ST_OVER)); // 5：标校加超限位，照样是标校
        assertThat(det.current()).isEmpty();
        run("2026-12-11 10:02:05", ch4("2026-12-11 10:02:00", 1.5, 0)); // 标校位一掉、读数还超：算报警（不留余量）
        Derived d = only();
        assertThat(d.active).isTrue();
        run("2026-12-11 10:03:05", ch4("2026-12-11 10:03:00", 2.0, Codes.ST_CALIBRATE)); // 又进了标校
        assertThat(d.active).isFalse();
        assertThat(d.closeReason).isEqualTo("ENTERED_CALIBRATION");
        run("2026-12-11 10:04:05", ch4("2026-12-11 10:04:00", 1.5, 0)); // 标校完 1 分钟又超：不续上（中间标校过），另开
        assertThat(det.current()).hasSize(2);
    }

    @Test
    void 标校位挂超30分钟不再信() {
        calSince = t("2026-12-11 09:30:00");
        run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 1.5, Codes.ST_CALIBRATE)); // 挂了 30 分钟
        Derived d = only();
        assertThat(d.active).isTrue();
        calSince = t("2026-12-11 09:45:00");
        RealtimeDetector fresh = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
        assertThat(fresh.cycle(t("2026-12-11 10:00:05"), List.of(ch4("2026-12-11 10:00:00", 1.5, Codes.ST_CALIBRATE)), Set.of(), ycbj,
                x -> calSince)).as("才 15 分钟：信").isEmpty();
        assertThat(fresh.cycle(t("2026-12-11 10:00:05"), List.of(ch4("2026-12-11 10:00:00", 1.5, Codes.ST_CALIBRATE)), Set.of(), ycbj,
                x -> null)).as("看不出起点：信").isEmpty();
    }

    // ------------------------------------------------------------------ 故障、断线、删点、离线

    @Test
    void 断线时甲烷照挂_温度就此结束_分站电源不判() {
        Sensor tempHot = s(TEMP, "0003", "机电硐室温度", 35.0, 0, "2026-12-11 10:00:00", 30.0, null, null, null, "MN", null);
        Sensor power = s(code(GJH, "4002", "P1"), "4002", "分站电源", 1.0, Codes.ST_OVER, "2026-12-11 10:00:00", 0.5, null, null, null, "MN", null);
        run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 1.5, 0), tempHot, power);
        assertThat(det.current()).hasSize(2);
        ycbj.add(ycbj(TEMP, Codes.T_BREAK, "2026-12-11 10:00:50", null)); // 温度的断线矿上报了（状态位没带）
        run("2026-12-11 10:01:05", ch4("2026-12-11 10:01:00", 0.0, Codes.ST_SENSOR_FAULT),
                s(TEMP, "0003", "机电硐室温度", 0.0, 0, "2026-12-11 10:01:00", 30.0, null, null, null, "MN", Codes.T_BREAK), power);
        Derived ch4 = det.current().stream().filter(x -> x.sensor.equals(CH4)).findFirst().orElseThrow();
        Derived temp = det.current().stream().filter(x -> x.sensor.equals(TEMP)).findFirst().orElseThrow();
        assertThat(ch4.active).as("甲烷断线照挂").isTrue();
        assertThat(ch4.peak).as("峰值留着断线前的").isEqualTo(1.5);
        assertThat(temp.active).isFalse();
        assertThat(temp.closeReason).isEqualTo("SENSOR_FAULT");
        assertThat(temp.end).as("结束在最后一次有效读数").isEqualTo(t("2026-12-11 10:00:00"));
        run("2026-12-11 10:05:05", ch4("2026-12-11 10:05:00", 0.2, 0)); // 断线恢复、读数正常
        assertThat(ch4.active).isFalse();
        assertThat(ch4.closeReason).isEqualTo("VALUE_RECOVERED");
    }

    @Test
    void 测点连着两轮不见算删了_矿离线就结束() {
        run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 1.5, 0));
        Derived d = only();
        run("2026-12-11 10:00:15");
        assertThat(d.active).as("一轮不见先不算").isTrue();
        run("2026-12-11 10:00:25");
        assertThat(d.active).isFalse();
        assertThat(d.closeReason).isEqualTo("SENSOR_REMOVED");

        RealtimeDetector det2 = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
        det2.cycle(t("2026-12-11 10:00:05"), List.of(ch4("2026-12-11 10:00:00", 1.5, 0)), Set.of(), ycbj, x -> null);
        det2.cycle(t("2026-12-11 10:12:05"), List.of(ch4("2026-12-11 10:00:00", 1.5, 0)), Set.of(GJH), ycbj, x -> null);
        assertThat(det2.current().get(0).closeReason).isEqualTo("MINE_OFFLINE");
    }

    @Test
    void 读数30分钟没更新_非气体结束_规则改了也结束() {
        Sensor hot = s(TEMP, "0003", "温度", 35.0, 0, "2026-12-11 10:00:00", 30.0, null, null, null, "MN", null);
        run("2026-12-11 10:00:05", hot);
        run("2026-12-11 10:31:05", hot);
        assertThat(only().closeReason).isEqualTo("COLLECT_GAP");

        RealtimeDetector det2 = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
        det2.cycle(t("2026-12-11 10:00:05"), List.of(ch4("2026-12-11 10:00:00", 1.5, 0)), Set.of(), ycbj, x -> null);
        det2.cycle(t("2026-12-11 10:01:05"), List.of(s(CH4, "0001", "甲烷", 1.5, 0, "2026-12-11 10:01:00", null, null, null, null, "MN", null)),
                Set.of(), ycbj, x -> null);
        assertThat(det2.current().get(0).closeReason).as("报警值被删了").isEqualTo("RULE_CHANGED");
    }

    // ------------------------------------------------------------------ 和矿上报的

    @Test
    void 矿上已经报着不另开_结束90秒内的旧读数不另开_之后还超另开() {
        ycbj.add(ycbj(CH4, Codes.T_OVER, "2026-12-11 09:59:30", null));
        assertThat(run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 1.5, 0))).isEmpty();
        ycbj.set(0, ycbj(CH4, Codes.T_OVER, "2026-12-11 09:59:30", "2026-12-11 10:01:00"));
        run("2026-12-11 10:02:05", ch4("2026-12-11 10:02:00", 1.5, 0)); // 结束后 60 秒的读数：当是旧读数
        assertThat(det.current()).isEmpty();
        run("2026-12-11 10:03:05", ch4("2026-12-11 10:03:00", 1.5, 0)); // 结束后 2 分钟还超：另开
        Derived d = only();
        assertThat(d.start).isEqualTo(t("2026-12-11 10:03:00"));
        assertThat(d.ycbj).as("矿上那条结束后读数还超才开的：不拿结束了的那条来对").isEqualTo(Ycbj.PENDING);
    }

    @Test
    void 先判出来_90秒内矿上报了算对上_90秒后没有记矿上没传_结束后补到记后来补的() {
        run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 1.5, 0));
        Derived d = only();
        run("2026-12-11 10:01:05", ch4("2026-12-11 10:01:00", 1.5, 0));
        assertThat(d.ycbj).isEqualTo(Ycbj.PENDING);
        ycbj.add(ycbj(CH4, Codes.T_OVER, "2026-12-11 10:00:40", null));
        List<Derived> w = run("2026-12-11 10:01:15", ch4("2026-12-11 10:01:00", 1.5, 0));
        assertThat(d.ycbj).isEqualTo(Ycbj.MERGED);
        assertThat(d.matchedKey).isEqualTo(CH4 + "|001|2026-12-11 10:00:40");
        assertThat(w).containsExactly(d);

        ycbj.clear();
        RealtimeDetector det2 = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
        det2.cycle(t("2026-12-11 10:00:05"), List.of(ch4("2026-12-11 10:00:00", 1.5, 0)), Set.of(), ycbj, x -> null);
        det2.cycle(t("2026-12-11 10:01:35"), List.of(ch4("2026-12-11 10:01:00", 1.5, 0)), Set.of(), ycbj, x -> null);
        Derived d2 = det2.current().get(0);
        assertThat(d2.ycbj).isEqualTo(Ycbj.UNREPORTED);
        det2.cycle(t("2026-12-11 10:02:05"), List.of(ch4("2026-12-11 10:02:00", 0.5, 0)), Set.of(), ycbj, x -> null);
        ycbj.add(ycbj(CH4, Codes.T_OVER, "2026-12-11 10:00:20", "2026-12-11 10:01:50")); // 矿上后来补传的
        det2.cycle(t("2026-12-11 10:02:15"), List.of(ch4("2026-12-11 10:02:00", 0.5, 0)), Set.of(), ycbj, x -> null);
        assertThat(d2.ycbj).isEqualTo(Ycbj.LATE_MERGED);
    }

    // ------------------------------------------------------------------ 只靠状态位

    @Test
    void 只靠状态位_连着两次读数才算_从第一次算起_局扇不判() {
        Sensor smoke1 = s(SMOKE, "1008", "皮带烟雾", null, Codes.ST_OVER, "2026-12-11 10:00:00", null, null, null, null, "KG", null);
        Sensor fan = s(FAN, "1001", "局扇", null, Codes.ST_OVER, "2026-12-11 10:00:00", null, null, null, null, "KG", null);
        run("2026-12-11 10:00:05", smoke1, fan);
        assertThat(det.current()).as("只有一次").isEmpty();
        Sensor smoke2 = s(SMOKE, "1008", "皮带烟雾", null, Codes.ST_OVER, "2026-12-11 10:01:00", null, null, null, null, "KG", null);
        Sensor fan2 = s(FAN, "1001", "局扇", null, Codes.ST_OVER, "2026-12-11 10:01:00", null, null, null, null, "KG", null);
        run("2026-12-11 10:01:05", smoke2, fan2);
        Derived d = only();
        assertThat(d.sensor).isEqualTo(SMOKE);
        assertThat(d.sourceKind()).isEqualTo("REALTIME_STATUS");
        assertThat(d.start).isEqualTo(t("2026-12-11 10:00:00"));
        run("2026-12-11 10:02:05", s(SMOKE, "1008", "皮带烟雾", null, 0, "2026-12-11 10:02:00", null, null, null, null, "KG", null));
        assertThat(d.active).isFalse();
    }

    @Test
    void 只靠状态位_矿上报警刚结束6分钟内不算_平台按读数判的刚结束也不算() {
        ycbj.add(ycbj(SMOKE, Codes.T_OVER, "2026-12-11 09:50:00", "2026-12-11 09:58:00"));
        run("2026-12-11 10:00:05", s(SMOKE, "1008", "烟雾", null, Codes.ST_OVER, "2026-12-11 10:00:00", null, null, null, null, "KG", null));
        run("2026-12-11 10:01:05", s(SMOKE, "1008", "烟雾", null, Codes.ST_OVER, "2026-12-11 10:01:00", null, null, null, null, "KG", null));
        assertThat(det.current()).as("矿上的报警 09:58 结束，状态位多挂着").isEmpty();

        run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 1.5, Codes.ST_OVER));
        run("2026-12-11 10:01:05", ch4("2026-12-11 10:01:00", 0.5, Codes.ST_OVER)); // 读数恢复，状态位还挂着
        run("2026-12-11 10:02:05", ch4("2026-12-11 10:02:00", 0.5, Codes.ST_OVER));
        assertThat(det.current()).hasSize(1);
        assertThat(det.current().get(0).dir).isEqualTo(Dir.HIGH);
        assertThat(det.current().get(0).active).isFalse();
    }

    @Test
    void 只靠状态位_对上的矿上那条结束了_状态位过了6分钟还挂着_另开一条_开始从矿上结束后算() {
        // 3.10e：另开的那条开始时间要是还从最初那次算，编号和原来那条一样，本机库里会互相覆盖
        ycbj.add(ycbj(SMOKE, Codes.T_OVER, "2026-12-11 10:00:30", null));
        for (int m = 0; m <= 9; m++) {
            if (m == 3) ycbj.set(0, ycbj(SMOKE, Codes.T_OVER, "2026-12-11 10:00:30", "2026-12-11 10:02:00"));
            String at = "2026-12-11 10:0" + m;
            List<AlarmEvent> seen = List.copyOf(ycbj);
            if (m < 2) ycbj.clear(); // 矿上的记录 10:02 才到
            run(at + ":05", s(SMOKE, "1008", "烟雾", null, Codes.ST_OVER, at + ":00", null, null, null, null, "KG", null));
            if (m < 2) ycbj.addAll(seen);
            if (m == 2) assertThat(only().ycbj).isEqualTo(Ycbj.MERGED);
            if (m == 4) {
                assertThat(only().closeReason).isEqualTo("YCBJ_ENDED");
                assertThat(only().end).isEqualTo(t("2026-12-11 10:02:00"));
            }
            if (m == 8) assertThat(det.current()).as("矿上 10:02 结束，状态位多挂 6 分钟以内不算").isEmpty();
        }
        Derived d = only();
        assertThat(d.active).isTrue();
        assertThat(d.uid).isEqualTo("RT|" + SMOKE + "|STATUS|2026-12-11 10:04:00");
        assertThat(d.ycbj).isEqualTo(Ycbj.PENDING);
    }

    @Test
    void 读数没变也隔60秒写一次_重启接回来的接着判() {
        run("2026-12-11 10:00:05", ch4("2026-12-11 10:00:00", 1.5, 0));
        assertThat(run("2026-12-11 10:00:35", ch4("2026-12-11 10:00:30", 1.5, 0))).isEmpty();
        assertThat(run("2026-12-11 10:01:05", ch4("2026-12-11 10:01:00", 1.5, 0))).hasSize(1);

        Derived old = only();
        RealtimeDetector det2 = new RealtimeDetector("sg", Fx.rules(), DetectProperties.defaults());
        det2.restore(List.of(old));
        List<Derived> w = det2.cycle(t("2026-12-11 10:02:05"), List.of(ch4("2026-12-11 10:02:00", 1.5, 0)), Set.of(), ycbj, x -> null);
        assertThat(w).as("等够 90 秒：记矿上没传").containsExactly(old);
        assertThat(old.ycbj).isEqualTo(Ycbj.UNREPORTED);
        Derived.saved(w, t("2026-12-11 10:02:05"));
        assertThat(det2.cycle(t("2026-12-11 10:02:35"), List.of(ch4("2026-12-11 10:02:30", 1.5, 0)), Set.of(), ycbj, x -> null)).isEmpty();
        det2.cycle(t("2026-12-11 10:03:05"), List.of(ch4("2026-12-11 10:03:00", 0.2, 0)), Set.of(), ycbj, x -> null);
        assertThat(old.closeReason).isEqualTo("VALUE_RECOVERED");
    }

    /** 12-05 哈密能源"+170西翼回风大巷风速"的真数据（报警值 6）：矿上报 10:19:38～10:20:59，实时里同一次 10:22:41 才出现 */
    private static List<Derived> windSpeed(String mine, String... timeAndValue) {
        String code = code(mine, "0002", "W1");
        RealtimeDetector det = new RealtimeDetector("xj", Fx.rules(), DetectProperties.defaults());
        AlarmEvent e = new AlarmEvent(code + "|001|2026-12-05 10:19:38", mine, code, "0002", null, "001", t("2026-12-05 10:19:38"),
                t("2026-12-05 10:20:59"), true, "回风大巷风速", "m/s", 6.3, 6.0);
        for (int i = 0; i < timeAndValue.length; i += 2) {
            LocalDateTime at = t("2026-12-05 " + timeAndValue[i]);
            double v = Double.parseDouble(timeAndValue[i + 1]);
            Sensor s = new Sensor(code, mine, mine + "-S1", "0002", "回风大巷风速", 6.0, "m/s", v, null, null, v >= 6 ? Codes.ST_OVER : 0, at, null, null,
                    0.25, 6.0, null, null, "MN");
            Derived.saved(det.cycle(at.plusSeconds(5), List.of(s), Set.of(), List.of(e), null), at);
        }
        return det.current();
    }

    @Test
    void 哈密能源实时晚将近3分钟_矿上报警结束4分钟内的还当刚才那次_过了4分钟还超照样另开_别的矿照旧90秒() {
        String hami = "652201028630";
        String[] real = { "10:21:42", "4.8", "10:22:41", "6.0", "10:23:41", "6.3", "10:24:41", "5.1" };
        assertThat(windSpeed(hami, real)).isEmpty();
        assertThat(windSpeed(GJH, real)).as("别的矿结束 102 秒后还超就是又一次").singleElement()
                .satisfies(d -> assertThat(d.start).isEqualTo(t("2026-12-05 10:22:41")));
        assertThat(windSpeed(hami, "10:24:59", "6.1")).as("正好 4 分钟").isEmpty();
        assertThat(windSpeed(hami, "10:22:41", "6.0", "10:25:00", "6.1")).as("过了 4 分钟").singleElement()
                .satisfies(d -> assertThat(d.start).isEqualTo(t("2026-12-05 10:25:00")));
    }
}
