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
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDbs;
import com.xkjt.aqjk.oracle.OracleProperties;
import com.xkjt.aqjk.screen.DbSnapshot.Part;

/** 只读联库抽查。用临时本机库，默认不执行。 */
@EnabledIfSystemProperty(named = "aqjk.history.live", matches = "true")
class PointHistoryLiveTest {
    @Test
    void checkThree(@TempDir Path dir) throws Exception {
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj", new Db("新疆库", null, null, null, "新疆联网（新疆库，aqjk 只读）", "XJLW"),
                "sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"),
                "tg", new Db("托管库", null, null, null, "托管矿井（aqjk 只读）", "MKTG")),
                ScreenLiveTest.MINES, Fx.rawRules(), ScreenProjectorTest.REGIONS);
        var oracle = new OracleDbs(new DbSettings(props), props, OracleProperties.defaults());
        var rules = new SensorRules(props.rules());
        var guard = new MineAccessGuard(props);
        try (var local = LocalDb.open(dir.resolve("history.db"))) {
            var events = new HistoryEvents(oracle, local, props, DetectProperties.defaults());
            var dailyRows = new java.util.ArrayList<BriefFacts.MineDay>();
            for (String key : List.of("sg", "xj", "tg")) {
                var db = oracle.get(key);
                db.refreshTablesAsync("历史联测");
                for (int i = 0; i < 100 && !db.tables().loaded(); i++) Thread.sleep(100);
                var mines = oracle.mines(key);
                var src = new OracleSource(db, mines, 35, rules.gasTypes(mines.stream().map(AqjkProperties.Mine::code).toList()));
                var rt = src.realtime(null);
                var ok = Part.NEVER.ok(Instant.now());
                var snap = new SnapshotBuilder(rules, CollectProperties.defaults()).build(new SnapshotBuilder.Input(key, key, 1,
                        Instant.now(), rt.now(), mines, rt.sensors(), rt.lastUpload(), rt.lastUpload(), List.of(), new StatBook(),
                        ok, ok, ok, Part.NEVER));
                var projector = new ScreenProjector(() -> List.of(snap), props);
                var service = new PointHistory(projector, oracle, events);
                String mine = Boolean.getBoolean("aqjk.yuhua.live") && key.equals("tg") ? "141026014453" : mines.get(0).code();
                var scope = guard.require(new AqjkUser(1, "test", "test", Role.VIEWER, false, Set.of(mine), 1, 1,
                        true, true, true, true), mine);
                var points = projector.points(scope).points();
                var end = rt.now().withSecond(0).withNano(0);
                // 对照要读两次日表，避开最新几分钟仍会补传的区间。
                var historyEnd = end.minusMinutes(30);
                if (Boolean.getBoolean("aqjk.curve.live")) {
                    var dirOut = Path.of(System.getProperty("aqjk.curve.out")).toRealPath();
                    if (dirOut.startsWith(Path.of("..").toRealPath())) throw new IllegalArgumentException("曲线样本只存仓库外");
                    var picked = System.getProperty("aqjk.curve." + key);
                    if (picked == null) continue;
                    var one = guard.require(new AqjkUser(1,"test","test",Role.VIEWER,false,Set.of(picked),1,1,
                            true,true,true,true),picked);
                    var ref = new java.util.concurrent.atomic.AtomicReference<DbSnapshot>();
                    var collector = new DbCollector(key,key,mines,src,rules,CollectProperties.defaults(),DetectProperties.defaults(),null,
                            java.time.Clock.system(DbTime.ZONE),Runnable::run,ref::set);
                    collector.realtimeCycle();
                    collector.statsCycle();
                    var dbSnap = ref.get();
                    assertThat(dbSnap.stats().loaded() && dbSnap.realtime().loaded() && dbSnap.alarms().loaded()).isTrue();
                    var screen = new ScreenProjector(() -> List.of(dbSnap), props).project(one);
                    var m = screen.mines().get(0);
                    assertThat(m.code()).isEqualTo(picked);
                    var sample = Map.of("updateTime",screen.updateTime(),"mines",List.of(Map.of("code",picked,
                            "ch4Trend",m.ch4Trend(),"coTrend",m.coTrend())));
                    java.nio.file.Files.writeString(dirOut.resolve(key+".json"),tools.jackson.databind.json.JsonMapper.builder().build()
                            .writeValueAsString(sample),java.nio.file.StandardOpenOption.CREATE_NEW);
                    System.out.printf("CURVE %s %s%n", key, screen.updateTime());
                    continue;
                }
                if (Boolean.getBoolean("aqjk.brief.live")) {
                    var day = end.toLocalDate().minusDays(1);
                    var store = new BriefStore(local, tools.jackson.databind.json.JsonMapper.builder().build());
                    var collector = new BriefCollector(events, new ReviewStore(local), store, TallyProperties.defaults(), props);
                    var rows = collector.collect(day, List.of(snap), Instant.now()).stream().filter(m -> key.equals(m.db())).toList();
                    assertThat(rows).hasSize(mines.size());
                    var center = new AlarmCenter(projector, events, TallyProperties.defaults(), CollectProperties.defaults());
                    for (var row : rows) {
                        var one = guard.require(new AqjkUser(1, "test", "test", Role.VIEWER, false, Set.of(row.code()), 1, 1,
                                true, true, true, true), row.code());
                        assertThat(store.scoped(one, day)).containsExactly(row);
                        var reference = center.query(one, DbTime.fmt(day.minusDays(7).atStartOfDay()), DbTime.fmt(day.plusDays(1).atStartOfDay()), false);
                        for (int i = 0; i < 8; i++) {
                            String date = day.minusDays(i).toString();
                            var subset = reference.rows().stream().filter(r -> !r.carried() && r.start().startsWith(date)).toList();
                            assertThat(subset.stream().filter(r -> r.level().equals("ALARM")).count()).isEqualTo(row.alarms().get(i).longValue());
                            assertThat(subset.stream().filter(r -> r.level().equals("FAULT")).count()).isEqualTo(row.faults().get(i).longValue());
                        }
                    }
                    var packet = BriefFacts.combine(rows);
                    dailyRows.addAll(rows);
                    System.out.printf("BRIEF %s %s mines=%d alarms=%d faults=%d gas=%d%n", key, day, rows.size(),
                            packet.alarms().total(), packet.faults().total(), packet.gas().size());
                    continue;
                }
                if (Boolean.getBoolean("aqjk.alarms.live")) {
                    var center = new AlarmCenter(projector, events, TallyProperties.defaults(), CollectProperties.defaults());
                    var codes = mines.stream().map(AqjkProperties.Mine::code).toList();
                    var all = guard.resolve(new AqjkUser(1, "test", "test", Role.VIEWER, false, Set.copyOf(codes), 1, 1,
                            true, true, true, true), codes);
                    long t = System.nanoTime();
                    var view = center.query(all, DbTime.fmt(end.minusDays(90)), DbTime.fmt(end), false);
                    assertThat(view.rows()).isNotEmpty().allMatch(row -> codes.contains(row.mineCode()));
                    assertThat(view.rows()).allMatch(row -> !row.missingEnd() || row.end() == null);
                    System.out.printf("CENTER %s %d ms mines=%d rows=%d missing=%d reports=%d%n", key,
                            (System.nanoTime() - t) / 1_000_000, codes.size(), view.rows().size(),
                            view.rows().stream().filter(AlarmCenter.Row::missingEnd).count(),
                            view.rows().stream().flatMap(r -> r.items().stream()).filter(i -> i.report() != null).count());
                    var collected = new java.util.concurrent.atomic.AtomicReference<DbSnapshot>();
                    var collector = new DbCollector(key, key, mines, src, rules, CollectProperties.defaults(), DetectProperties.defaults(),
                            null, java.time.Clock.system(DbTime.ZONE), Runnable::run, collected::set);
                    collector.realtimeCycle();
                    var current = collected.get();
                    var actual = new ScreenProjector(() -> List.of(current), props);
                    var home = actual.project(all).kpi();
                    var today = new AlarmCenter(actual, events, TallyProperties.defaults(), CollectProperties.defaults()).query(all,
                            DbTime.fmt(current.now().toLocalDate().atStartOfDay()), DbTime.fmt(current.now().plusSeconds(1)), false);
                    var alarms = today.rows().stream().filter(r -> r.level().equals("ALARM")).toList();
                    System.out.printf("COMPARE %s today=%d/%d active=%d/%d%n", key, home.alarmToday(),
                            alarms.stream().filter(r -> !r.carried()).count(), home.alarmNow(), alarms.stream().filter(AlarmCenter.Row::ongoing).count());
                    assertThat(alarms.stream().filter(r -> !r.carried()).count()).isEqualTo(home.alarmToday().longValue());
                    assertThat(alarms.stream().filter(AlarmCenter.Row::ongoing).count()).isEqualTo(home.alarmNow().longValue());
                    continue;
                }
                for (String mode : List.of("RAW", "STATS", "SWITCH")) {
                    var point = points.stream().filter(p -> p.valueTime() != null && DbTime.parse(p.valueTime()).isAfter(end.minusHours(1))
                            && (mode.equals("SWITCH") ? !p.analog() : "ch4".equals(p.kind()))).findFirst().orElseThrow();
                    var start = historyEnd.minusDays(mode.equals("STATS") ? 30 : 1);
                    long t = System.nanoTime();
                    var view = service.query(scope, point.code(), DbTime.fmt(start), DbTime.fmt(historyEnd));
                    var series = view.series();
                    System.out.printf("HISTORY %s %s %d ms rows=%d plot=%d conflicts=%d duplicates=%d events=%d%n", key, mode,
                            (System.nanoTime() - t) / 1_000_000, series.rows().size(), series.plot() == null ? series.rows().size() : series.plot().size(),
                            series.conflicts(), series.duplicates(), view.events().size());
                    assertThat(view.mineCode()).isEqualTo(mine);
                    assertThat(view.missingDates()).isEmpty();
                    assertThat(series.mode()).isEqualTo(mode);
                    assertThat(series.rows()).isNotEmpty().extracting(HistoryView.Row::time).isSorted().doesNotHaveDuplicates();
                    if (mine.equals("141026014453") && mode.equals("STATS")) {
                        var moved = series.rows().stream().filter(r -> r.reportedTime()!=null).toList();
                        assertThat(moved).isNotEmpty().allMatch(r -> DbTime.parse(r.time()).plusMinutes(5).equals(DbTime.parse(r.reportedTime())));
                        System.out.printf("YUHUA stats=%d aligned=%d conflicts=%d%n",series.rows().size(),moved.size(),series.conflicts());
                    }
                    if (series.plot() != null) {
                        assertThat(series.plot()).hasSizeLessThanOrEqualTo(1600);
                        var max = series.rows().stream().filter(r -> !r.missing()).mapToDouble(HistoryView.Row::value).max();
                        assertThat(series.plot().stream().map(series.rows()::get).mapToDouble(HistoryView.Row::value).max()).isEqualTo(max);
                    }
                    if (mode.equals("RAW")) {
                        var raw = src.readings(point.code(), start, historyEnd);
                        var reference = raw.stream().map(r -> DbTime.fmt(r.time())).distinct().sorted().toList();
                        var actual=series.rows().stream().map(HistoryView.Row::time).toList();
                        if (mine.equals(Fx.GJH)) {
                            // 明细保留邻表冲突，补判不采用两个邻表互相矛盾的新增读数。
                            var conflicts=series.rows().stream().filter(HistoryView.Row::conflict).map(HistoryView.Row::time).toList();
                            assertThat(actual.containsAll(reference)).isTrue();
                            assertThat(reference.containsAll(actual.stream().filter(t0 -> !conflicts.contains(t0)).toList())).isTrue();
                            assertThat(raw.size()).isLessThanOrEqualTo(series.rows().size()+series.duplicates());
                        } else {
                            assertThat(actual.equals(reference)).isTrue();
                            assertThat(raw.size()).isEqualTo(series.rows().size() + series.duplicates());
                        }
                    }
                }
            }
            if (Boolean.getBoolean("aqjk.brief.live")) {
                assertThat(dailyRows.size()).isEqualTo(props.mines().size());
                var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
                int maxSingle = 0;
                for (var row : dailyRows) {
                    var menu = BriefWriter.prepare(List.of(row));
                    var text = BriefWriter.template(menu);
                    assertThat(BriefWriter.check(menu, text)).isNull();
                    assertThat(text.points().stream().allMatch(p -> p.mineCode().equals(row.code()))).isTrue();
                    maxSingle = Math.max(maxSingle, mapper.writeValueAsBytes(menu).length);
                }
                var menu = BriefWriter.prepare(dailyRows);
                var text = BriefWriter.template(menu);
                assertThat(BriefWriter.check(menu, text)).isNull();
                assertThat(menu.facts().health().size()).isEqualTo(3);
                assertThat(menu.facts().gas().size()).isEqualTo(dailyRows.stream().mapToInt(m -> m.gas().size()).sum());
                System.out.printf("BRIEF GROUP date=%s mines=%d gas=%d reviews=%d factsBytes=%d menuBytes=%d maxSingleBytes=%d chars=%d%n",
                        menu.facts().date(),dailyRows.size(),menu.facts().gas().size(),menu.facts().reviews().size(),
                        mapper.writeValueAsBytes(menu.facts()).length,mapper.writeValueAsBytes(menu).length,maxSingle,text.size());
            }
        } finally {
            oracle.destroy();
        }
    }
}
