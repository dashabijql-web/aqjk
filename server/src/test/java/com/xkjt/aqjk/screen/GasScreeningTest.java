package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.GasTrial.Batch;
import com.xkjt.aqjk.screen.GasTrial.Row;

class GasScreeningTest {
    private GasScreening engine() {
        return new GasScreening(new GasScreening.Point("sensor","回风","CH4",1d,"2026-12-13 02:00:00"), Fx.t("2026-12-12 00:00:00"),1);
    }
    private java.util.List<Row> finish(GasScreening engine) {
        for(int h=-7;h<=24;h++) engine.closeHour(h);
        return engine.finish();
    }
    @Test void 突升跨日间隔恰好90秒_冲突断开_前后十五分钟触及报警线不列() {
        var p=engine();
        for (int i=0; i<30; i++) p.sample(-1800 + i * 60, 0, .1);
        p.sample(-90,0,.1);p.sample(0,0,.3);p.sample(0,0,.3);
        p.sample(30,0,.4);p.sample(30,0,.7);p.sample(90,0,.8);p.sample(150,0,1d);
        p.sample(200,0,.1);p.sample(291,0,.6);
        assertThat(finish(p)).isEmpty();
        assertThat(p.pairs).isEqualTo(3);
    }
    @Test void 尖峰按校正时刻归日_相邻段和前后遮挡() {
        for (int i=0;i<5;i++) {
            var p=engine();
            p.statistic(-300,300,.09,.1,.12,-200,"t");
            p.statistic(0,300,.1,.16,.33,20,"原时刻");
            p.statistic(300,300,.08,.13,.16,401,"t");
            if(i==1)p.sample(1499,4,.1);
            if(i==2)p.event("004",-2000,-1200);
            if(i==3)p.statistic(300,300,.08,.13,.17,401,"t");
            if(i==4)p.statistic(0,300,.1,.16,.33,300,"t");
            var rows=finish(p);
            if(i==0)assertThat(rows).singleElement().matches(r->r.equal() && r.kind().equals("B") && r.original().equals("原时刻"));
            else assertThat(rows).isEmpty();
        }
    }
    @Test void 旧的持续变化候选已下线() {
        for(int mode=0;mode<5;mode++) {
            var p=engine();
            for(int h=-6;h<3;h++) for(int minute=0;minute<60;minute++) {
                if(mode==2 && h==0 && minute<3) continue;
                double v=h<0?.12:h==0?.18:h==1?(mode==1?.06:mode==3?.169:mode==4?.22:.17):mode==4?.22:.12;
                p.sample(h*3600+minute*60,0,v);
            }
            var rows=finish(p);
            assertThat(rows).noneMatch(r -> r.kind().equals("C"));
        }
    }

    @Test void 正式报警前后十五分钟不算未报警突升() {
        var p = engine();
        p.event("001", 0, 60);
        p.sample(0, 0, .1);
        p.sample(60, 0, .35);
        p.sample(120, 0, .8);
        assertThat(finish(p)).noneMatch(r -> r.kind().equals("A"));
    }

    @Test void 五分钟尖峰前后原始超限或超限状态位不列入() {
        for (int mode = 0; mode < 2; mode++) {
            var p = engine();
            p.statistic(-300,300,.09,.10,.12,-200,"前");
            p.statistic(0,300,.10,.16,.33,20,"峰");
            p.statistic(300,300,.08,.13,.16,401,"后");
            if (mode == 0) p.sample(100,0,1d);
            else p.sample(100,1,.1);
            assertThat(finish(p)).noneMatch(r -> r.kind().equals("B"));
        }
    }
    @Test void 缺分区和混合配置不可载入_未完成不发布(@TempDir Path dir) throws Exception {
        var props=GasTrialTest.config(ScreenLiveTest.MINES);
        Files.writeString(dir.resolve("window.txt"),"2026-12-13");
        assertThatThrownBy(()->GasArchive.replay(dir,props.mines())).isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(()->new GasTrial(null,null,props,"batch",dir.toString())).isInstanceOf(IllegalArgumentException.class);
        var p=engine();
        assertThatThrownBy(()->p.closeHour(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(p::finish).isInstanceOf(IllegalStateException.class);
    }
    @Test @EnabledIfSystemProperty(named="aqjk.gas.archive",matches=".+")
    void 三库原始读数与核实表逐项一致(@TempDir Path dir) throws Exception {
        var source=Path.of(System.getProperty("aqjk.gas.archive"));
        var expected=Arrays.stream(JsonMapper.builder().build().readValue(Files.readAllBytes(Path.of(System.getProperty("aqjk.trial.sample"))),Batch[].class))
                .collect(Collectors.toMap(Batch::mineCode,b->b));
        var props=GasTrialTest.config(ScreenLiveTest.MINES);
        var guard=new MineAccessGuard(props);
        try(var db=LocalDb.open(dir.resolve("archive.db"))) {
            var trial=new GasTrial(db,JsonMapper.builder().build(),props,"",source.toString());
            try {
                long timeout=System.nanoTime()+java.time.Duration.ofMinutes(6).toNanos();
                int n=0;
                for(var b : expected.values()) {
                    var scope=guard.require(GasTrialTest.user(b.mineCode()),b.mineCode());
                    var actual=trial.read(scope).batch();
                    while(actual==null && System.nanoTime()<timeout) {
                        Thread.sleep(500);
                        actual=trial.read(scope).batch();
                    }
                    assertThat(b.equals(actual)).as("分矿覆盖数与明细一致").isTrue();
                    n+=b.rows().size();
                }
                assertThat(expected.size()).isEqualTo(props.mines().size());
                assertThat(db.jdbc().queryForObject("SELECT count(*) FROM derived_alarm",Integer.class)).isZero();
                assertThat(db.jdbc().queryForObject("SELECT count(*) FROM anomaly_review",Integer.class)).isZero();
                System.out.printf("GAS mines=%d rows=%d%n",expected.size(),n);
            } finally { trial.stop(); }
        }
    }
}
