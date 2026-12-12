package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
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
