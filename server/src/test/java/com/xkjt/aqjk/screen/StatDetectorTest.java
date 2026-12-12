package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;
import com.xkjt.aqjk.screen.RealtimeDetector.Dir;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/** 5 分钟统计判报警（计划"实时值判出的报警也算"3.6）：以极值时刻为准，12-11 查到的几种矿上统计毛病都按用户定的办法处理。 */
class StatDetectorTest {

    private static final String CH4 = code(GJH, "0001", "A1");
    private static final String O2 = code(GJH, "0012", "O1");
    private static final Sensor CH4_S = new Sensor(CH4, GJH, GJH + "-S1", "0001", "回风巷甲烷", 1.0, "%", 0.2, null, null, 0,
            t("2026-12-11 10:20:00"), null, null, null, 0.8, null, null, "MN");
    private static final Sensor O2_S = new Sensor(O2, GJH, GJH + "-S1", "0012", "工作面氧气", null, "%", 20.5, null, null, 0,
            t("2026-12-11 10:20:00"), null, null, 18.5, null, 19.0, null, "MN");

    private final StatDetector det = new StatDetector("sg", Fx.rules(), DetectProperties.defaults());
    private final List<AlarmEvent> ycbj = new ArrayList<>();
    private final List<Reading> readings = new ArrayList<>();
    private final List<Derived> nearby = new ArrayList<>();
    private final List<String> lookups = new ArrayList<>();
    private boolean dbDown;

    private final StatDetector.Lookup lookup = new StatDetector.Lookup() {
        @Override
        public List<Reading> readings(String sensor, LocalDateTime from, LocalDateTime to) {
            lookups.add(sensor + " " + com.xkjt.aqjk.oracle.DbTime.fmt(from) + "~" + com.xkjt.aqjk.oracle.DbTime.fmt(to));
            if (dbDown) throw new DbException("sg", DbException.Kind.TIMEOUT, "超时");
            return readings;
        }

        @Override
        public List<Derived> nearby(String sensor, LocalDateTime from, LocalDateTime to) {
            return nearby.stream().filter(d -> d.sensor.equals(sensor) && d.overlaps(from, to, t("2026-12-11 10:20:00"))).toList();
        }
    };

    private static Stat row(String sensor, String start, String end, double max, String maxTime, double min, String minTime, double avg) {
        return new Stat(sensor, GJH, t(start), t(end), max, t(maxTime), min, t(minTime), avg);
    }

    private List<Derived> run(String now, Stat... rows) {
        return det.cycle(t(now), List.of(rows), Map.of(CH4, CH4_S, O2, O2_S), ycbj, lookup);
    }

    @Test
    void 玉华那样时段标晚一个5分钟_按极值时刻算_开始结束都是极值时刻() {
        List<Derived> out = run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:05:00", "2026-12-11 10:09:59", 1.2, "2026-12-11 10:00:38", 0.2, "2026-12-11 10:00:01", 0.5));
        assertThat(out).hasSize(1);
        Derived d = out.get(0);
        assertThat(d.uid).isEqualTo("STAT|" + CH4 + "|HIGH|2026-12-11 10:00:38");
        assertThat(d.sourceKind()).isEqualTo("STAT_EXTREME");
        assertThat(d.start).isEqualTo(t("2026-12-11 10:00:38"));
        assertThat(d.end).isEqualTo(d.start);
        assertThat(d.active).isFalse();
        assertThat(d.closeReason).isEqualTo("STAT_POINT");
        assertThat(d.estimated).isTrue();
        assertThat(d.slotStart).as("矿上标的时段原样留着").isEqualTo(t("2026-12-11 10:05:00"));
        assertThat(d.peak).isEqualTo(1.2);
        assertThat(d.threshold).isEqualTo(1.0);
        assertThat(d.ycbj).as("统计到的时候早过了 90 秒").isEqualTo(Ycbj.UNREPORTED);
        assertThat(lookups).as("查的是极值时刻所在那 5 分钟（往前多查 35 分钟看标校挂了多久）")
                .containsExactly(CH4 + " 2026-12-11 09:25:00~2026-12-11 10:05:00");
    }

    @Test
    void 郭家河那样照抄上一段_同一极值时刻只算一次_回看重复取到也不重算() {
        Stat a = row(CH4, "2026-12-11 10:12:45", "2026-12-11 10:17:47", 1.5, "2026-12-11 10:16:04", 0.2, "2026-12-11 10:17:15", 0.6);
        Stat b = row(CH4, "2026-12-11 10:17:47", "2026-12-11 10:22:48", 1.5, "2026-12-11 10:16:04", 0.2, "2026-12-11 10:17:15", 0.6);
        Stat c = row(CH4, "2026-12-11 10:22:48", "2026-12-11 10:27:48", 1.5, "2026-12-11 10:16:04", 0.2, "2026-12-11 10:17:15", 0.6);
        List<Derived> first = run("2026-12-11 10:30:00", a, b, c, c);
        assertThat(first).hasSize(1);
        Derived.saved(first, t("2026-12-11 10:30:00")); // 调用方写成了（没写成的会接着交出来，见 SeamTest）
        assertThat(run("2026-12-11 10:35:00", a, b, c)).as("下一轮回看又取到").isEmpty();
        assertThat(lookups).hasSize(1);
    }

    @Test
    void 新疆那样极值时刻早正好100万秒_加回来再用_别的离谱时刻不用() {
        List<Derived> out = run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.3, "2026-11-29 20:16:21", 0.2, "2026-11-29 20:15:07", 0.5));
        assertThat(out).hasSize(1);
        assertThat(out.get(0).start).isEqualTo(t("2026-12-11 10:03:01"));
        assertThat(out.get(0).meta).contains("1000000");
        Derived.saved(out, t("2026-12-11 10:20:00"));
        assertThat(run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:05:00", "2026-12-11 10:10:00", 1.3, "2026-12-11 08:00:00", 0.2, "2026-12-11 10:06:00", 0.5),
                row(CH4, "2026-12-11 10:05:00", "2026-12-11 10:10:00", 1.3, "2026-12-11 10:40:00", 0.2, "2026-12-11 10:06:00", 0.5)))
                .as("早 2 小时、晚 30 分钟的都不用").isEmpty();
    }

    @Test
    void 坏行不用_时段太长_平均不在最小最大之间() {
        assertThat(run("2026-12-11 10:40:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:20:00", 1.3, "2026-12-11 10:10:00", 0.2, "2026-12-11 10:11:00", 0.5),
                row(CH4, "2026-12-11 10:20:00", "2026-12-11 10:25:00", 1.3, "2026-12-11 10:21:00", 0.2, "2026-12-11 10:22:00", 1.5)))
                .isEmpty();
    }

    @Test
    void 低于下限_氧气按最小值和最小值时刻() {
        List<Derived> out = run("2026-12-11 10:20:00",
                row(O2, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 20.5, "2026-12-11 10:01:00", 18.2, "2026-12-11 10:03:30", 20.0));
        assertThat(out).hasSize(1);
        assertThat(out.get(0).dir).isEqualTo(Dir.LOW);
        assertThat(out.get(0).peak).isEqualTo(18.2);
        assertThat(out.get(0).start).isEqualTo(t("2026-12-11 10:03:30"));
    }

    @Test
    void 那5分钟里带标校位不算_开始时正在标校也不算_挂超30分钟的标校不再信_带故障位不算() {
        Stat r = row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.8, "2026-12-11 10:02:00", 0.2, "2026-12-11 10:00:10", 0.5);
        readings.add(new Reading(t("2026-12-11 09:58:00"), 0, "0.1"));
        readings.add(new Reading(t("2026-12-11 10:01:00"), Codes.ST_CALIBRATE, "1.8"));
        assertThat(run("2026-12-11 10:20:00", r)).isEmpty();

        StatDetector d2 = new StatDetector("sg", Fx.rules(), DetectProperties.defaults());
        readings.clear();
        readings.add(new Reading(t("2026-12-11 09:59:00"), Codes.ST_CALIBRATE, "1.8")); // 开始前就在标校、5 分钟里没新读数（郭家河那样只在变化时传）
        assertThat(d2.cycle(t("2026-12-11 10:20:00"), List.of(r), Map.of(CH4, CH4_S), ycbj, lookup)).isEmpty();

        StatDetector d3 = new StatDetector("sg", Fx.rules(), DetectProperties.defaults());
        readings.clear();
        readings.add(new Reading(t("2026-12-11 09:25:00"), Codes.ST_CALIBRATE, "1.8")); // 从 09:25 一直挂到 10:02
        readings.add(new Reading(t("2026-12-11 10:02:00"), Codes.ST_CALIBRATE, "1.8"));
        assertThat(d3.cycle(t("2026-12-11 10:20:00"), List.of(r), Map.of(CH4, CH4_S), ycbj, lookup)).hasSize(1);

        StatDetector d4 = new StatDetector("sg", Fx.rules(), DetectProperties.defaults());
        readings.clear();
        readings.add(new Reading(t("2026-12-11 10:03:00"), Codes.ST_SENSOR_FAULT, "0"));
        assertThat(d4.cycle(t("2026-12-11 10:20:00"), List.of(r), Map.of(CH4, CH4_S), ycbj, lookup)).isEmpty();
    }

    @Test
    void 矿上报了的不另算_矿上正报断线的不算() {
        ycbj.add(new AlarmEvent(CH4 + "|001|2026-12-11 10:02:30", GJH, CH4, "0001", SensorKind.CH4, Codes.T_OVER, t("2026-12-11 10:02:30"),
                t("2026-12-11 10:03:00"), true, "回风巷甲烷", "%", 1.8, 1.0));
        assertThat(run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.8, "2026-12-11 10:02:00", 0.2, "2026-12-11 10:00:10", 0.5))).isEmpty();
        ycbj.clear();
        ycbj.add(new AlarmEvent(CH4 + "|004|2026-12-11 10:04:00", GJH, CH4, "0001", SensorKind.CH4, Codes.T_BREAK, t("2026-12-11 10:04:00"),
                null, false, "回风巷甲烷", "%", null, 1.0));
        assertThat(run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.9, "2026-12-11 10:01:00", 0.2, "2026-12-11 10:00:10", 0.5))).isEmpty();
    }

    @Test
    void 极值时刻落在矿上标校记录里不算_标校记录开始前的照报() {
        ycbj.add(new AlarmEvent(CH4 + "|007|2026-12-11 10:01:30", GJH, CH4, "0001", SensorKind.CH4, Codes.T_CALIBRATE, t("2026-12-11 10:01:30"),
                t("2026-12-11 10:04:00"), true, "回风巷甲烷", "%", 2.0, 1.0));
        assertThat(run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 2.0, "2026-12-11 10:02:00", 0.2, "2026-12-11 10:00:10", 0.5))).isEmpty();
        assertThat(run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.5, "2026-12-11 10:01:20", 0.2, "2026-12-11 10:00:10", 0.5)))
                .as("标校记录 10:01:30 才开始，10:01:20 的照报（不留余量）").hasSize(1);
    }

    @Test
    void 平台实时已经判出的不另算_峰值更高补上() {
        Derived rt = new Derived("RT|" + CH4 + "|HIGH|2026-12-11 10:01:00", "sg", GJH, CH4, "0001", Codes.T_OVER, Dir.HIGH, SensorKind.CH4,
                t("2026-12-11 10:01:00"), t("2026-12-11 10:01:05"));
        rt.peak = 1.2;
        rt.active = false;
        rt.end = t("2026-12-11 10:02:00");
        rt.id = 7L; // 本机库里的老记录
        nearby.add(rt);
        List<Derived> out = run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.6, "2026-12-11 10:01:30", 0.2, "2026-12-11 10:00:10", 0.5));
        assertThat(out).containsExactly(rt);
        assertThat(rt.peak).isEqualTo(1.6);
        assertThat(rt.peakTime).isEqualTo(t("2026-12-11 10:01:30"));
    }

    @Test
    void 统计点3分钟内算同一次_隔开的另算() {
        assertThat(run("2026-12-11 10:30:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.3, "2026-12-11 10:04:00", 0.2, "2026-12-11 10:00:10", 0.5),
                row(CH4, "2026-12-11 10:05:00", "2026-12-11 10:10:00", 1.5, "2026-12-11 10:06:00", 0.2, "2026-12-11 10:05:10", 0.5),
                row(CH4, "2026-12-11 10:10:00", "2026-12-11 10:15:00", 1.4, "2026-12-11 10:14:00", 0.2, "2026-12-11 10:10:10", 0.5)))
                .hasSize(2);
        assertThat(det.recent()).hasSize(2);
        Derived first = det.recent().get(0);
        assertThat(first.peak).as("10:06 的 1.5 补到 10:04 那条上").isEqualTo(1.5);
        assertThat(first.end).isEqualTo(t("2026-12-11 10:06:00"));
        assertThat(first.repeat).isEqualTo(2);
    }

    @Test
    void 已经写进本机库的统计点_下一轮3分钟内又来一个_并进去的要交出去再写() {
        // 12-11 Gemini 抽查查出：统计晚 5～10 分钟才到，判出时已是"矿上没传"，并进去的结束、次数、峰值只改了内存
        List<Derived> first = run("2026-12-11 10:20:00",
                row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.3, "2026-12-11 10:04:00", 0.2, "2026-12-11 10:00:10", 0.5));
        assertThat(first).hasSize(1);
        Derived d = first.get(0);
        assertThat(d.ycbj).isEqualTo(Ycbj.UNREPORTED);
        Derived.saved(first, t("2026-12-11 10:20:00"));
        d.id = 1L;

        assertThat(run("2026-12-11 10:25:00",
                row(CH4, "2026-12-11 10:05:00", "2026-12-11 10:10:00", 1.2, "2026-12-11 10:06:00", 0.2, "2026-12-11 10:05:10", 0.5)))
                .as("峰值没更高、只是接在后面，也要写").containsExactly(d);
        assertThat(d.end).isEqualTo(t("2026-12-11 10:06:00"));
        assertThat(d.repeat).isEqualTo(2);
        assertThat(d.peak).isEqualTo(1.3);
        Derived.saved(List.of(d), t("2026-12-11 10:25:00"));

        assertThat(run("2026-12-11 10:30:00",
                row(CH4, "2026-12-11 10:05:00", "2026-12-11 10:10:00", 1.6, "2026-12-11 10:08:30", 0.2, "2026-12-11 10:05:10", 0.5)))
                .as("峰值更高").containsExactly(d);
        assertThat(d.peak).isEqualTo(1.6);
        assertThat(d.peakTime).isEqualTo(t("2026-12-11 10:08:30"));
        assertThat(d.repeat).isEqualTo(3);
        assertThat(d.dirty).isTrue();
    }

    @Test
    void 日表查不了_下一轮再判() {
        Stat r = row(CH4, "2026-12-11 10:00:00", "2026-12-11 10:05:00", 1.8, "2026-12-11 10:02:00", 0.2, "2026-12-11 10:00:10", 0.5);
        dbDown = true;
        assertThat(run("2026-12-11 10:20:00", r)).isEmpty();
        dbDown = false;
        assertThat(run("2026-12-11 10:25:00", r)).hasSize(1);
    }
}
