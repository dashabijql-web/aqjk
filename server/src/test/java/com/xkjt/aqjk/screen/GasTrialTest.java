package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.Role;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.GasTrial.Batch;
import com.xkjt.aqjk.screen.GasTrial.Row;

class GasTrialTest {
    static final String A="620823009201", B="620823009203";
    static final String AT="2026-12-12 12:00:00", AS_OF="2026-12-13 02:00:00";
    final JsonMapper json = JsonMapper.builder().build();
    final AqjkProperties props = config(List.of(new Mine(A,"新安","sg","sg","新安"),new Mine(B,"张双楼","sg","sg","张双楼")));
    static AqjkProperties config(List<Mine> mines) {
        return new AqjkProperties(null,Map.of(),mines,Fx.rawRules(),ScreenProjectorTest.REGIONS);
    }
    static AqjkUser user(String mine) {
        return new AqjkUser(1,"test","test",Role.VIEWER,false,Set.of(mine),1,1,true,true,true,true);
    }
    static Batch batch(String mine,Row... rows) {
        return new Batch(mine,"2026-11-13","2026-12-13",true,30,30,5,5,4,List.of(rows));
    }
    static Row jump(String mine,double diff) {
        return new Row(mine+"A","测试","CO","A",AT,"2026-12-12 11:59:00",AT,1,6,null,diff,diff,5,true,24d,null,null,AS_OF);
    }
    @Test void 试算逐行保留_整批校验_未配置和载入失败不展示旧数据(@TempDir Path dir) throws Exception {
        var peak = new Row(A+"A","测试","CO","B",AT,"2026-12-12 11:55:00","2026-12-12 12:10:00",
                1,9,4d,5,5,5,true,24d,AT,3d,AS_OF);
        var step = new Row(A+"A","测试","CH4","C",AT,"2026-12-12 06:00:00","2026-12-12 14:00:00",
                .12,.06,.07,-.06,.05,.05,true,1d,null,null,AS_OF);
        var a = batch(A,jump(A,5),peak,step);
        var b = batch(B,jump(B,5));
        var scope = new MineAccessGuard(props).require(user(A),A);
        var path=dir.resolve("trial.json");
        try (var db = LocalDb.open(dir.resolve("trial.db"))) {
            Files.write(path,json.writeValueAsBytes(List.of(a,b)));
            var trial=new GasTrial(db,json,props,path.toString());
            assertThat(trial.read(scope).batch()).isEqualTo(a);
            for (var bad : List.of(List.of(a),List.of(a,a),List.of(batch(A,jump(B,5)),b),List.of(batch(A,jump(A,6)),b),
                    List.of(batch(A,step,step),b))) {
                assertThatThrownBy(()->trial.replace(bad)).isInstanceOf(IllegalArgumentException.class);
                assertThat(trial.read(scope).batch()).isEqualTo(a);
            }
            var old = List.of(A,B).stream().map(m -> new Batch(m,"2026-11-12","2026-12-12",true,30,30,1,1,1,List.of())).toList();
            assertThatThrownBy(()->trial.replace(old)).isInstanceOf(IllegalArgumentException.class);
            assertThat(trial.read(scope).batch()).isEqualTo(a);
            Files.writeString(path,"[]");
            assertThat(new GasTrial(db,json,props,path.toString()).read(scope).batch()).isNull();
            assertThat(new GasTrial(db,json,props,"").read(scope).batch()).isNull();
            assertThat(db.jdbc().queryForObject("SELECT count(*) FROM anomaly_review",Integer.class)).isZero();
            assertThat(db.jdbc().queryForObject("SELECT count(*) FROM derived_alarm",Integer.class)).isZero();
        }
    }

    @Test void 每日试算与离线清单隔离_失败保留整批_重启不重复查库(@TempDir Path dir) throws Exception {
        var end = LocalDate.parse("2026-12-13");
        assertThat(GasTrial.dailyEnd(Fx.t("2026-12-13 01:14:59"))).isEqualTo(end.minusDays(1));
        assertThat(GasTrial.dailyEnd(Fx.t("2026-12-13 01:15:00"))).isEqualTo(end);
        var scope = new MineAccessGuard(props).require(user(A),A);
        var a = new Batch(A,"2026-12-12",end.toString(),true,1,0,3,0,0,List.of(jump(A,5)));
        var b = new Batch(B,"2026-12-12",end.toString(),true,0,0,0,0,0,List.of());
        try (var db = LocalDb.open(dir.resolve("daily.db"))) {
            assertThatThrownBy(()->new GasTrial(db,json,props,"file","",true)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->new GasTrial(db,json,props,"","dir",true)).isInstanceOf(IllegalArgumentException.class);
            var daily = new GasTrial(db,json,props,"","",true);
            var offline = new GasTrial(db,json,props,"");
            assertThat(daily.read(scope).batch()).isNull();
            assertThat(daily.read(scope).dailyTarget()).isNotNull();
            assertThatThrownBy(()->offline.replace(List.of(a,b))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->daily.replace(List.of(batch(A),batch(B)))).isInstanceOf(IllegalArgumentException.class);
            offline.replace(List.of(batch(A),batch(B)));
            daily.replace(List.of(a,b));
            assertThat(offline.read(scope).batch()).isNull();
            assertThat(daily.read(scope).batch()).isEqualTo(a);
            var restarted = new GasTrial(db,json,props,"","",true);
            assertThat(restarted.hasDaily(end)).isTrue();
            assertThat(restarted.hasDaily(end.plusDays(1))).isFalse();
            var job = new GasDailyJob(restarted,null,props,CollectProperties.defaults(),DetectProperties.defaults());
            job.run(Fx.t(AS_OF)); // 没有连接也不能重查
            assertThatThrownBy(()->daily.replace(List.of(a))).isInstanceOf(IllegalArgumentException.class);
            var next = List.of(A,B).stream().map(m -> new Batch(m,"2026-12-13","2026-12-14",true,1,0,0,0,0,List.of())).toList();
            db.jdbc().execute("CREATE TRIGGER abort_b BEFORE INSERT ON gas_trial_daily WHEN NEW.mine_code='"+B+"' BEGIN SELECT RAISE(ABORT,'test'); END");
            assertThatThrownBy(()->daily.replace(next)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(daily.read(scope).batch()).isEqualTo(a);
            assertThat(daily.hasDaily(end)).isTrue();
            db.jdbc().execute("DROP TRIGGER abort_b");
            daily.replace(next);
            assertThatThrownBy(()->daily.replace(List.of(a,b))).isInstanceOf(IllegalArgumentException.class);
            assertThat(daily.read(scope).batch()).isEqualTo(next.get(0));
            assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM gas_trial",Integer.class)).isEqualTo(2);
            assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM derived_alarm",Integer.class)).isZero();
            assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM anomaly_review",Integer.class)).isZero();
        }
    }

    @Test void 单日未知状态断开_前后沿不算覆盖_跨日突升算当日() {
        var window = new GasWindow(LocalDate.parse("2026-12-13"),1,props.mines());
        for (var m : List.of(A,B)) window.point(m,m+"A","CO","回风",24d,"ppm",AS_OF);
        window.sample(A+"A",-60,"0",1d);
        window.sample(A+"A",0,"0",6d);
        window.sample(A+"A",20,null,0d);
        window.sample(A+"A",30,"0",12d);
        window.sample(B+"A",-10,"0",0d);
        window.statistic(B+"A",86400,300,0d,1d,1d,86410,AS_OF);
        for (int h=-8;h<=25;h++) window.fedHour(h);
        var batches = window.finish();
        var a = batches.stream().filter(b -> b.mineCode().equals(A)).findFirst().orElseThrow();
        assertThat(a.rows()).singleElement().matches(r -> r.time().endsWith("00:00:00"));
        assertThat(a.pairs()).isEqualTo(1);
        assertThat(a.rawDays()).isEqualTo(1);
        var b = batches.stream().filter(q -> q.mineCode().equals(B)).findFirst().orElseThrow();
        assertThat(b.statDays()+b.rawDays()).isZero();
    }

    @Test @EnabledIfSystemProperty(named="aqjk.trial.sample",matches=".+")
    void 本机回放逐矿比对(@TempDir Path dir) throws Exception {
        var all=config(ScreenLiveTest.MINES);
        var guard=new MineAccessGuard(all);
        var path=Path.of(System.getProperty("aqjk.trial.sample"));
        Batch[] expected=json.readValue(Files.readAllBytes(path),Batch[].class);
        try (var db=LocalDb.open(dir.resolve("fresh.db"))) {
            var trial=new GasTrial(db,json,all,path.toString());
            int n=0;
            for (var b : expected) {
                var scope=guard.require(user(b.mineCode()),b.mineCode());
                assertThat(b.equals(trial.read(scope).batch())).isTrue();
                n+=b.rows().size();
            }
            assertThat(expected.length).isEqualTo(all.mines().size());
            System.out.printf("TRIAL mines=%d rows=%d%n",expected.length,n);
        }
    }
}
