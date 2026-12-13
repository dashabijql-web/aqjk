package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.MinePoints.Point;
import com.xkjt.aqjk.screen.ReviewRules.Finding;

/** 归档只有提取时的测点时刻，不据此推断全矿过去 30 天是否停传。 */
@EnabledIfSystemProperty(named="aqjk.review.archive", matches=".+")
class ReviewArchiveTest {
    private record Key(String mine, String code, String rule, String day) {}
    private record Evidence(String first, String last, int count) {}

    // 归档精度为秒。按最后一条的北京时间归日，同次数留较晚的一组。
    private static final String REFERENCE = """
            WITH source AS (
                SELECT DISTINCT mine, code, CASE WHEN typ='004' THEN 'BREAKS' ELSE 'OVERS' END AS rule,
                    unixepoch(at) AS t, substr(at,1,10) AS day
                FROM archive WHERE typ='004' OR (typ='001' AND substr(code,17,1) IN ('0','3'))
            ), counts AS (
                SELECT *, min(t) OVER w AS a, count(*) OVER w AS n FROM source
                WINDOW w AS (PARTITION BY mine,code,rule ORDER BY t RANGE BETWEEN 3599 PRECEDING AND CURRENT ROW)
            ), ranked AS (
                SELECT *, row_number() OVER (PARTITION BY mine,code,rule,day ORDER BY n DESC,t DESC) AS rn
                FROM counts WHERE n>=5
            ) SELECT mine,code,rule,day,datetime(a,'unixepoch'),datetime(t,'unixepoch'),n FROM ranked WHERE rn=1
            """;

    private static MineFacts mine(String mine, List<Point> points, List<AlarmEvent> events) {
        return new MineFacts(mine,"","","",true,true,null,null,false,points.size(),0,0,
                List.of(),null,null,List.of(),List.of(),events,List.of(),List.of(),List.of(),points,List.of());
    }

    @Test void 核实逐日最高频次及提取时测点更新情况(@TempDir Path work) throws Exception {
        Path dir = Path.of(System.getProperty("aqjk.review.archive"));
        var end = LocalDate.parse(Files.readString(dir.resolve("window.txt")).strip()).atStartOfDay();
        var start = end.minusDays(30);
        var rules = Fx.rules();
        Map<String,Point> points = new HashMap<>();
        Map<String,List<AlarmEvent>> events = new HashMap<>();
        List<Finding> gaps = new ArrayList<>(), rows = new ArrayList<>();
        int expectedGaps = 0;
        for (String db : List.of("sg","tg","xj")) {
            try (var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(
                    Files.newInputStream(dir.resolve(db+"-distribution.tsv.gz"))), StandardCharsets.UTF_8))) {
                for (String line; (line=reader.readLine())!=null;) {
                    var f = line.split("\t",-1);
                    String mine=f[1], code=f[2], type=f[3];
                    assertThat(code.startsWith(mine)).isTrue();
                    if (f[0].equals("sensor")) {
                        assertThat(type.equals(code.substring(16,20))).isTrue();
                        var p = new Point(code,"",type,"",f[4],f[5],SensorTypes.analog(type),"",null,null,null,null,
                                f[6],true,null,false,null,null,null,null,0,null);
                        assertThat(points.put(code,p)).isNull();
                        var now = LocalDateTime.parse(f[7],DbTime.FMT);
                        var found = ReviewRules.scan(mine(mine,List.of(p),List.of()),now,rules,5,5);
                        if (!f[6].isEmpty()) {
                            var last=LocalDateTime.parse(f[6],DbTime.FMT);
                            long age=java.time.Duration.between(last,now).toSeconds();
                            if (age>1800) {
                                expectedGaps++;
                                assertThat(found).singleElement().matches(r -> r.rule().equals("POINT_GAP") &&
                                        r.start().equals(last) && r.observed().equals(now) && r.magnitude()==age/60);
                            } else assertThat(found).isEmpty();
                        } else assertThat(found).isEmpty();
                        gaps.addAll(found);
                    } else {
                        assertThat(f[0]).isEqualTo("event");
                        assertThat(type).isIn("001","004");
                        var p=points.get(code);
                        var at=LocalDateTime.parse(f[4],DbTime.FMT);
                        assertThat(at).isAfterOrEqualTo(start).isBefore(end);
                        events.computeIfAbsent(code,k->new ArrayList<>()).add(new AlarmEvent("",mine,code,p.type(),null,type,
                                at,DbTime.parse(f[5]),!f[5].isEmpty(),p.address(),"",null,null,Boolean.parseBoolean(f[6])));
                    }
                }
            }
        }
        assertThat(gaps).hasSize(expectedGaps);
        try (var local=LocalDb.open(work.resolve("review.db"))) {
            var jdbc=local.jdbc();
            jdbc.execute("CREATE TEMP TABLE archive(mine TEXT,code TEXT,typ TEXT,at TEXT)");
            var all=events.values().stream().flatMap(List::stream).toList();
            assertThat(all).isNotEmpty();
            jdbc.batchUpdate("INSERT INTO archive VALUES(?,?,?,?)",all,500,(ps,e)->{
                ps.setString(1,e.mine()); ps.setString(2,e.sensor()); ps.setString(3,e.type()); ps.setString(4,DbTime.fmt(e.start()));
            });
            Map<Key,Evidence> reference=new HashMap<>();
            jdbc.query(REFERENCE, rs -> {
                var key = new Key(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4));
                reference.put(key,new Evidence(rs.getString(5),rs.getString(6),rs.getInt(7)));
            });
            for (var byPoint : events.entrySet()) {
                var group=byPoint.getValue();
                var fact=mine(group.get(0).mine(),List.of(points.get(byPoint.getKey())),group);
                // 每两天整批到达一次，末次从窗口内最后一秒回看。各轮都只传快照保证可见的 49 小时。
                for (var until = start.plusDays(2); !until.isAfter(end); until=until.plusDays(2)) {
                    var now = until.minusSeconds(1);
                    var cutoff = now.minusHours(49);
                    var snapshot = group.stream().filter(e -> e.start().isAfter(cutoff) && !e.start().isAfter(now)).toList();
                    if (snapshot.isEmpty()) continue;
                    var batch = mine(fact.code(),fact.points(),snapshot);
                    for (var hit : ReviewRules.scan(batch,now,rules,5,5)) {
                        if (!hit.rule().equals("POINT_GAP")) rows.add(hit);
                    }
                }
            }
            var store=new ReviewStore(local);
            store.save(rows);
            Map<Key,Evidence> actual=new HashMap<>();
            for (var m : ScreenLiveTest.MINES) {
                var entries=store.between(Set.of(m.code()),start,end);
                for (var e : entries) {
                    assertThat(e.mineCode().equals(m.code())).isTrue();
                    var key=new Key(m.code(),e.sensorCode(),e.rule(),e.observed().substring(0,10));
                    assertThat(actual.put(key,new Evidence(e.start(),e.observed(),(int)e.magnitude()))).isNull();
                }
            }
            assertThat(actual.equals(reference)).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM anomaly_review",Integer.class)).isEqualTo(reference.size());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM derived_alarm",Integer.class)).isZero();
            System.out.printf("REVIEW points=%d events=%d gaps=%d%n",points.size(),all.size(),gaps.size());
            for (String rule : List.of("BREAKS","OVERS")) {
                var keys=actual.keySet().stream().filter(k->k.rule().equals(rule)).toList();
                System.out.printf("REVIEW %s points=%d days=%d max=%d%n",rule,keys.stream().map(Key::code).distinct().count(),
                        keys.size(),keys.stream().mapToInt(k->actual.get(k).count()).max().orElse(0));
            }
        }
    }
}
