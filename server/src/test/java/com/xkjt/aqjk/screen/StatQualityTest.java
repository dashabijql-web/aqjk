package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleProperties;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/** 按标注起点核查一天的五分钟统计。只看上传质量，不作报警判定，不落业务库。 */
class StatQualityTest {
    static class Quality {
        final Map<String,Sensor> points = new HashMap<>();
        final Map<String,BitSet> bins = new HashMap<>();
        final SensorRules rules;
        final LocalDateTime now;
        int rows, other, duplicates, conflicts, invalid, badSpan, invalidHit, invalidGasHit, conflictHit;
        final Times max = new Times(), min = new Times();
        Quality(List<Sensor> sensors, SensorRules rules, LocalDateTime now) {
            this.rules=rules;
            this.now=now;
            for (var s:sensors) if ("MN".equals(s.valueType())) {
                if (points.put(s.code(),s)!=null) throw new IllegalStateException("有效测点编码重复，请先核实");
                bins.put(s.code(),new BitSet(288));
            }
        }
        // 分段不交叠。同一测点的相同起点必然出现在同一段内。
        void read(List<Stat> samples) {
            record Key(String sensor, LocalDateTime start) {}
            Map<Key,Stat> seen = new HashMap<>();
            Set<Key> disputed = new HashSet<>(), hits = new HashSet<>();
            for (var r:samples) {
                var s=points.get(r.sensor());
                if (s==null || !s.mine().equals(r.mine())) { other++; continue; }
                rows++;
                bins.get(s.code()).set(r.start().toLocalTime().toSecondOfDay()/300);
                var key=new Key(s.code(),r.start());
                var old=seen.putIfAbsent(key,r);
                if (old!=null) {
                    duplicates++;
                    if (!old.equals(r)) disputed.add(key);
                }
                boolean high=r.max()!=null && RealtimeDetector.positive(s.alarmMax()) && r.max()>=s.alarmMax();
                boolean low=r.min()!=null && RealtimeDetector.lowEnabled(rules,s) && r.min()<=s.alarmMin();
                if (high || low) hits.add(key);
                if (!StatDetector.sane(r)) {
                    invalid++;
                    if (r.end()==null || r.end().isBefore(r.start()) || r.end().isAfter(r.start().plus(StatDetector.MAX_SPAN))) badSpan++;
                    if (high || low) {
                        invalidHit++;
                        if (rules.isGasType(s.mine(),s.type())) invalidGasHit++;
                    }
                }
                max.add(r,r.maxTime(),now,high);
                min.add(r,r.minTime(),now,low);
            }
            conflictHit+=disputed.stream().filter(hits::contains).count();
            conflicts+=disputed.size();
        }
        int gaps() { return points.size()*288-bins.values().stream().mapToInt(BitSet::cardinality).sum(); }
    }
    static class Times {
        int missing, missingHit, outside, million, unusable, unusableHit;
        void add(Stat r, LocalDateTime at, LocalDateTime now, boolean hit) {
            if (at==null) {missing++; if (hit) missingHit++;}
            else if (at.isBefore(r.start()) || r.end()!=null && at.isAfter(r.end())) outside++;
            var fixed=r.end()==null ? null : StatDetector.usableTime(at,r,now);
            if (fixed==null) {unusable++; if (hit) unusableHit++;}
            else if (!fixed.equals(at)) million++;
        }
        @Override public String toString() {
            return missing+"/"+missingHit+"/"+outside+"/"+million+"/"+unusable+"/"+unusableHit;
        }
    }
    @Test void 相同起点去重与冲突_极值时刻双向核实() {
        var t=Fx.t("2026-12-12 00:00:00");
        var s=new Sensor(Fx.code(Fx.XINAN,"0002","A"),Fx.XINAN,"S","0002","氧气",23d,"%",20d,null,null,0,t,
                null,null,18d,null,null,null,"MN");
        var q=new Quality(List.of(s),Fx.rules(),t.plusDays(1));
        var a=new Stat(s.code(),s.mine(),t,t.plusMinutes(5),23d,null,18d,null,20d);
        var b=new Stat(s.code(),s.mine(),t,t.plusMinutes(5),22d,t.minusSeconds(1000000),18d,t.minusMinutes(65),20d);
        q.read(List.of(a,a,b,b));
        assertThat(q.rows).isEqualTo(4);
        assertThat(q.gaps()).isEqualTo(287);
        assertThat(q.duplicates).isEqualTo(3);
        assertThat(q.conflicts).isOne();
        assertThat(q.conflictHit).isOne();
        assertThat(q.max.toString()).isEqualTo("2/2/2/2/2/2");
        assertThat(q.min.toString()).isEqualTo("2/2/2/0/4/4");
    }

    @Test void 极值时刻存在也要查数值顺序和时段() {
        var t=Fx.t("2026-12-12 09:00:00");
        var s=Fx.sensor(Fx.XINAN,"0001","A","回风",0.1,null,0,t,1d);
        var q=new Quality(List.of(s),Fx.rules(),t.plusHours(1));
        q.read(List.of(new Stat(s.code(),s.mine(),t,t.plusMinutes(5),1.0,t,0.5,t,1.2),
                new Stat(s.code(),s.mine(),t.plusMinutes(10),t.plusMinutes(9),0.2,t,0.1,t,0.1)));
        assertThat(q.invalid).isEqualTo(2);
        assertThat(q.badSpan).isOne();
        assertThat(q.invalidHit).isOne();
        assertThat(q.invalidGasHit).isOne();
    }

    @Test @EnabledIfSystemProperty(named="aqjk.stat.audit.day", matches="[0-9-]+")
    void 三库只读核实() throws Exception {
        var day=LocalDate.parse(System.getProperty("aqjk.stat.audit.day"));
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj",new Db("新疆库",null,null,null,"新疆联网（新疆库，aqjk 只读）","XJLW"),
                "sg",new Db("陕甘库",null,null,null,"新疆联网（陕甘库，aqjk 只读）","XKJT"),
                "tg",new Db("托管库",null,null,null,"托管矿井（aqjk 只读）","MKTG")),
                ScreenLiveTest.MINES,Fx.rawRules(),List.of());
        var rules=new SensorRules(props.rules());
        var settings=new DbSettings(props).all();
        for (var key:List.of("sg","tg","xj")) {
            var mines=ScreenLiveTest.MINES.stream().filter(m -> m.db().equals(key)).toList();
            try (var db=new OracleDb(settings.get(key),OracleProperties.defaults())) {
                db.refreshTablesAsync("统计复查");
                for (int i=0;i<120 && !db.tables().loaded();i++) Thread.sleep(100);
                assertThat(db.tables().loaded()).isTrue();
                var src=new OracleSource(db,mines,35,rules.gasTypes(mines.stream().map(AqjkProperties.Mine::code).toList()));
                var live=src.realtime(null);
                assertThat(day).isBefore(live.now().toLocalDate());
                var audit=new HashMap<String,Quality>();
                for (var m:mines) audit.put(m.code(),new Quality(live.sensors().stream().filter(s -> m.code().equals(s.mine())).toList(),rules,live.now()));
                for (int h=0;h<24;h+=2) {
                    var start=day.atTime(h,0);
                    var group=src.stats(start,start.plusHours(2),false).stream().collect(java.util.stream.Collectors.groupingBy(Stat::mine));
                    group.forEach((mine,rows) -> audit.get(mine).read(rows));
                }
                for (var m:mines) {
                    var q=audit.get(m.code());
                    System.out.printf("QUALITY %s %s points=%d rows=%d other=%d extra=%d conflicts=%d gaps=%d invalid=%d max=%s min=%s badSpan=%d invalidHit=%d invalidGasHit=%d conflictHit=%d%n",
                            day,m.name(),q.points.size(),q.rows,q.other,q.duplicates,q.conflicts,q.gaps(),q.invalid,q.max,q.min,
                            q.badSpan,q.invalidHit,q.invalidGasHit,q.conflictHit);
                    assertThat(q.points).isNotEmpty();
                }
            }
        }
    }
}
