package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import com.xkjt.aqjk.screen.Rows.Station;

class StationStatusTest {
    private final LocalDateTime now = Fx.t("2026-12-13 02:00:00");
    private final List<Station> rows = List.of(
            new Station("A", "S1", "回风", now.minusMinutes(30), "1", "2"),
            new Station("A", "S1", "旧站", now.minusMinutes(45), "0", "1"),
            new Station("B", "S1", "别矿同码", now, "0", "1"),
            new Station("A", "S2", "配电", now, "0", "0"),
            new Station("A", "S3", "旧数据", now.minusMinutes(31), "0", "1"),
            new Station("A", "S4", "重复", now, "0", "1"),
            new Station("A", "S4", "重复", now, "1", "1"));

    @Test
    void 只取本矿关联分站_按时间去重_按标准翻译_冲突不报正常() {
        var status = StationStatus.forMine("A", Set.of("S1", "S2", "S4"), rows, now, false, 30);
        assertThat(status).extracting(StationStatus::communication).containsExactly("通讯中断", "通讯正常", "未知");
        assertThat(status).extracting(StationStatus::power).containsExactly("电源故障", "直流供电", "交流供电");
        assertThat(status.get(0).address()).isEqualTo("回风");
    }

    @Test
    void 采集失败和无关联分开_过期和离线不当实时状态() {
        assertThat(StationStatus.forMine("A", Set.of("S1"), null, now, false, 30)).isNull();
        assertThat(StationStatus.forMine("A", Set.of(), rows, now, false, 30)).isEmpty();
        var missing = StationStatus.forMine("A", Set.of("S3", "S9"), rows, now, false, 30);
        assertThat(missing).extracting(StationStatus::note).containsExactly("数据过期", "未匹配");
        assertThat(missing).allMatch(s -> s.power() == null && s.communication() == null);
        var offline = StationStatus.forMine("A", Set.of("S2"), rows, now, true, 30).get(0);
        assertThat(offline.note()).isEqualTo("矿井离线");
        assertThat(offline.communication()).isNull();
    }
}
