package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.ReviewRules.Finding;

class ReviewTest {
    static final LocalDateTime NOW = Fx.t("2026-12-12 01:00:00");
    static final String MINE = Fx.XINAN;
    private static final Rows.Sensor GAS = Fx.sensor(MINE, "0004", "T1", "回风测试", 1d, null, 0, NOW.minusMinutes(31), 24d);
    private static final Rows.Sensor FAN = Fx.switchSensor(MINE, "1001", "S1", "风机", "1", null, 0, NOW, "开", "停");
    private static MineFacts mine(boolean offline, List<AlarmEvent> events) {
        var points = List.of(GAS, FAN).stream().map(s -> MinePoints.point(s, Fx.rules(), null, offline, !offline, false, null)).toList();
        return new MineFacts(MINE, "新安", "新安", "sg", true, true, NOW, NOW.minusMinutes(11), offline, 2, 1, 1,
                List.of(), null, null, List.of(), List.of(), events, List.of(), List.of(), List.of(), points, List.of());
    }
    @Test void 全矿离线不逐点报_采集失败或过期不更新() {
        assertThat(ReviewRules.scan(mine(true, List.of()), NOW, Fx.rules(), 5, 5)).singleElement()
                .matches(r -> r.rule().equals("MINE_GAP") && r.magnitude() == 11);
        var now = Instant.now();
        assertThat(ReviewJob.fresh(DbSnapshot.Part.NEVER, now)).isFalse();
        assertThat(ReviewJob.fresh(DbSnapshot.Part.NEVER.ok(now.minusSeconds(61)), now)).isFalse();
        assertThat(ReviewJob.fresh(DbSnapshot.Part.NEVER.ok(now), now)).isTrue();
    }
    @Test void 同点同刻只计一次_模拟量与开关分开_时窗左开右闭() {
        List<AlarmEvent> list = new ArrayList<>();
        for (var point : List.of(GAS, FAN)) for (int n : new int[]{0,1,2,3,4,4,60,-1}) for (String type : List.of("001","004"))
            list.add(new AlarmEvent("k", MINE, point.code(), point.type(), null, type, NOW.minusMinutes(n), null, false, "巷", "", null, null));
        assertThat(ReviewRules.scan(mine(false,list), NOW, Fx.rules(), 5, 5)).extracting(Finding::rule)
                .containsExactlyInAnyOrder("POINT_GAP", "BREAKS", "BREAKS", "OVERS");
        assertThat(ReviewRules.scan(mine(false,list), NOW, Fx.rules(), 6, 6)).singleElement().matches(f -> f.magnitude()==31);
    }
    @Test void 同日留最强证据_次日分开_读库按矿限时(@TempDir Path dir) {
        try (var db = LocalDb.open(dir.resolve("review.db"))) {
            ReviewStore store = new ReviewStore(db);
            for (int n : new int[]{5,8,6}) store.save(List.of(
                    new Finding(MINE, "s", "测试", "BREAKS", NOW.minusMinutes(n), NOW, n, "证据"),
                    new Finding(Fx.GJH, "s", "同库其他矿", "BREAKS", NOW, NOW, n, "其他"),
                    new Finding(MINE, "s", "测试", "BREAKS", NOW, NOW.plusDays(1), n, "次日")));
            assertThat(store.between(Set.of(MINE), NOW, NOW.plusDays(1))).singleElement().matches(r -> r.magnitude()==8 && r.evidence().equals("证据"));
            assertThat(store.between(Set.of(MINE), NOW, NOW.plusDays(2))).hasSize(2);
            assertThat(store.between(Set.of(), NOW, NOW.plusDays(2))).isEmpty();
        }
    }
}
