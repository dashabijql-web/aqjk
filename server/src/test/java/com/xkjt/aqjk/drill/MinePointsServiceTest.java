package com.xkjt.aqjk.drill;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.drill.MinePointsService.MinePointsView;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.DbSnapshot;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Station;
import com.xkjt.aqjk.screen.SensorKind;
import com.xkjt.aqjk.screen.SensorRules;

/** D 单矿页纯内存投影测试：验证分站状态矩阵、传感器排序、告警优先置顶与矿上填报原因带出。 */
class MinePointsServiceTest {

    private static final String XINAN = "620823009201";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 14, 0, 0);

    private static SensorRules rules() {
        return new SensorRules(new AqjkProperties.Rules(
                List.of("0001", "0011", "0043"), Map.of(), List.of("0004"), List.of("管道", "管路", "埋管"),
                new AqjkProperties.LocalFan("1004", List.of("局扇"), List.of("压风机")), 30,
                List.of("0012"), List.of("0003"), List.of("电机"), List.of("1001"), List.of("1010"),
                List.of("馈电"), 10));
    }

    @Test
    void 正确投影分站矩阵_测点状态排序与矿上原因处置() {
        String sCo = XINAN + "01MN000401";
        String sCh4 = XINAN + "01MN000101";
        String sFan = XINAN + "01KG100101";

        Sensor co = new Sensor(sCo, XINAN, XINAN + "00001", "0004", "一采区轨道上山回风", 24.0, "ppm",
                45.0, null, "001", 1, NOW.minusSeconds(15), null, null, null, 20.0, null, 50.0, "MN", 18.0);
        Sensor ch4 = new Sensor(sCh4, XINAN, XINAN + "00001", "0001", "1101采面回风", 1.0, "%CH4",
                0.15, null, null, 0, NOW.minusSeconds(20), null, null, null, 0.8, null, 1.5, "MN", 0.7);
        Sensor fan = new Sensor(sFan, XINAN, XINAN + "00002", "1001", "1101掘进面1#局扇", null, "",
                null, "1", null, 0, NOW.minusSeconds(10), "开", "停", null, null, null, null, "KG", null);

        Station st1 = new Station(XINAN + "00001", XINAN, "一采区变电所1#分站", "0", "1", NOW.minusSeconds(10));
        Station st2 = new Station(XINAN + "00002", XINAN, "二采区2#分站", "0", "2", NOW.minusSeconds(10)); // 直流备电

        AlarmEvent liveCo = new AlarmEvent(sCo + "|001|2026-12-13 13:55:00", XINAN, sCo, "0004", SensorKind.CO,
                "001", NOW.minusMinutes(5), null, false, "一采区轨道上山回风", "ppm", 45.0, 24.0,
                AlarmEvent.MINE, null, 1, false, false, null, false,
                new AlarmEvent.MineReport("放炮炮烟扩散", "加强局部通风稀释", NOW.minusMinutes(2), "张值班"));
        LiveAlarm live = new LiveAlarm(liveCo, List.of(), 45.0, null, null, false, null, null);

        List<KindCount> kinds = Arrays.stream(SensorKind.values()).map(k -> new KindCount(k, 1, 1)).toList();
        MineFacts mf = new MineFacts(XINAN, "新安", "新安煤矿", "sg", true, true, NOW, NOW, false,
                3, 3, 2, kinds, new MineFacts.GasAt(0.15, 1.0, "1101采面回风", sCh4),
                new MineFacts.GasAt(45.0, 24.0, "一采区轨道上山回风", sCo),
                List.of(0.15), List.of(45.0), List.of(liveCo), List.of(live), List.of(), List.of(),
                List.of(ch4, fan, co), List.of(st1, st2),
                List.of(new MineFacts.TrendPeak(0.15, sCh4, "1101采面回风", "2026-12-13 13:55:00")),
                List.of(new MineFacts.TrendPeak(45.0, sCo, "一采区轨道上山回风", "2026-12-13 13:55:00")));
        DbSnapshot snap = new DbSnapshot("sg", "陕甘库", 1L, Instant.now(), NOW,
                DbSnapshot.Part.NEVER, DbSnapshot.Part.NEVER, DbSnapshot.Part.NEVER, DbSnapshot.Part.NEVER,
                Map.of(XINAN, mf));

        MinePointsView view = MinePointsService.project(snap, mf, rules());
        assertThat(view.mine().code()).isEqualTo(XINAN);
        assertThat(view.mine().ch4TrendPeaks()).hasSize(1);
        assertThat(view.mine().ch4TrendPeaks().get(0).sensor()).isEqualTo(sCh4);
        assertThat(view.mine().ongoingAlarms()).isEqualTo(1);
        assertThat(view.mine().stationsTotal()).isEqualTo(2);
        assertThat(view.mine().stationsAbnormal()).isEqualTo(2); // st1 有报警(warn)，st2 直流备电(warn)

        // 报警测点 CO 必须排第一位，且带出复电值 RECOVER_MAX 与矿上填报原因
        assertThat(view.points()).hasSize(3);
        assertThat(view.points().get(0).code()).isEqualTo(sCo);
        assertThat(view.points().get(0).statusState()).isEqualTo("alarm");
        assertThat(view.points().get(0).recoverMax()).isEqualTo(18.0);
        assertThat(view.points().get(0).ongoingAlarm().report().reason()).isEqualTo("放炮炮烟扩散");

        // 开关量正确映射国家字典状态文本
        assertThat(view.points()).anySatisfy(p -> {
            assertThat(p.code()).isEqualTo(sFan);
            assertThat(p.analog()).isFalse();
            assertThat(p.stateText()).isEqualTo("开");
        });

        // 直流备电分站标注正确
        assertThat(view.stations()).anySatisfy(st -> {
            assertThat(st.code()).isEqualTo(XINAN + "00002");
            assertThat(st.powerStatus()).isEqualTo("2");
            assertThat(st.powerName()).isEqualTo("直流备电");
            assertThat(st.state()).isEqualTo("warn");
        });
    }
}
