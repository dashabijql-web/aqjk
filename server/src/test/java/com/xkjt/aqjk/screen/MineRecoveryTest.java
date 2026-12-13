package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.DbCollectorTest.FakeSource;
import com.xkjt.aqjk.screen.DbCollectorTest.TestClock;
import com.xkjt.aqjk.screen.Rows.Monitor;

class MineRecoveryTest {
    static final String M = Fx.XINAN, GAS = Fx.code(M,"0001","T1"), SW = Fx.code(M,"1008","K1");
    final TestClock clock = new TestClock(Fx.t("2026-12-12 09:00:00"));
    final FakeSource src = new FakeSource(clock);
    final LocalDateTime begin = src.dbNow();
    final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    final AtomicReference<DbSnapshot> snap = new AtomicReference<>();
    LocalDb local;
    DerivedAlarmStore store;
    DbCollector collector;

    DbCollector create() {
        return new DbCollector("sg","sg",Fx.SG_MINES,src,Fx.rules(),CollectProperties.defaults(),
                DetectProperties.defaults(),store,clock,queue::add,snap::set);
    }
    @BeforeEach void setup(@TempDir Path dir) {
        local=LocalDb.open(dir.resolve("mine.db"));
        store=new DerivedAlarmStore(local,"test");
        store.saveWatermark("sg",begin,0,null,0);
        collector=create();
        tick(0,true);
        collector.statsCycle();
        drain();
    }
    @AfterEach void close() { local.close(); }
    void tick(int seconds, boolean moving) {
        clock.plus(Duration.ofSeconds(seconds));
        var now=src.dbNow();
        src.last.put(Fx.GJH,now);
        if (moving) {
            src.last.put(M,now);
            src.sensors=List.of(Fx.sensor(M,"0001","T1","回风测试",0.1,null,0,now,1d),
                    Fx.switchSensor(M,"1008","K1","烟雾","0",null,0,now,"正常","烟雾"));
        }
        collector.realtimeCycle();
    }
    void drain() {
        int guard=1000;
        while (!queue.isEmpty()) {
            assertThat(--guard).isPositive();
            queue.remove().run();
        }
    }
    void interruptFor(int minutes) {
        for (int i=1;i<minutes;i++) tick(60,false);
        assertThat(snap.get().mines().get(M).offline()).isTrue();
        assertThat(snap.get().mines().get(Fx.GJH).offline()).isFalse();
        tick(60,true);
    }
    void readings() {
        for (int i=0;i<20;i++) {
            var t=begin.plusMinutes(i);
            src.monitor.add(new Monitor(GAS,t,0,i>=5 && i<8 ? "1.4" : "0.1"));
            src.monitor.add(new Monitor(SW,t,i==12 || i==13 ? 1 : 0,"0"));
            src.monitor.add(new Monitor(Fx.code(Fx.GJH,"0001","T2"),t,0,"1.8"));
        }
    }
    void waitFive() { for (int i=0;i<5;i++) tick(60,true); }
    List<RealtimeDetector.Derived> rows() { return store.loadSince("sg",begin,Fx.rules()); }

    @Test void 二十分钟恢复后等满五分钟再分段回放_不中断实时_重启重放不重复() {
        readings();
        interruptFor(20);
        var pending=store.pending("sg");
        assertThat(pending).singleElement().matches(t -> t.mine().equals(M) && t.from().equals(begin));
        for (int i=0;i<4;i++) tick(60,true);
        tick(59,true);
        assertThat(queue).isEmpty();
        tick(1,true);
        queue.remove().run();
        queue.remove().run();
        tick(10,true);
        assertThat(snap.get().now()).isEqualTo(src.dbNow());
        assertThat(rows()).isEmpty();
        drain();
        assertThat(rows()).hasSize(2).allMatch(d -> d.mine.equals(M) && !d.active && d.backfilled);
        assertThat(rows()).anyMatch(d -> d.sensor.equals(GAS) && d.start.equals(begin.plusMinutes(5)) && d.end.equals(begin.plusMinutes(8)));
        assertThat(rows()).anyMatch(d -> d.sensor.equals(SW) && d.start.equals(begin.plusMinutes(12)) && d.end.equals(begin.plusMinutes(14)));
        assertThat(snap.get().mines().get(M).ongoing()).isEmpty();
        assertThat(store.pending("sg")).isEmpty();
        store.enqueue("sg",pending.get(0));
        collector=create();
        tick(10,true);
        drain();
        assertThat(rows()).hasSize(2);
        assertThat(store.pending("sg")).isEmpty();
    }
    @Test void 三小时断传补曲线和尖峰_同一时刻不重复判() {
        readings();
        interruptFor(180);
        for (int minute : List.of(5,45)) {
            var slot=begin.withSecond(0).plusMinutes(minute);
            src.stats.add(new Rows.Stat(GAS,M,slot,slot.plusMinutes(5),minute==5 ? 1.4 : 1.8,
                    slot.plusSeconds(30),0.1,slot.plusSeconds(10),0.2));
        }
        waitFive();
        drain();
        assertThat(rows()).hasSize(3).filteredOn(d -> d.estimated).singleElement().matches(d -> d.peak==1.8);
        assertThat(snap.get().mines().get(M).ch4Trend()).contains(1.8);
        assertThat(store.watermark("sg")).isEqualTo(src.dbNow());
    }
    @Test void 延迟补来的矿报不重复列_失败保留任务再试() {
        readings();
        interruptFor(50);
        src.full.add(Fx.alarm("1",GAS,"001","2026-12-12 09:05:30","2026-12-12 09:08:30","2026-12-12 09:08:30"));
        src.failMonitorFrom=begin;
        waitFive();
        drain();
        assertThat(store.pending("sg")).hasSize(1);
        assertThat(rows()).isEmpty();
        src.failMonitorFrom=null;
        tick(60,true);
        drain();
        assertThat(store.pending("sg")).isEmpty();
        assertThat(rows()).singleElement().matches(r -> r.sensor.equals(SW));
        assertThat(snap.get().mines().get(M).events()).hasSize(2);
    }
    @Test void 十分钟整和整个库停采不登记单矿恢复() {
        for (int i=0;i<10;i++) tick(60,false);
        tick(1,true);
        tick(1200,true);
        assertThat(store.pending("sg")).isEmpty();
    }

    @Test void 末尾仍超限只能证明到最后一帧_不算已恢复或进行中() {
        for (int i=17;i<25;i++) src.monitor.add(new Monitor(GAS,begin.plusMinutes(i),0,"1.5"));
        interruptFor(20);
        waitFive();
        drain();
        assertThat(rows()).singleElement().matches(d -> !d.active && d.end.equals(begin.plusMinutes(24)) && "REPLAY_END".equals(d.closeReason));
        var mine=snap.get().mines().get(M);
        var result=new HistoryEvents.Result(mine.events(),HistoryEvents.activeKeys(mine));
        assertThat(result.active()).isEmpty();
        assertThat(AlarmCenter.group(M,result,src.dbNow(),begin,src.dbNow(),AlarmTally.Merge.NONE)).singleElement()
                .matches(r -> !r.ongoing() && r.missingEnd() && r.end()==null && r.items().get(0).end()==null);
        var facts=BriefFacts.mine(begin.toLocalDate(),"sg",null,mine,result,List.of(),AlarmTally.Merge.NONE);
        assertThat(facts.gas()).singleElement().matches(g -> g.seconds()==null && g.end()==null && g.state().equals("未收有效结束"));
    }

    @Test void 统计先到_曲线先补_等待日表判定后不重复记尖峰() {
        readings();
        var t=begin.plusMinutes(5);
        src.stats.add(new Rows.Stat(GAS,M,t,t.plusMinutes(5),1.4,t.plusSeconds(30),0.1,t.plusSeconds(10),0.2));
        for (int i=0;i<19;i++) tick(60,false);
        collector.statsCycle();
        assertThat(rows()).isEmpty();
        assertThat(snap.get().mines().get(M).ch4Trend()).contains(1.4);
        tick(60,true);
        collector.statsCycle();
        assertThat(rows()).isEmpty();
        waitFive();
        drain();
        assertThat(rows()).hasSize(2).noneMatch(d -> d.estimated);
    }

    @Test void 统计补算失败后重试_日表已入库的不重复写() {
        readings();
        interruptFor(20);
        src.failStatsFrom=begin.minusHours(1);
        waitFive();
        drain();
        assertThat(rows()).hasSize(2);
        assertThat(store.pending("sg")).hasSize(1);
        src.failStatsFrom=null;
        tick(60,true);
        drain();
        assertThat(store.pending("sg")).isEmpty();
        assertThat(rows()).hasSize(2);
    }

    @Test void 同库某一段反复失败_新恢复仍立即登记_重启能继续() {
        var failed = new DerivedAlarmStore.Recovery(Fx.GJH,begin.minusHours(3),begin.minusHours(2));
        store.enqueue("sg",failed);
        src.failMonitorFrom=failed.from();
        collector=create();
        for (int i=0;i<12;i++) {
            tick(60,false);
            drain();
        }
        tick(10,true);
        assertThat(store.pending("sg")).hasSize(2).contains(failed);
        assertThat(queue).isEmpty();
        collector=create();
        for (int i=0;i<6;i++) {
            tick(60,true);
            drain();
        }
        assertThat(store.pending("sg")).containsExactly(failed);
        src.failMonitorFrom=null;
        tick(60,true);
        drain();
        assertThat(store.pending("sg")).isEmpty();
    }

    @Test void 同矿两次断传_第二段先补时不抢判第一段统计() {
        readings();
        var t=begin.plusMinutes(5);
        src.stats.add(new Rows.Stat(GAS,M,t,t.plusMinutes(5),1.4,t.plusSeconds(30),0.1,t.plusSeconds(10),0.2));
        src.failMonitorFrom=begin;
        interruptFor(40);
        waitFive();
        drain();
        var failed=new DerivedAlarmStore.Recovery(M,begin,begin.plusMinutes(40));
        assertThat(store.pending("sg")).containsExactly(failed);
        tick(60,true);
        drain();
        interruptFor(20);
        var next=begin.plusMinutes(55);
        src.stats.add(new Rows.Stat(GAS,M,next,next.plusMinutes(5),1.8,next.plusSeconds(30),0.1,next.plusSeconds(10),0.2));
        waitFive();
        drain();
        assertThat(store.pending("sg")).containsExactly(failed);
        assertThat(snap.get().mines().get(M).ch4Trend()).contains(1.8);
        assertThat(rows()).singleElement().matches(d -> d.estimated && d.peak==1.8);
        src.failMonitorFrom=null;
        tick(60,true);
        drain();
        assertThat(store.pending("sg")).isEmpty();
        assertThat(rows()).hasSize(3).filteredOn(d -> d.sensor.equals(GAS) && d.peak==1.4)
                .singleElement().matches(d -> !d.estimated && d.start.equals(t) && d.end.equals(t.plusMinutes(3)));
    }

    @Test void 重启停机统计与待补单矿重叠_保留日表起止() {
        readings();
        interruptFor(40);
        var t=begin.plusMinutes(5);
        src.stats.add(new Rows.Stat(GAS,M,t,t.plusMinutes(5),1.4,t.plusSeconds(30),0.1,t.plusSeconds(10),0.2));
        // 整库从停机处补三分钟，统计会回看一小时。此时单矿恢复还未满五分钟。
        store.saveWatermark("sg",src.dbNow(),0,null,0);
        collector=create();
        tick(180,true);
        drain();
        assertThat(src.calls).anyMatch(s -> s.startsWith("stats 2026-12-12 08:40:30"));
        assertThat(rows()).isEmpty();
        assertThat(store.pending("sg")).hasSize(1);
        tick(60,true);
        tick(60,true);
        drain();
        assertThat(store.pending("sg")).isEmpty();
        assertThat(rows()).hasSize(2).filteredOn(d -> d.sensor.equals(GAS)).singleElement()
                .matches(d -> !d.estimated && d.start.equals(t) && d.end.equals(t.plusMinutes(3)));
    }

    @Test void 超出矿报窗口的任务保留供核查_其他矿正常补算() {
        var old = new DerivedAlarmStore.Recovery(Fx.GJH,begin.minusDays(40),begin.minusDays(39));
        var valid = new DerivedAlarmStore.Recovery(M,begin.minusHours(2),begin.minusHours(1));
        store.enqueue("sg",old);
        store.enqueue("sg",valid);
        collector=create();
        tick(10,true);
        drain();
        assertThat(store.pending("sg")).containsExactly(old);
        assertThat(src.calls).noneMatch(s -> s.startsWith("monitor 2026-11-"));
    }

    @Test void 回放完才收到矿报_定时核对后只保留矿报一条() {
        readings();
        interruptFor(20);
        waitFive();
        drain();
        assertThat(rows()).hasSize(2).allMatch(RealtimeDetector.Derived::unmatched);
        src.full.add(Fx.alarm("1",GAS,"001","2026-12-12 09:05:30","2026-12-12 09:08:30","2026-12-12 09:08:30"));
        tick(60,true);
        collector.reconcile();
        assertThat(rows()).filteredOn(d -> d.sensor.equals(GAS)).singleElement()
                .matches(d -> d.ycbj==RealtimeDetector.Ycbj.LATE_MERGED);
        assertThat(snap.get().mines().get(M).events()).hasSize(2).filteredOn(e -> e.sensor().equals(GAS))
                .singleElement().matches(AlarmEvent::fromMine);
    }
}
