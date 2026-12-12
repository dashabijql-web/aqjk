package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AlarmCenterTest {
    private static final LocalDateTime T = LocalDateTime.of(2026, 12, 11, 0, 0);
    private static AlarmEvent event(String key, String type, int second, Integer end) {
        return new AlarmEvent(key, "a", "point", "0004", SensorKind.CO, type, T.plusSeconds(second),
                end == null ? null : T.plusSeconds(end), end != null, "回风", "ppm", 25d, 24d);
    }
    private static List<AlarmCenter.Row> rows(List<AlarmEvent> events, boolean raw) {
        return AlarmCenter.group("a", new HistoryEvents.Result(events, Set.of("active")), T.plusHours(1), T, T.plusHours(1),
                raw ? AlarmTally.Merge.NONE : TallyProperties.defaults().merge());
    }
    @Test void 同刻伴生只算一次_保留孤儿与填报_同档再报可切换() {
        var list = List.of(event("1", "001", 1, 20), event("2", "002", 1, null),
                event("3", "001", 25, 32).withReport(new MineReport("原因", "处置", null)));
        var row = rows(list, false).get(0);
        assertThat(rows(list, false)).hasSize(1);
        assertThat(row.items()).hasSize(3);
        assertThat(row.items().get(2).report().reason()).isEqualTo("原因");
        assertThat(row.missingEnd()).isTrue();
        assertThat(row.ongoing()).isFalse();
        assertThat(row.end()).isNull();
        assertThat(row.gasOver()).isTrue();
        assertThat(rows(list, true)).hasSize(2);
    }
    @Test void 真正进行中的跨窗保留_不跨天合并_右开_结束倒挂不算已恢复() {
        var list = List.of(event("active", "001", -1, null), event("old", "004", -10, null),
                event("2", "001", 0, 10), event("3", "001", 3600, null), event("4", "007", 30, 29));
        var rows = rows(list, false);
        assertThat(rows).hasSize(3);
        assertThat(rows.stream().filter(AlarmCenter.Row::carried).toList()).singleElement().matches(AlarmCenter.Row::ongoing);
        assertThat(rows.stream().filter(AlarmCenter.Row::missingEnd).toList()).singleElement().matches(r -> r.level().equals("INFO"));
        assertThat(rows.stream().filter(r -> r.end() != null).toList()).singleElement().matches(r -> r.end().endsWith("00:00:10"));
    }
}
