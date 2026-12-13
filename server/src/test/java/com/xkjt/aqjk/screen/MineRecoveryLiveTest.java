package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleProperties;

/** 只读历史样本。恢复边界取自模拟或开发实例日志，不能反推出三类文件的实际入库顺序。 */
@EnabledIfSystemProperty(named="aqjk.recovery.live", matches="true")
class MineRecoveryLiveTest {
    @Test void 玉华五十分钟历史补算(@TempDir Path dir) throws Exception {
        var start=DbTime.parse("2026-12-12 10:46:00");
        replay(dir,start,start.plusMinutes(50),null);
    }

    @Test void 玉华实测缺口按起报时间复核补传(@TempDir Path dir) throws Exception {
        replay(dir,DbTime.parse("2026-12-13 11:04:55"),DbTime.parse("2026-12-13 12:12:59"),
                new Observed(253662,6370,21,3,11,7,0,0));
    }

    @Test void 玉华第二次实测缺口区分断线和超限(@TempDir Path dir) throws Exception {
        replay(dir,DbTime.parse("2026-12-13 12:19:47"),DbTime.parse("2026-12-13 13:24:23"),
                new Observed(237256,5915,10,0,3,2,7,7));
    }

    private record Observed(long daily, int stats, int reports, int minLater,
                            int rawAlarms, int alarms, int rawFaults, int faults) {}

    private void replay(Path dir, LocalDateTime start, LocalDateTime end, Observed observed) throws Exception {
        var mines=ScreenLiveTest.MINES.stream().filter(m -> m.db().equals("tg")).toList();
        var code=mines.stream().filter(m -> m.name().equals("玉华")).findFirst().orElseThrow().code();
        var props=new AqjkProperties("../../../项目交接-服务器及源码信息.md",Map.of(
                "tg", new Db("托管库",null,null,null,"托管矿井（aqjk 只读）","MKTG")),mines,Fx.rawRules(),List.of());
        try (var db=new OracleDb(new DbSettings(props).all().get("tg"),OracleProperties.defaults());
                var local=LocalDb.open(dir.resolve("test.db"))) {
            db.refreshTablesAsync("单矿补传验证");
            for(int i=0;i<120 && !db.tables().loaded();i++) Thread.sleep(100);
            assertThat(db.tables().loaded()).isTrue();
            var rules=new SensorRules(props.rules());
            var src=new OracleSource(db,mines,35,rules.gasTypes(List.of(code)));
            long n=0;
            for(var from=start;from.isBefore(end);from=from.plusMinutes(5)) {
                var a=from;
                var b=a.plusMinutes(5).isAfter(end) ? end : a.plusMinutes(5);
                var rows=src.monitor(code,a,b);
                assertThat(rows).allMatch(r -> r.sensor().startsWith(code) && !r.time().isBefore(a) && r.time().isBefore(b));
                n+=rows.size();
            }
            var stats=src.stats(code,start,end);
            assertThat(stats).allMatch(r -> r.mine().equals(code) && !r.start().isBefore(start) && r.start().isBefore(end));
            System.out.printf("RECOVERY sample daily=%d stats=%d%n",n,stats.size());
            var store=new DerivedAlarmStore(local,"sample");
            var queue=new ArrayDeque<Runnable>();
            var snap=new AtomicReference<DbSnapshot>();
            var collector=new DbCollector("tg","托管库",mines,src,rules,CollectProperties.defaults(),DetectProperties.defaults(),
                    store,Clock.systemDefaultZone(),queue::add,snap::set);
            store.saveWatermark("tg",src.realtime(null).now(),0,null,0);
            store.enqueue("tg",new DerivedAlarmStore.Recovery(code,start,end));
            collector.realtimeCycle();
            int steps=0;
            while (!queue.isEmpty()) {
                assertThat(++steps).isLessThan(80);
                queue.remove().run();
            }
            assertThat(steps).isGreaterThan(10);
            assertThat(store.pending("tg")).isEmpty();
            var events=store.dailyHistory("tg",code,start,end,rules);
            System.out.printf("RECOVERY sample steps=%d events=%d%n",steps,events.size());
            assertThat(events).allMatch(r -> r.mine.equals(code) && !r.active);
            assertThat(n).isPositive();
            assertThat(stats).isNotEmpty();
            if (observed != null) {
                assertThat(n).isEqualTo(observed.daily());
                assertThat(stats.size()).isEqualTo(observed.stats());
                assertThat(events.size()).isZero();
                checkReports(src,collector,snap.get(),code,start,end,observed);
            }
        }
    }

    private void checkReports(OracleSource src, DbCollector collector, DbSnapshot snap, String code,
                              LocalDateTime start, LocalDateTime end, Observed observed) {
        // 按起报取原表，保留结束时间。避开 AlarmBook 的去重过程，另外检查区间外更新的行。
        record Entry(String sensor, String type, LocalDateTime start, LocalDateTime end) {}
        var expected=new HashSet<Entry>();
        int later=0;
        for (var row : src.alarmsFull(start).rows()) {
            if (!code.equals(row.mine()) || row.start().isBefore(start) || !row.start().isBefore(end)) continue;
            expected.add(new Entry(row.sensor(),row.type(),row.start(),row.end()));
            var update=DbTime.parse(row.updated());
            if (update!=null && !update.isBefore(end)) later++;
        }
        assertThat(expected.size()).isEqualTo(observed.reports());
        // 文件更新时间会随矿方补报而前移。初次核对已有的区间外更新数只作下界，
        // 矿报总数、事件起止、合并前后计数仍须严格相等。
        assertThat(later).isGreaterThanOrEqualTo(observed.minLater());
        var reports=collector.mineEvents().stream().filter(e -> code.equals(e.mine())
                && !e.start().isBefore(start) && e.start().isBefore(end)).toList();
        var actual=new HashSet<Entry>();
        for (var e : reports) actual.add(new Entry(e.sensor(),e.type(),e.start(),e.end()));
        assertThat(reports.size()).isEqualTo(expected.size());
        assertThat(actual.equals(expected)).as("测点、报警类型、起报与结束明细一致").isTrue();
        // 快照只保留最近 52 小时，过期后仍能复核采集器保留的矿报。
        if (!start.isBefore(snap.now().minusHours(CollectProperties.defaults().eventHours()))) {
            var visible=snap.mines().get(code).events().stream().filter(e -> !e.start().isBefore(start)
                    && e.start().isBefore(end)).toList();
            assertThat(visible.size()).isEqualTo(reports.size());
            assertThat(visible.containsAll(reports)).as("快照能查到全部补传矿报").isTrue();
        }
        var day=AlarmTally.day(reports,end,new AlarmTally.Merge(Duration.ofMinutes(3),false));
        assertThat(day.alarmTodayRaw()).isEqualTo(observed.rawAlarms());
        assertThat(day.alarmToday()).isEqualTo(observed.alarms());
        assertThat(day.faultTodayRaw()).isEqualTo(observed.rawFaults());
        assertThat(day.faultToday()).isEqualTo(observed.faults());
        System.out.printf("RECOVERY verified reports=%d updatedLater=%d starts=%d merged=%d%n",
                reports.size(),later,day.alarmTodayRaw(),day.alarmToday());
    }
}
