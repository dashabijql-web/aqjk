package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
    private static List<Finding> observe(LocalDateTime seen, LocalDateTime pointTime) {
        var sensor=Fx.sensor(MINE,"0004","T1","回风测试",1d,null,0,pointTime,24d);
        Map<String,LocalDateTime> last=seen==null ? Map.of() : Map.of(MINE,seen);
        var ok=DbSnapshot.Part.NEVER.ok(Instant.now());
        var snapshot=new SnapshotBuilder(Fx.rules(),CollectProperties.defaults()).build(new SnapshotBuilder.Input(
                "sg","陕甘库",1,Instant.now(),NOW,Fx.SG_MINES,List.of(sensor,FAN),last,last,List.of(),null,ok,ok,ok,ok));
        return ReviewRules.scan(snapshot.mines().get(MINE),NOW,Fx.rules(),5,5);
    }
    @Test void 停传严格超过时限才提示_恢复后只核未恢复的点() {
        assertThat(observe(null,null)).isEmpty();
        assertThat(observe(NOW,null)).isEmpty();
        assertThat(observe(NOW.minusMinutes(10),NOW.minusMinutes(30))).isEmpty();
        assertThat(observe(NOW.minusMinutes(10).minusSeconds(1),NOW.minusHours(1))).singleElement()
                .matches(f -> f.rule().equals("MINE_GAP") && f.sensor().isEmpty() && f.magnitude()==10);
        assertThat(observe(NOW,NOW.minusMinutes(30).minusSeconds(1))).singleElement()
                .matches(f -> f.rule().equals("POINT_GAP") && f.sensor().equals(GAS.code()) && f.magnitude()==30);
        assertThat(observe(NOW,NOW)).isEmpty();
        assertThat(observe(NOW,NOW.plusSeconds(34))).isEmpty();
    }
    @Test void 同点同刻只计一次_模拟量与开关分开_时窗左开右闭() {
        List<AlarmEvent> list = new ArrayList<>();
        for (var point : List.of(GAS, FAN)) for (int n : new int[]{0,1,2,3,4,4,60,-1}) for (String type : List.of("001","004"))
            list.add(new AlarmEvent("k", MINE, point.code(), point.type(), null, type, NOW.minusMinutes(n), null, false, "巷", "", null, null));
        assertThat(ReviewRules.scan(mine(false,list), NOW, Fx.rules(), 5, 5)).extracting(Finding::rule)
                .containsExactlyInAnyOrder("POINT_GAP", "BREAKS", "BREAKS", "OVERS");
        assertThat(ReviewRules.scan(mine(false,list), NOW, Fx.rules(), 6, 6)).singleElement().matches(f -> f.magnitude()==31);
    }
    @Test void 迟报按矿报时刻回看每个窗口_跨日按末条归属_不重复() {
        var events = new ArrayList<AlarmEvent>();
        var last = NOW.minusHours(1).minusSeconds(30);
        for (int offset : new int[]{3600,3599,900,600,300,0,0})
            events.add(new AlarmEvent("k", MINE, GAS.code(), GAS.type(), null, "004", last.minusSeconds(offset), null, false, "巷", "", null, null));
        var at = last.plusSeconds(40);
        events.add(new AlarmEvent("next", MINE, GAS.code(), GAS.type(), null, "004", at, null, false, "巷", "", null, null));
        var found = ReviewRules.scan(mine(false,events), NOW, Fx.rules(), 5, 5).stream()
                .filter(r -> r.rule().equals("BREAKS")).toList();
        assertThat(found).hasSize(2);
        assertThat(found).anyMatch(r -> r.magnitude()==5 && r.observed().equals(last) && r.start().equals(last.minusSeconds(3599)));
        assertThat(found).anyMatch(r -> r.magnitude()==5 && r.observed().equals(at) && r.start().equals(last.minusSeconds(900)));
        assertThat(ReviewRules.scan(mine(false,events), NOW.plusDays(2), Fx.rules(), 5, 5))
                .noneMatch(r -> r.rule().equals("BREAKS"));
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
