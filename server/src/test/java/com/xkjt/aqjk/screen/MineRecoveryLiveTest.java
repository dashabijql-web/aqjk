package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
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

/** 只读历史样本。恢复时间为模拟边界，不能反推出三类文件的实际入库顺序。 */
@EnabledIfSystemProperty(named="aqjk.recovery.live", matches="true")
class MineRecoveryLiveTest {
    @Test void 玉华五十分钟历史补算(@TempDir Path dir) throws Exception {
        var mines=ScreenLiveTest.MINES.stream().filter(m -> m.db().equals("tg")).toList();
        var code=mines.stream().filter(m -> m.name().equals("玉华")).findFirst().orElseThrow().code();
        var props=new AqjkProperties("../../../项目交接-服务器及源码信息.md",Map.of(
                "tg", new Db("托管库",null,null,null,"托管矿井（aqjk 只读）","MKTG")),mines,Fx.rawRules(),List.of());
        var start=DbTime.parse("2026-12-12 10:46:00");
        var end=start.plusMinutes(50);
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
                var rows=src.monitor(code,a,a.plusMinutes(5));
                assertThat(rows).allMatch(r -> r.sensor().startsWith(code) && !r.time().isBefore(a) && r.time().isBefore(a.plusMinutes(5)));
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
        }
    }
}
