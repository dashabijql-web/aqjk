package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.FanGasProperties.Link;

class FanGasTest {
    static final String A=Fx.XINAN;
    static final LocalDateTime at=Fx.t("2026-12-12 23:59:57");
    static final Rows.Sensor gas=Fx.sensor(A,"0001","T1","甲烷点",.13,null,0,at,1d);
    static final Rows.Sensor fan=Fx.switchSensor(A,"1001","F1","主局扇","1",null,0,at,"开","停");
    static final Link link=new Link(A,fan.code(),fan.address(),gas.code(),gas.address(),at,.02);
    static final AlarmEvent alarm=new AlarmEvent("a",A,fan.code(),fan.type(),null,"001",at,null,false,fan.address(),"",null,null);

    static MineFacts mine(AlarmEvent... events) {
        var points=List.of(MinePoints.point(gas,Fx.rules(),SensorKind.CH4,false,true,false,null),
                MinePoints.point(fan,Fx.rules(),SensorKind.FAN_LOCAL,false,true,false,null));
        return new MineFacts(A,"新安","新安","sg",true,true,at,at,false,2,2,1,List.of(),null,null,List.of(),List.of(),
                List.of(events),List.of(),List.of(),List.of(),points,List.of());
    }
    static FanGasWindow window() {
        var w=new FanGasWindow(at);
        for (int s=-300;s<300;s+=60) w.add(at.plusSeconds(s),0,s<0?.1:.12);
        return w;
    }
    @Test void 无确认关系不取数_跨矿重复和无阈值均拒绝() {
        var empty=new FanGasProperties(null);
        assertThat(empty.links()).isEmpty();
        new FanGasJob(null,null,null,empty).check();
        assertThatThrownBy(()->new FanGasProperties(List.of(link,link))).isInstanceOf(IllegalArgumentException.class);
        for(var bad : List.of(new Link(A,fan.code(),"局扇","123","回风",at,.02),new Link(A,fan.code(),"局扇",gas.code(),"回风",at,0)))
            assertThatThrownBy(()->new FanGasProperties(List.of(bad))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void 等满观察期且确认生效_拒绝错点位跨矿非矿报和故障() {
        var now=at.plusMinutes(25);
        assertThat(FanGasJob.starts(mine(alarm,alarm),link,now)).containsExactly(at);
        assertThat(FanGasJob.starts(mine(alarm),link,now.minusSeconds(1))).isEmpty();
        assertThat(FanGasJob.starts(mine(alarm),link,at.plusMinutes(91))).isEmpty();
        var other=new AlarmEvent("a","B",fan.code(),fan.type(),null,"001",at,null,false,fan.address(),"",null,null);
        var derived=new AlarmEvent("a",A,fan.code(),fan.type(),null,"001",at,null,false,fan.address(),"",null,null,
                AlarmEvent.REALTIME,null,1,false,false,null,false);
        assertThat(FanGasJob.starts(mine(other,derived),link,now)).isEmpty();
        for(var bad : List.of(new Link(A,fan.code(),"另一地点",gas.code(),gas.address(),at,.02),
                new Link(A,fan.code(),fan.address(),gas.code(),gas.address(),at.plusSeconds(1),.02)))
            assertThat(FanGasJob.starts(mine(alarm),bad,now)).isEmpty();
        for (var type: List.of("004","005","006","007","008")) for(var p:List.of(gas,fan)) {
            var fault=new AlarmEvent("f",A,p.code(),p.type(),null,type,at.minusHours(1),at.minusMinutes(20),true,"点","",null,null);
            assertThat(FanGasJob.starts(mine(alarm,fault),link,now)).isEmpty();
            assertThat(FanGasJob.starts(mine(alarm,fault.withEnd(at.minusMinutes(20).minusSeconds(1),true)),link,now)).containsExactly(at);
        }
    }
    @Test void 两侧边界_同秒冲突_缺数和标校() {
        var w=window();
        w.add(at,0,.12);w.add(at.plusMinutes(5),1,null);w.add(at.plusMinutes(20),4,null);
        assertThat(w.compare()).isEqualTo(new FanGasWindow.Change(.1,.12,.02));
        w.add(at,0,.13);assertThat(w.compare()).isNull();
        w=window();w.add(at.minusMinutes(20),4,.1);assertThat(w.compare()).isNull();
        w=window();w.add(at.plusSeconds(1199),128,.1);assertThat(w.compare()).isNull();
        w=window();w.add(at.plusSeconds(4),null,.1);assertThat(w.compare()).isNull();
        w=new FanGasWindow(at);
        for(int i=-300;i<300;i+=60) if(i!=60)w.add(at.plusSeconds(i),0,.11);
        assertThat(w.compare()).isNull();
    }
    @Test void 恰达线写复核_不写报警_只在本矿可读(@TempDir Path dir) throws Exception {
        var check=new FanGasJob.Check("sg",link,at);
        var row=FanGasJob.finding(check,window().compare());
        assertThat(row.magnitude()).isEqualTo(.02);
        assertThat(FanGasJob.finding(check,new FanGasWindow.Change(.1,.119,.019))).isNull();
        try(var db=LocalDb.open(dir.resolve("fan.db"))) {
            var store=new ReviewStore(db);store.save(List.of(row,row));
            assertThat(store.between(Set.of(A),at,at.plusHours(1))).singleElement().matches(e->e.rule().equals("FAN_GAS") && e.sensorCode().equals(gas.code()));
            assertThat(store.between(Set.of("B"),at,at.plusHours(1))).isEmpty();
            assertThat(db.jdbc().queryForObject("SELECT count(*) FROM derived_alarm",Integer.class)).isZero();
        }
    }
    @Test @EnabledIfSystemProperty(named="aqjk.fan.windows",matches=".+")
    void 逐窗比对本机离线核实表() throws Exception {
        var json=JsonMapper.builder().build();
        int n=0,valid=0,rise=0;
        try(var rows=Files.lines(Path.of(System.getProperty("aqjk.fan.windows")))) {
            for (var it=rows.iterator();it.hasNext();) {
                var item=json.readTree(it.next()); n++;
                var w=new FanGasWindow(at);
                for (var r:item.get("samples")) w.add(at.plusSeconds(r.get(0).asInt()),r.get(1).isNull()?null:r.get(1).asInt(),
                        r.get(2).isNull()?null:r.get(2).asDouble());
                var result=item.get("blocked").asBoolean()?null:w.compare();
                var expected=item.get("expected");
                if(expected.isNull()) assertThat(result).as("窗口 %d",n).isNull();
                else {
                    assertThat(result).as("窗口 %d",n).isEqualTo(new FanGasWindow.Change(expected.get(0).asDouble(),expected.get(1).asDouble(),expected.get(2).asDouble()));
                    valid++; if(result.rise()>=.02)rise++;
                }
            }
        }
        assertThat(valid).isPositive();
        System.out.printf("FAN windows=%d valid=%d rise=%d%n",n,valid,rise);
    }
}
