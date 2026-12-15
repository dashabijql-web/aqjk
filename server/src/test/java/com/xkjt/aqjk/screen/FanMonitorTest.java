package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.screen.FanMonitor.Kind;
import com.xkjt.aqjk.screen.Rows.Sensor;

class FanMonitorTest {
    private static final String MINE = Fx.GJH;
    private static final LocalDateTime NOW = Fx.t("2026-12-15 10:00:00");

    @Test
    void relate优先并按位置归组_测试点和关联点不参与同停阻断() {
        Sensor a = Fx.switchSensor(MINE, "1001", "A", "掘进一队局扇主机", "0", null, 0, NOW, "开", "停");
        Sensor b = new Sensor(a.code().substring(0, 20) + "B", MINE, "S1", "1001", "掘进一队局扇备机", null, null,
                null, "0", null, 0, NOW, "开", "停", null, null, null, null, "KG", "Z-" + a.code());
        Sensor auxiliary = new Sensor(a.code().substring(0, 20) + "D00A", MINE, "S1", "1001", "掘进一队局扇关联", null, null,
                null, "1", null, 0, NOW, "开", "停", null, null, null, null, "KG", "Z-" + a.code());
        var groups = FanMonitor.group(List.of(a, b, auxiliary), Fx.rules(), NOW, Set.of());
        assertThat(groups).singleElement().satisfies(g -> {
            assertThat(g.kind()).isEqualTo(Kind.LOCAL);
            assertThat(g.members()).hasSize(3);
            assertThat(g.members().stream().filter(m -> !m.auxiliary()).count()).isEqualTo(2);
            assertThat(g.allStopped()).isTrue();
        });
    }

    @Test
    void 位置回退按主备后缀归组_单台不生成同停组() {
        Sensor a = Fx.switchSensor(MINE, "1001", "A", "南翼局扇主机", "0", null, 0, NOW, "开", "停");
        Sensor b = Fx.switchSensor(MINE, "1001", "B", "南翼局扇备用机", "1", null, 0, NOW, "开", "停");
        var groups = FanMonitor.group(List.of(a, b), Fx.rules(), NOW, Set.of());
        assertThat(groups).singleElement().satisfies(g -> assertThat(g.allStopped()).isFalse());
        assertThat(FanMonitor.group(List.of(a), Fx.rules(), NOW, Set.of())).isEmpty();
    }

    @Test
    void 备用机后缀与一级二级后缀会归到同一组() {
        Sensor a = Fx.switchSensor(MINE, "1010", "A", "主通风机一级", "0", null, 0, NOW, "开", "停");
        Sensor b = Fx.switchSensor(MINE, "1010", "B", "主通风机二级备用机", "0", null, 0, NOW, "开", "停");
        assertThat(FanMonitor.group(List.of(a, b), Fx.rules(), NOW, Set.of())).singleElement()
                .satisfies(g -> assertThat(g.kind()).isEqualTo(Kind.MAIN));
    }
}
