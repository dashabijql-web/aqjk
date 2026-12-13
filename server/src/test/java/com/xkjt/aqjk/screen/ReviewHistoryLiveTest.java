package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.Role;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDbs;
import com.xkjt.aqjk.oracle.OracleProperties;

/** 按开发实例复核记录定位历史样本。只读原表，平台判定库用空的临时库。 */
@EnabledIfSystemProperty(named = "aqjk.review.history.live", matches = "true")
class ReviewHistoryLiveTest {
    @Test void 频繁断线查得到五次起报及各自结束(@TempDir Path dir) throws Exception {
        check(dir, "天山俄矿", new Db("新疆库", null, null, null, "新疆联网（新疆库，aqjk 只读）", "XJLW"), ctx -> {
            var first = DbTime.parse("2026-12-11 15:19:52");
            var last = DbTime.parse("2026-12-11 16:02:12");
            var ids = ctx.events().load(ctx.scope(), ctx.mine(), first, first.plusSeconds(1)).events().stream()
                    .filter(e -> e.fromMine() && "004".equals(e.type()) && first.equals(e.start()))
                    .map(AlarmEvent::sensor).distinct().toList();
            assertThat(ids).hasSize(1);
            var view = ctx.history().query(ctx.scope(), ids.get(0), DbTime.fmt(first.minusMinutes(30)), DbTime.fmt(last.plusMinutes(30)));
            assertThat(view.missingDates()).isEmpty();
            assertThat(view.series().rows()).isNotEmpty();
            assertThat(view.events()).filteredOn(e -> "004".equals(e.type()))
                    .allMatch(e -> "MINE".equals(e.source()) && "FAULT".equals(e.level()) && !e.ongoing())
                    .extracting(e -> e.start() + "/" + e.end()).containsExactly(
                            "2026-12-11 16:02:12/2026-12-11 16:10:45", "2026-12-11 15:59:19/2026-12-11 15:59:40",
                            "2026-12-11 15:37:03/2026-12-11 15:37:19", "2026-12-11 15:33:41/2026-12-11 15:36:44",
                            "2026-12-11 15:19:52/2026-12-11 15:32:13");
        });
    }

    @Test void 两处开关量缺口不跨段保持也不产生矿报(@TempDir Path dir) throws Exception {
        check(dir, "郭家河", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"), ctx -> {
            var before = DbTime.parse("2026-12-13 12:06:53");
            var after = DbTime.parse("2026-12-13 12:49:37");
            var ids = ctx.source().monitor(ctx.mine().code(), before, before.plusSeconds(1)).stream()
                    .map(Rows.Monitor::sensor).distinct().toList();
            var points = ctx.mine().points().stream().filter(p -> ids.contains(p.code()) && Set.of("1009", "1011").contains(p.type())).toList();
            assertThat(points).extracting(MinePoints.Point::type).containsExactlyInAnyOrder("1009", "1011");
            for (var p : points) {
                var view = ctx.history().query(ctx.scope(), p.code(), DbTime.fmt(before.minusMinutes(30)), "2026-12-13 13:19:12");
                assertThat(view.missingDates()).isEmpty();
                assertThat(view.events()).isEmpty();
                assertThat(view.series().mode()).isEqualTo("SWITCH");
                var rows = view.series().rows();
                var left = rows.stream().filter(r -> DbTime.fmt(before).equals(r.until())).findFirst().orElseThrow();
                var right = rows.get(rows.indexOf(left) + 1);
                assertThat(right.time()).isEqualTo(DbTime.fmt(after));
                assertThat(right.segment()).isGreaterThan(left.segment());
                var blank = ctx.history().query(ctx.scope(), p.code(), DbTime.fmt(before.plusSeconds(1)), DbTime.fmt(after));
                assertThat(blank.missingDates()).isEmpty();
                assertThat(blank.series().rows()).isEmpty();
                assertThat(blank.events()).isEmpty();
            }
        });
    }

    @Test void 管道一氧化碳的同秒重传和统计不填充原始缺口(@TempDir Path dir) throws Exception {
        check(dir, "郭家河", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"), ctx -> {
            var before = DbTime.parse("2026-12-13 15:01:06");
            var after = DbTime.parse("2026-12-13 15:43:49");
            var ids = ctx.source().monitor(ctx.mine().code(), before, before.plusSeconds(1)).stream()
                    .map(Rows.Monitor::sensor).distinct().toList();
            var points = ctx.mine().points().stream().filter(p -> ids.contains(p.code()) && "0038".equals(p.type())).toList();
            assertThat(points).hasSize(1);
            var code = points.get(0).code();
            var raw = ctx.history().query(ctx.scope(), code, DbTime.fmt(before), DbTime.fmt(after.plusSeconds(1)));
            assertThat(raw.missingDates()).isEmpty();
            assertThat(raw.events()).isEmpty();
            assertThat(raw.series().mode()).isEqualTo("RAW");
            assertThat(raw.series().duplicates()).isGreaterThanOrEqualTo(61);
            assertThat(raw.series().conflicts()).isZero();
            assertThat(raw.series().rows()).allMatch(r -> !r.missing() && r.value() == 0)
                    .extracting(HistoryView.Row::time).containsExactly(DbTime.fmt(before), DbTime.fmt(after));
            assertThat(raw.series().rows()).extracting(HistoryView.Row::segment).containsExactly(0, 1);
            var stats = ctx.history().query(ctx.scope(), code, DbTime.fmt(after.minusDays(1)), DbTime.fmt(after.plusSeconds(1)));
            assertThat(stats.series().mode()).isEqualTo("STATS");
            assertThat(stats.series().rows()).filteredOn(r -> r.time().compareTo(DbTime.fmt(before)) > 0)
                    .hasSize(8).allMatch(r -> r.value() == 0 && r.min() == 0 && r.avg() == 0);
        });
    }

    private record Context(AuthorizedMines scope, MineFacts mine, OracleSource source, HistoryEvents events, PointHistory history) {}

    private void check(Path dir, String name, Db config, java.util.function.Consumer<Context> verify) throws Exception {
        var mine = ScreenLiveTest.MINES.stream().filter(m -> name.equals(m.name())).findFirst().orElseThrow();
        var key = mine.db();
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(key, config), List.of(mine), Fx.rawRules(), ScreenProjectorTest.REGIONS);
        var user = new AqjkUser(1, "test", "test", Role.VIEWER, false, Set.of(mine.code()), 1, 1, true, true, true, true);
        var scope = new MineAccessGuard(props).require(user, mine.code());
        var oracle = new OracleDbs(new DbSettings(props), props, OracleProperties.defaults());
        try (var local = LocalDb.open(dir.resolve("review-history.db"))) {
            var db = oracle.get(key);
            db.refreshTablesAsync("复核历史抽查");
            for (int i = 0; i < 100 && !db.tables().loaded(); i++) Thread.sleep(100);
            assertThat(db.tables().loaded()).isTrue();
            var rules = new SensorRules(props.rules());
            var src = new OracleSource(db, List.of(mine), 35, rules.gasTypes(List.of(mine.code())));
            var rt = src.realtime(null);
            var ok = DbSnapshot.Part.NEVER.ok(Instant.now());
            var snap = new SnapshotBuilder(rules, CollectProperties.defaults()).build(new SnapshotBuilder.Input(key, key, 1,
                    Instant.now(), rt.now(), List.of(mine), rt.sensors(), rt.lastUpload(), rt.lastUpload(), List.of(), new StatBook(),
                    ok, DbSnapshot.Part.NEVER, DbSnapshot.Part.NEVER, DbSnapshot.Part.NEVER));
            var projector = new ScreenProjector(() -> List.of(snap), props);
            var events = new HistoryEvents(oracle, local, props, DetectProperties.defaults());
            verify.accept(new Context(scope, projector.facts(scope), src, events, new PointHistory(projector, oracle, events)));
        } finally {
            oracle.destroy();
        }
    }
}
