package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import com.xkjt.aqjk.screen.BriefFacts.MineDay;

class BriefFactsTest {
    static final LocalDate DAY = LocalDate.of(2026,12,12);
    static final BriefFacts.Health HEALTH = new BriefFacts.Health("已载入","已载入","已载入","2026-12-13 07:30:00");
    static MineDay sample(String code, int n, int yesterday) {
        return new MineDay(DAY.toString(),code,code+"矿","x",HEALTH,List.of(n,yesterday,1,1,1,1,1,1),
                List.of(0,0,0,0,0,0,0,0),List.of(),List.of());
    }
    @Test void 汇总先求和再除_基数零无涨幅_前三之外另列上涨三成() {
        var view=BriefFacts.combine(List.of(sample("A",25,0),sample("B",20,1),sample("C",15,0),sample("D",13,10),sample("E",12,10)));
        assertThat(view.alarms().total()).isEqualTo(85);
        assertThat(view.alarms().priorWeekAverage()).isEqualTo(7.3);
        assertThat(view.faults().changePercent()).isNull();
        assertThat(view.highlights()).extracting(BriefFacts.Highlight::code).containsExactly("A","B","C","D");
        assertThat(view.highlights().get(3).changePercent()).isEqualTo(30);
        assertThatThrownBy(()->BriefFacts.combine(List.of(sample("A",1,1),sample("A",1,1)))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void 同库补取按时间保留健康快照_不由最后一个矿覆盖_只含可见范围(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var first = new BriefFacts.Health("已载入","已载入","最近读取失败","2026-12-13 07:30:00");
        var a = sample("A", 1, 0);
        var recovered = new BriefFacts.Health("已载入","已载入","已载入","2026-12-13 07:45:00");
        var late = new MineDay(a.date(),"B","B矿",a.db(),recovered,a.alarms(),a.faults(),a.gas(),a.reviews());
        var early = new MineDay(a.date(),a.code(),a.name(),a.db(),first,a.alarms(),a.faults(),a.gas(),a.reviews());
        try (var db = com.xkjt.aqjk.local.LocalDb.open(dir.resolve("retry.db"))) {
            var store = new BriefStore(db, tools.jackson.databind.json.JsonMapper.builder().build());
            store.save(early);
            store.save(late);
            store.save(new MineDay(a.date(),"C","C矿",a.db(),recovered,a.alarms(),a.faults(),a.gas(),a.reviews()));
            var all = BriefWriter.prepare(store.load(Set.of("A","B","C"), DAY)).facts();
            assertThat(all.health().get("x")).containsExactly(first, recovered);
            assertThat(BriefFacts.combine(List.of(late, early)).health()).isEqualTo(all.health());
            assertThat(BriefFacts.combine(store.load(Set.of("B"), DAY)).health().get("x")).containsExactly(recovered);
        }
    }
    @Test void 矿内合并仍保留气体明细_跨日连续_不混入同库矿与次日() {
        var events=new ArrayList<AlarmEvent>();
        for (int d=-1; d<=30; d++) {
            var at=DAY.minusDays(d).atTime(1,0);
            events.add(new AlarmEvent("k"+d,"a","s","0004",SensorKind.CO,"001",at,at.plusSeconds(128),true,"回风","ppm",28d,24d)
                    .withReport(new MineReport("复核中",null,null)));
        }
        events.add(new AlarmEvent("live","a","s","0004",SensorKind.CO,"001",DAY.atTime(1,3),null,false,"回风","ppm",30d,24d));
        events.add(new AlarmEvent("b","b","foreign","0004",SensorKind.CO,"001",DAY.atTime(1,4),null,false,"其他矿","ppm",90d,24d));
        var m=new MineFacts("a","甲矿","甲矿","x",true,true,null,null,false,1,1,1,List.of(),null,null,List.of(),List.of(),
                events,List.of(),List.of(),List.of(),List.of(),List.of());
        var day=BriefFacts.mine(DAY,"x",HEALTH,m,new HistoryEvents.Result(events,Set.of()),List.of(),TallyProperties.defaults().merge());
        assertThat(day.alarms()).containsOnly(1);
        assertThat(day.gas()).hasSize(2).allMatch(g -> g.consecutiveDays()==30 && g.atLeast());
        assertThat(day.gas().get(0).minutes()).isEqualTo(2L);
        assertThat(day.gas().get(0).reason()).isEqualTo("复核中");
        assertThat(day.gas().get(1).minutes()).isNull();
        assertThat(day.gas().get(1).state()).isEqualTo("未收有效结束");
    }
    @Test void 落库后重试不改旧事实_缺矿不补零_内容与索引冲突拒读(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        try (var db = com.xkjt.aqjk.local.LocalDb.open(dir.resolve("facts.db"))) {
            var store = new BriefStore(db, tools.jackson.databind.json.JsonMapper.builder().build());
            store.save(sample("A",1,2));
            store.save(sample("A",99,0));
            store.save(sample("B",5,6));
            assertThat(store.load(Set.of("A","C"), DAY)).containsExactly(sample("A",1,2));
            assertThat(store.load(Set.of(), DAY)).isEmpty();
            assertThat(store.load(Set.of("A"), DAY.minusDays(1))).isEmpty();
            db.jdbc().update("UPDATE brief_mine_day SET mine_code='C' WHERE mine_code='B'");
            assertThatThrownBy(() -> store.load(Set.of("C"),DAY)).isInstanceOf(IllegalStateException.class);
        }
    }
}
