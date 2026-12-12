package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Duration;
import java.util.List;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.MinePoints.Point;

class StableReadingsTest {
    final LocalDateTime base=LocalDateTime.of(2026,12,10,23,59);
    final StableReadings tracker=new StableReadings(Duration.ofMinutes(2));
    Point point(int s, double v, int status) {
        return new Point("s","","0001","甲烷","ch4","回风",true,"%",null,1d,null,null,
                DbTime.fmt(base.plusSeconds(s)),true,null,false,v,null,null,null,status,null);
    }
    List<ReviewRules.Finding> scan(int s, double v) {
        return tracker.observe("A", List.of(point(s,v,0)),List.of(),base.plusSeconds(s));
    }
    @Test void 跨日按测点时间_重复不累计_同库不串矿() {
        scan(0,.1);scan(90,.1);
        assertThat(tracker.observe("B",List.of(point(120,.1,0)),List.of(),base.plusSeconds(120))).isEmpty();
        assertThat(scan(120,.1)).singleElement().matches(f->f.start().equals(base) && f.magnitude()==2 && f.rule().equals("STABLE"));
        assertThat(scan(120,.1)).isEmpty();
        assertThat(scan(180,.11)).isEmpty();
        assertThat(scan(240,.11)).isEmpty();
    }
    @Test void 零值_停传_过期_同秒冲突_重启都断开() {
        scan(0,0);scan(60,0);assertThat(scan(120,0)).isEmpty();
        scan(150,1);scan(210,1);assertThat(scan(301,1)).isEmpty();
        scan(361,1);scan(361,2);assertThat(scan(421,1)).isEmpty();
        scan(481,1);tracker.reset("A");assertThat(scan(541,1)).isEmpty();
        scan(601,1);tracker.observe("A",List.of(point(601,1,0)),List.of(),base.plusSeconds(692));
        assertThat(scan(691,1)).isEmpty();
    }
    @Test void 两轮之间发生的标校与故障同样断开() {
        for (String type : List.of("004","005","006","007","008")) {
            tracker.reset("A");scan(0,.1);scan(60,.1);
            var e = new AlarmEvent("k","A","s","0001",SensorKind.CH4,type,base.plusSeconds(70),base.plusSeconds(75),true,"巷","%",null,null);
            assertThat(tracker.observe("A",List.of(point(120,.1,0)),List.of(e),base.plusSeconds(120))).isEmpty();
            assertThat(scan(180,.1)).isEmpty();
            assertThat(tracker.observe("A",List.of(point(240,.1,4)),List.of(),base.plusSeconds(240))).isEmpty();
            assertThat(scan(300,.1)).isEmpty();
        }
    }
}
