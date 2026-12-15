package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.anomaly.AnomalyEngine;
import com.xkjt.aqjk.anomaly.AnomalyProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.FanGroups.FanGroup;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 局扇 / 主扇主备成对分组、15 秒切换防抖同停判别、双红线兜底、SQLite 持久化、日表回放与 30 分钟单机长停线索测试。
 */
class FanDualStopTest extends CollectorTestBase {

    private static final String XKT = "652923021507"; // 夏阔坦
    private static final String BGG = "620823009202"; // 百贯沟
    private static final String ST = "110201801000";  // 森泰
    private static final String XINAN = "620823009201"; // 新安
    private static final String SR6 = "654226009814"; // 赛尔六矿
    private static final String D = "2026-12-15 ";

    @Test
    void 分组规则_覆盖RELATE关联与位置命名与汇总点与测试点与1004局扇() {
        LocalDateTime now = t(D + "11:00:00");
        List<Sensor> sensors = List.of(
                // 1) 夏阔坦 1001：RELATE Z- 关联 + D00xxx 汇总点
                fan(XKT, "1001", "033Z01", "110505材料巷掘进面局部工作一级", "0", "001", 1, now,
                        "Z-" + XKT + "01KG1001033Z02:Z-" + XKT + "01KG1001033Z03:Z-" + XKT + "01KG1001033Z04"),
                fan(XKT, "1001", "033Z02", "110505材料巷掘进面局部工作二级", "0", "001", 1, now,
                        "Z-" + XKT + "01KG1001033Z01:Z-" + XKT + "01KG1001033Z03:Z-" + XKT + "01KG1001033Z04"),
                fan(XKT, "1001", "033Z03", "110505材料巷掘进面局部备用一级", "1", "001", 1, now,
                        "Z-" + XKT + "01KG1001033Z01:Z-" + XKT + "01KG1001033Z02:Z-" + XKT + "01KG1001033Z04"),
                fan(XKT, "1001", "033Z04", "110505材料巷掘进面局部备用二级", "1", "001", 1, now,
                        "Z-" + XKT + "01KG1001033Z01:Z-" + XKT + "01KG1001033Z02:Z-" + XKT + "01KG1001033Z03"),
                fan(XKT, "1001", "D00307", "110505材料巷掘进工作面局扇", "1", null, 0, now, null),
                // 2) 新安 1004 局扇（配对）与 压风机（排除）
                fan(XINAN, "1004", "A08TX01", "+800m总回风巷风机主扇", "1", null, 0, now, null),
                fan(XINAN, "1004", "A08TX03", "+800m总回风巷风机主扇2", "1", null, 0, now, null),
                fan(XINAN, "1004", "A08TX02", "+800m总回风巷风机备扇", "0", null, 0, now, null),
                fan(XINAN, "1004", "A08TX04", "+800m总回风巷风机备扇2", "0", null, 0, now, null),
                fan(XINAN, "1004", "A99TX01", "1#压风机", "1", null, 0, now, null),
                fan(XINAN, "1004", "A99TX02", "2#压风机", "0", null, 0, now, null),
                // 3) 百贯沟 1010 主扇 + （测试）重复点
                fan(BGG, "1010", "A02TX07", "主通风机1#风机1#电机", "0", null, 0, now, null),
                fan(BGG, "1010", "A02TX01", "主通风机1#风机2#电机", "0", null, 0, now, null),
                fan(BGG, "1010", "A02TX05", "主通风机2#风机1#电机", "1", null, 0, now, null),
                fan(BGG, "1010", "A02TX06", "主通风机2#风机2#电机", "1", null, 0, now, null),
                fan(BGG, "1010", "A02TX04", "主通风机1#风机1#电机（测试）", "1", null, 0, now, null),
                // 4) 森泰 1001 + 1010 D00xxx 跨类型汇总点
                fan(ST, "1001", "011Z03", "9303运输巷主风机开停1", "1", null, 0, now, "Z-" + ST + "01KG1001011Z01"),
                fan(ST, "1001", "011Z01", "9303运输巷副风机开停1", "0", null, 0, now, "Z-" + ST + "01KG1001011Z03"),
                fan(ST, "1010", "D00057", "9303运输巷", "1", null, 0, now, null),
                fan(ST, "1010", "001Z03", "主扇一号风机一级开停", "0", null, 0, now, null),
                fan(ST, "1010", "001Z05", "主扇二号风机一级开停", "1", null, 0, now, null),
                fan(ST, "1010", "D00036", "地面抽风机房主扇", "1", null, 0, now, null),
                // 5) 风门 1002 与单台未成对局扇：绝不配对
                fan(SR6, "1002", "001D01", "A4303回风巷风门1", "0", null, 0, now, null),
                fan(SR6, "1002", "001D02", "A4303回风巷风门2", "0", null, 0, now, null),
                fan(SR6, "1001", "099D01", "独头临时巷局扇", "1", null, 0, now, null));

        FanGroups.Index idx = FanGroups.build(sensors, Fx.rules());
        assertThat(idx.pairedGroups()).hasSize(5);

        FanGroup xktG = idx.groupOfSensor(XKT + "01KG1001D00307");
        assertThat(xktG).isNotNull();
        assertThat(xktG.realMembers()).hasSize(4);
        assertThat(xktG.summaryMembers()).extracting(Sensor::code).containsExactly(XKT + "01KG1001D00307");
        assertThat(xktG.displayName()).isEqualTo("110505材料巷掘进面");

        FanGroup xinanG = idx.groupOfSensor(XINAN + "01KG1004A08TX01");
        assertThat(xinanG).isNotNull();
        assertThat(xinanG.kind()).isEqualTo(SensorKind.FAN_LOCAL);
        assertThat(xinanG.realMembers()).hasSize(4);
        assertThat(idx.groupOfSensor(XINAN + "01KG1004A99TX01")).isNull(); // 压风机不配对

        FanGroup bggG = idx.groupOfSensor(BGG + "01KG1010A02TX04");
        assertThat(bggG).isNotNull();
        assertThat(bggG.kind()).isEqualTo(SensorKind.FAN_MAIN);
        assertThat(bggG.realMembers()).hasSize(4);
        assertThat(bggG.testMembers()).hasSize(1);

        FanGroup stLocal = idx.groupOfSensor(ST + "01KG1010D00057");
        assertThat(stLocal).isNotNull();
        assertThat(stLocal.kind()).isEqualTo(SensorKind.FAN_LOCAL);
        assertThat(stLocal.displayName()).isEqualTo("9303运输巷");

        FanGroup stMain = idx.groupOfSensor(ST + "01KG1010D00036");
        assertThat(stMain).isNotNull();
        assertThat(stMain.kind()).isEqualTo(SensorKind.FAN_MAIN);

        assertThat(idx.groupOfSensor(SR6 + "01KG1002001D01")).isNull(); // 风门不配对
        assertThat(idx.groupOfSensor(SR6 + "01KG1001099D01")).isNull(); // 独头单台不配对
    }

    @Test
    void 十五秒切换防抖与真同停触发及恢复_虚拟汇总与测试点卡1均不遮挡真同停(@TempDir Path dir) {
        FanDualStopDetector det = new FanDualStopDetector("xj", Fx.rules(), DetectProperties.defaults());

        // 1) 11:07:18 全部真实成员为 0（夏阔坦主备切换瞬间），11:07:20 备机启动（仅停 2 秒 < 15 秒）→ 不出同停
        assertThat(det.cycle(t(D + "11:07:18"), xktFans("0", "0", "0", "0", "1", t(D + "11:07:18")), Set.of(), List.of())).isEmpty();
        assertThat(det.pendingGraceGroupIds()).hasSize(1);
        assertThat(det.cycle(t(D + "11:07:20"), xktFans("0", "0", "1", "1", "1", t(D + "11:07:20")), Set.of(), List.of())).isEmpty();
        assertThat(det.pendingGraceGroupIds()).isEmpty();
        assertThat(det.current()).isEmpty();

        // 2) 单级运行（4 个里只要 1 个是 1）→ 不出同停
        assertThat(det.cycle(t(D + "11:10:00"), xktFans("1", "0", "0", "0", "0", t(D + "11:10:00")), Set.of(), List.of())).isEmpty();

        // 3) 真实同停：4 个真实成员从 11:20:00 起全为 0，即使 D00307 虚拟汇总卡在 1，满 15 秒后仍必须判出局扇同停
        assertThat(det.cycle(t(D + "11:20:00"), xktFans("0", "0", "0", "0", "1", t(D + "11:20:00")), Set.of(), List.of())).isEmpty();
        assertThat(det.cycle(t(D + "11:20:10"), xktFans("0", "0", "0", "0", "1", t(D + "11:20:10")), Set.of(), List.of())).isEmpty();
        List<Derived> fired = det.cycle(t(D + "11:20:15"), xktFans("0", "0", "0", "0", "1", t(D + "11:20:15")), Set.of(), List.of());
        assertThat(fired).hasSize(1);
        Derived d = fired.get(0);
        assertThat(d.sourceKind()).isEqualTo("PAIR_LOCAL_FAN");
        assertThat(d.targetKind).isEqualTo("GROUP");
        assertThat(d.start).isEqualTo(t(D + "11:20:00"));
        assertThat(d.active).isTrue();
        assertThat(d.ycbj).isEqualTo(RealtimeDetector.Ycbj.NOT_APPLICABLE);
        assertThat(d.address).isEqualTo("110505材料巷掘进面");
        assertThat(d.sensor).isEqualTo(XKT + "01KG1001033Z01"); // 代表测点，供查曲线

        // 4) 持久化 SQLite 并重启接回
        try (LocalDb local = LocalDb.open(dir.resolve("pair.db"))) {
            DerivedAlarmStore st = new DerivedAlarmStore(local, "2026-12-11");
            st.save(fired, 1000L);
            Derived.saved(fired, t(D + "11:20:15"));
            List<Derived> loaded = st.loadOpenPair("xj", t(D + "11:15:00"), Fx.rules());
            assertThat(loaded).hasSize(1);
            assertThat(loaded.get(0).groupId).isEqualTo(d.groupId);
            assertThat(loaded.get(0).sourceKind()).isEqualTo("PAIR_LOCAL_FAN");
            assertThat(st.loadUnmatchedRange(List.of(XKT), t(D + "11:00:00"), t(D + "12:00:00"), Fx.rules())).hasSize(1);

            FanDualStopDetector restarted = new FanDualStopDetector("xj", Fx.rules(), DetectProperties.defaults());
            restarted.restore(loaded);
            // 备机 11:22:00 恢复运行 → 按 GROUP_RECOVERED 结束
            List<Derived> closed = restarted.cycle(t(D + "11:22:00"), xktFans("0", "0", "1", "0", "1", t(D + "11:22:00")), Set.of(), List.of());
            assertThat(closed).hasSize(1);
            assertThat(closed.get(0).active).isFalse();
            assertThat(closed.get(0).closeReason).isEqualTo("GROUP_RECOVERED");
            assertThat(closed.get(0).end).isEqualTo(t(D + "11:22:00"));
        }

        // 5) 百贯沟主扇 4 个真实点全 0 满 15 秒且跨越两帧新读数，即使（测试）点卡在 1，也必须判出主扇同停 PAIR_MAIN_FAN
        FanDualStopDetector bggDet = new FanDualStopDetector("sg", Fx.rules(), DetectProperties.defaults());
        LocalDateTime bt1 = t(D + "11:30:00");
        LocalDateTime bt2 = t(D + "11:30:16");
        List<Sensor> bggStop1 = List.of(
                fan(BGG, "1010", "A02TX07", "主通风机1#风机1#电机", "0", null, 0, bt1, null),
                fan(BGG, "1010", "A02TX01", "主通风机1#风机2#电机", "0", null, 0, bt1, null),
                fan(BGG, "1010", "A02TX05", "主通风机2#风机1#电机", "0", null, 0, bt1, null),
                fan(BGG, "1010", "A02TX06", "主通风机2#风机2#电机", "0", null, 0, bt1, null),
                fan(BGG, "1010", "A02TX04", "主通风机1#风机1#电机（测试）", "1", null, 0, bt1, null));
        List<Sensor> bggStop2 = List.of(
                fan(BGG, "1010", "A02TX07", "主通风机1#风机1#电机", "0", null, 0, bt2, null),
                fan(BGG, "1010", "A02TX01", "主通风机1#风机2#电机", "0", null, 0, bt2, null),
                fan(BGG, "1010", "A02TX05", "主通风机2#风机1#电机", "0", null, 0, bt2, null),
                fan(BGG, "1010", "A02TX06", "主通风机2#风机2#电机", "0", null, 0, bt2, null),
                fan(BGG, "1010", "A02TX04", "主通风机1#风机1#电机（测试）", "1", null, 0, bt2, null));
        assertThat(bggDet.cycle(bt1, bggStop1, Set.of(), List.of())).isEmpty();
        List<Derived> mainStop = bggDet.cycle(bt2, bggStop2, Set.of(), List.of());
        assertThat(mainStop).hasSize(1);
        assertThat(mainStop.get(0).sourceKind()).isEqualTo("PAIR_MAIN_FAN");
        assertThat(SensorTypes.eventTypeName(mainStop.get(0).toEvent())).isEqualTo("主扇同停");
    }

    @Test
    void 防单帧冻结误报_一分钟周期矿井抓到切换瞬间单帧全0不误报_连续两帧真全停准确报出() {
        // 复现 2026-12-15 红山能源 110702 胶带运输顺槽：11:59:55 切换风机，11:59:57 一分钟上传恰好抓到全 0，
        // 随后 50 秒内读数时间冻结在 11:59:57，12:00:56 下一帧备机已是 1 → 绝不能误判同停！
        FanDualStopDetector det = new FanDualStopDetector("xj", Fx.rules(), DetectProperties.defaults());
        LocalDateTime frozenFrame = t(D + "11:59:57");
        List<Sensor> snap1 = xktFans("0", "0", "0", "0", "0", frozenFrame);

        assertThat(det.cycle(t(D + "12:00:00"), snap1, Set.of(), List.of())).isEmpty();
        assertThat(det.cycle(t(D + "12:00:10"), snap1, Set.of(), List.of())).isEmpty();
        assertThat(det.cycle(t(D + "12:00:20"), snap1, Set.of(), List.of())).isEmpty();
        assertThat(det.cycle(t(D + "12:00:40"), snap1, Set.of(), List.of())).isEmpty();
        assertThat(det.current()).isEmpty();
        assertThat(det.pendingGraceGroupIds()).hasSize(1);

        // 即使其中一台时间戳只比第一帧新 2 秒（同一次切换错峰），跨度不足 15 秒也不误报
        List<Sensor> skew2s = xktFans("0", "0", "0", "0", "0", t(D + "11:59:59"));
        assertThat(det.cycle(t(D + "12:00:50"), skew2s, Set.of(), List.of())).isEmpty();
        assertThat(det.current()).isEmpty();

        // 12:00:56 下一帧到达且备机启动（1）→ 清除观察窗，全程零误报
        assertThat(det.cycle(t(D + "12:00:56"), xktFans("0", "0", "0", "1", "1", t(D + "12:00:56")), Set.of(), List.of())).isEmpty();
        assertThat(det.pendingGraceGroupIds()).isEmpty();
        assertThat(det.current()).isEmpty();

        // 对比：连续两帧新读数（12:54:03 → 12:55:03，间隔 60 秒 >= 15 秒）全部为 0 → 立即判出真同停！
        assertThat(det.cycle(t(D + "12:54:05"), xktFans("0", "0", "0", "0", "0", t(D + "12:54:03")), Set.of(), List.of())).isEmpty();
        List<Derived> fired = det.cycle(t(D + "12:55:05"), xktFans("0", "0", "0", "0", "0", t(D + "12:55:03")), Set.of(), List.of());
        assertThat(fired).hasSize(1);
        assertThat(fired.get(0).sourceKind()).isEqualTo("PAIR_LOCAL_FAN");
        assertThat(fired.get(0).start).isEqualTo(t(D + "12:54:05"));
    }

    @Test
    void 采集器端到端_单机正常切换静默_伴生002断电与备机故障绝不静默() {
        Mine xktMine = new Mine(XKT, "夏阔坦", "xj", "xj", "榆树田煤矿");
        DbCollector c = new DbCollector("xj", "新疆库", List.of(xktMine), src, Fx.rules(), CollectProperties.defaults(),
                DetectProperties.defaults(), null, clock, Runnable::run, snap::set);
        LocalDateTime t1 = t(D + "11:00:00");
        setDbNow(t1);
        src.last.put(XKT, t1);

        // 1) 夏阔坦正常切备机：工作1/2=0(报001) + 备用1/2=1(也报001!)，无 002 断电 → 全部静默，大屏当前报警=0，suppressedEvents 留档
        src.sensors = new java.util.ArrayList<>(xktFans("0", "0", "1", "1", "1", t1));
        src.full = new java.util.ArrayList<>(List.of(
                new Alarm("A1", XKT + "01KG1001033Z01", XKT, "110505材料巷掘进面局部工作一级", "", "001", t1.minusMinutes(5), null, false, null, DbTime.fmt(t1)),
                new Alarm("A2", XKT + "01KG1001033Z03", XKT, "110505材料巷掘进面局部备用一级", "", "001", t1.minusMinutes(5), null, false, null, DbTime.fmt(t1))));
        c.realtimeCycle();
        MineFacts mf1 = snap.get().mines().get(XKT);
        assertThat(mf1.ongoing()).isEmpty();
        assertThat(mf1.events()).isEmpty();
        assertThat(mf1.suppressedEvents()).hasSize(2);

        // 2) 安全红线 1：工作1 伴生 002 断电 → 绝不静默！
        LocalDateTime t2 = t(D + "11:00:20");
        setDbNow(t2);
        src.last.put(XKT, t2);
        src.sensors = new java.util.ArrayList<>(xktFans("0", "0", "1", "1", "1", t2));
        src.changes = List.of(new Alarm("A3", XKT + "01KG1001033Z01", XKT, "110505材料巷掘进面局部工作一级", "", "002", t1.minusMinutes(5), null, false, null, DbTime.fmt(t2)));
        c.realtimeCycle();
        MineFacts mf2 = snap.get().mines().get(XKT);
        assertThat(mf2.ongoing()).hasSize(1);
        assertThat(mf2.ongoing().get(0).event().sensor()).isEqualTo(XKT + "01KG1001033Z01");
        assertThat(mf2.ongoing().get(0).companions()).contains("002");

        // 3) 安全红线 2：去掉 002，但备机 1/2 全部断线故障（ST_SENSOR_FAULT）→ 无可靠运行备机，工作1 的 001 绝不静默！
        LocalDateTime t3 = t(D + "11:01:00");
        setDbNow(t3);
        src.last.put(XKT, t3);
        src.sensors = new java.util.ArrayList<>(List.of(
                fan(XKT, "1001", "033Z01", "110505材料巷掘进面局部工作一级", "0", "001", 1, t3, "Z-" + XKT + "01KG1001033Z03"),
                fan(XKT, "1001", "033Z02", "110505材料巷掘进面局部工作二级", "0", null, 0, t3, "Z-" + XKT + "01KG1001033Z03"),
                fan(XKT, "1001", "033Z03", "110505材料巷掘进面局部备用一级", "1", "004", Codes.ST_SENSOR_FAULT, t3, "Z-" + XKT + "01KG1001033Z01"),
                fan(XKT, "1001", "033Z04", "110505材料巷掘进面局部备用二级", "1", "004", Codes.ST_SENSOR_FAULT, t3, "Z-" + XKT + "01KG1001033Z01")));
        src.full = new java.util.ArrayList<>(List.of(
                new Alarm("A4", XKT + "01KG1001033Z01", XKT, "110505材料巷掘进面局部工作一级", "", "001", t3.minusMinutes(1), null, false, null, DbTime.fmt(t3))));
        src.changes = List.of();
        c.reconcile();
        c.realtimeCycle();
        MineFacts mf3 = snap.get().mines().get(XKT);
        assertThat(mf3.ongoing()).extracting(a -> a.event().sensor()).contains(XKT + "01KG1001033Z01");
    }

    private void setDbNow(LocalDateTime dbTime) {
        clock.now = dbTime.minus(src.skew).atZone(DbTime.ZONE).toInstant();
    }

    @Test
    void 日表回放补算_2秒切换不出同停_20秒真同停准确补出() {
        Mine xktMine = new Mine(XKT, "夏阔坦", "xj", "xj", "榆树田煤矿");
        RealtimeDetector rt = new RealtimeDetector("xj", Fx.rules(), DetectProperties.defaults());
        FanDualStopDetector fan = new FanDualStopDetector("xj", Fx.rules(), DetectProperties.defaults());
        List<Sensor> meta = xktFans("1", "1", "0", "0", "1", t(D + "11:00:00"));
        MonitorBackfill bf = new MonitorBackfill(rt, fan, Fx.rules(), List.of(xktMine), meta,
                t(D + "11:05:00"), t(D + "11:10:00"), Duration.ofMinutes(35));

        String z1 = XKT + "01KG1001033Z01", z2 = XKT + "01KG1001033Z02", z3 = XKT + "01KG1001033Z03", z4 = XKT + "01KG1001033Z04";
        List<Monitor> rows = List.of(
                // 预热：工作运行、备用停
                new Monitor(z1, t(D + "11:04:00"), 0, "1"),
                new Monitor(z2, t(D + "11:04:00"), 0, "1"),
                new Monitor(z3, t(D + "11:04:00"), 0, "0"),
                new Monitor(z4, t(D + "11:04:00"), 0, "0"),
                // 11:06:00～11:06:02：2 秒主备切换间隙 → 不应出同停
                new Monitor(z1, t(D + "11:06:00"), 0, "0"),
                new Monitor(z2, t(D + "11:06:00"), 0, "0"),
                new Monitor(z3, t(D + "11:06:02"), 0, "1"),
                new Monitor(z4, t(D + "11:06:02"), 0, "1"),
                // 11:08:00～11:08:30：30 秒真全停 → 必须补出同停并收尾
                new Monitor(z3, t(D + "11:08:00"), 0, "0"),
                new Monitor(z4, t(D + "11:08:00"), 0, "0"),
                new Monitor(z1, t(D + "11:08:20"), 0, "0"),
                new Monitor(z1, t(D + "11:08:30"), 0, "1"));
        List<Derived> out = bf.feed(rows, t(D + "11:10:00"), List.of());
        assertThat(out).hasSize(1);
        Derived d = out.get(0);
        assertThat(d.sourceKind()).isEqualTo("PAIR_LOCAL_FAN");
        assertThat(d.backfilled).isTrue();
        assertThat(d.start).isEqualTo(t(D + "11:08:00"));
        assertThat(d.active).isFalse();
        assertThat(d.end).isEqualTo(t(D + "11:08:30"));
        assertThat(d.closeReason).isEqualTo("GROUP_RECOVERED");
    }

    @Test
    void 异常引擎_单机停机超30分钟且备机运行出橙色线索_12分钟正常切换与常态待机不误报() {
        AnomalyEngine engine = new AnomalyEngine(AnomalyProperties.defaults(), Fx.rules());
        LocalDateTime now = t(D + "11:30:00");
        List<Sensor> fans = xktFans("0", "0", "1", "1", "1", now);

        // 1) 仅停 12 分钟（正常主备切换试验）→ 0 条单机长停线索
        AlarmEvent sup12m = new AlarmEvent("k1", XKT, XKT + "01KG1001033Z01", "1001", null, "001",
                now.minusMinutes(12), null, false, "110505材料巷掘进面局部工作一级", "", null, null);
        MineFacts mf12 = new MineFacts(XKT, "夏阔坦", "榆树田煤矿", "xj", true, true, now, now, false,
                fans.size(), fans.size(), 1, List.of(), null, null, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), fans, List.of(), List.of(), List.of(), List.of(sup12m));
        assertThat(engine.evaluateMine(mf12, now)).noneMatch(f -> f.rule() == AnomalyEngine.RuleCode.SINGLE_FAN_LONG_STOP);

        // 2) 停满 35 分钟（工作1/2都报 001，备机1/2运行）→ 按组只出 1 条 MEDIUM 橙色线索
        AlarmEvent sup35m1 = new AlarmEvent("k1", XKT, XKT + "01KG1001033Z01", "1001", null, "001",
                now.minusMinutes(35), null, false, "110505材料巷掘进面局部工作一级", "", null, null);
        AlarmEvent sup35m2 = new AlarmEvent("k2", XKT, XKT + "01KG1001033Z02", "1001", null, "001",
                now.minusMinutes(35), null, false, "110505材料巷掘进面局部工作二级", "", null, null);
        MineFacts mf35 = new MineFacts(XKT, "夏阔坦", "榆树田煤矿", "xj", true, true, now, now, false,
                fans.size(), fans.size(), 1, List.of(), null, null, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), fans, List.of(), List.of(), List.of(), List.of(sup35m1, sup35m2));
        List<AnomalyEngine.Finding> findings = engine.evaluateMine(mf35, now).stream()
                .filter(f -> f.rule() == AnomalyEngine.RuleCode.SINGLE_FAN_LONG_STOP).toList();
        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).severity()).isEqualTo(AnomalyEngine.Severity.MEDIUM);
        assertThat(findings.get(0).title()).contains("35 分钟").contains("备机运行中");

        // 3) 常态轮换待机（1#主扇=0 无 warn，2#主扇=1 无 warn）→ 绝不误报
        List<Sensor> idleMain = List.of(
                fan(SR6, "1010", "001D01", "东部主通1一级", "0", null, 0, now, null),
                fan(SR6, "1010", "001D03", "东部主通2一级", "1", null, 0, now, null));
        MineFacts mfIdle = new MineFacts(SR6, "赛尔六矿", "赛尔能源六矿", "xj", true, true, now, now, false,
                2, 2, 1, List.of(), null, null, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), idleMain, List.of(), List.of(), List.of(), List.of());
        assertThat(engine.evaluateMine(mfIdle, now)).noneMatch(f -> f.rule() == AnomalyEngine.RuleCode.SINGLE_FAN_LONG_STOP);
    }

    private static List<Sensor> xktFans(String z1, String z2, String z3, String z4, String sum, LocalDateTime at) {
        String c1 = XKT + "01KG1001033Z01", c2 = XKT + "01KG1001033Z02", c3 = XKT + "01KG1001033Z03", c4 = XKT + "01KG1001033Z04";
        return List.of(
                fan(XKT, "1001", "033Z01", "110505材料巷掘进面局部工作一级", z1, "0".equals(z1) ? "001" : null, "0".equals(z1) ? 1 : 0, at,
                        "Z-" + c2 + ":Z-" + c3 + ":Z-" + c4),
                fan(XKT, "1001", "033Z02", "110505材料巷掘进面局部工作二级", z2, "0".equals(z2) ? "001" : null, "0".equals(z2) ? 1 : 0, at,
                        "Z-" + c1 + ":Z-" + c3 + ":Z-" + c4),
                fan(XKT, "1001", "033Z03", "110505材料巷掘进面局部备用一级", z3, "1".equals(z3) ? "001" : null, "1".equals(z3) ? 1 : 0, at,
                        "Z-" + c1 + ":Z-" + c2 + ":Z-" + c4),
                fan(XKT, "1001", "033Z04", "110505材料巷掘进面局部备用二级", z4, "1".equals(z4) ? "001" : null, "1".equals(z4) ? 1 : 0, at,
                        "Z-" + c1 + ":Z-" + c2 + ":Z-" + c3),
                fan(XKT, "1001", "D00307", "110505材料巷掘进工作面局扇", sum, "0".equals(sum) ? "001" : null, 0, at, null));
    }

    private static Sensor fan(String mine, String type, String tail, String addr, String other, String warn, int status,
            LocalDateTime at, String relate) {
        return new Sensor(mine + "01KG" + type + tail, mine, mine + "-S1", type, addr, null, "", null, other, warn, status,
                at, "开", "停", null, null, null, null, "KG", null, relate);
    }
}
