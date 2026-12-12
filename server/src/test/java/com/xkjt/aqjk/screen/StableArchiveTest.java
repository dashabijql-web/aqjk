package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;

/** 逐条喂原始归档，核对正值恒定达到 24 小时的测点和精确时长。实际轮询只会看到其中部分读数。 */
@EnabledIfSystemProperty(named="aqjk.stable.archive",matches=".+")
class StableArchiveTest {
    private static BufferedReader open(Path dir, String name) throws IOException {
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(
                Files.newInputStream(dir.resolve(name+".tsv.gz")),65536), StandardCharsets.UTF_8));
    }

    private static class Track {
        final StableReadings tracker = new StableReadings(Duration.ofHours(24));
        final TreeMap<LocalDateTime,Double> samples = new TreeMap<>();
        final List<AlarmEvent> events = new ArrayList<>();
        final String mine, code, address, unit, kind;
        long longest;
        Track(String[] f) {
            mine=f[0]; code=f[1]; kind=f[2].toLowerCase(java.util.Locale.ROOT); address=f[3]; unit=f[5];
        }
        void flush(Map<String,ReviewRules.Finding> days) {
            if (samples.isEmpty()) return;
            for (var row : samples.entrySet()) {
                var at=row.getKey();
                var point=new MinePoints.Point(code,"",code.substring(16,20),"",kind,address,true,unit,null,null,null,null,
                        DbTime.fmt(at),true,null,false,row.getValue(),null,null,null,0,null);
                for (var hit : tracker.observe(mine,List.of(point),events,at)) {
                    longest=Math.max(longest,Duration.between(hit.start(),hit.observed()).getSeconds());
                    days.merge(code+at.toLocalDate(),hit,(a,b)->a.magnitude()>b.magnitude()?a:b);
                }
            }
            samples.clear();
        }
    }

    @Test void 三库正值恒定时长和复核记录与独立统计一致(@TempDir Path work) throws Exception {
        var dir=Path.of(System.getProperty("aqjk.stable.archive"));
        var end=LocalDate.parse(Files.readString(dir.resolve("window.txt")).strip());
        var mapper=JsonMapper.builder().build();
        int points=0, hits=0;
        long rows=0;
        Map<String,ReviewRules.Finding> days=new HashMap<>();
        for (String db : List.of("sg","tg","xj")) {
            var reference=mapper.readTree(Files.readAllBytes(dir.resolve(db+"-stable.json")));
            Map<String,Track> tracks=new HashMap<>();
            try (var input=open(dir,db+"-points")) {
                for (String line; (line=input.readLine())!=null;) {
                    var track=new Track(line.split("\t",-1));
                    assertThat(tracks.put(track.code,track)).isNull();
                }
            }
            try (var input=open(dir,db+"-events")) {
                for (String line; (line=input.readLine())!=null;) {
                    var f=line.split("\t",-1);
                    var t=tracks.get(f[0]);
                    t.events.add(new AlarmEvent("event",t.mine,t.code,t.code.substring(16,20),null,f[1],
                            DbTime.parse(f[2]),DbTime.parse(f[3]),true,t.address,t.unit,null,null));
                }
            }
            for (var day=end.minusDays(30);day.isBefore(end);day=day.plusDays(1)) {
                int hour=-1;
                try (var input=open(dir,db+"-raw-"+day)) {
                    for (String line; (line=input.readLine())!=null;) {
                        var f=line.split("\t",-1);
                        var time=DbTime.parse(f[1]);
                        if (hour!=time.getHour()) {
                            assertThat(time.getHour()).isGreaterThan(hour);
                            tracks.values().forEach(t->t.flush(days));
                            hour=time.getHour();
                        }
                        Double value="0".equals(f[2].strip()) ? OracleSource.parse(f[3]) : null;
                        tracks.get(f[0]).samples.merge(time,value==null?Double.NaN:value,(a,b)->a.equals(b)?a:Double.NaN);
                        rows++;
                    }
                }
                tracks.values().forEach(t->t.flush(days));
            }
            for (var t : tracks.values()) {
                long seconds=reference.path(t.code).path("positive").asLong(0);
                assertThat(t.longest).isEqualTo(seconds>=86400 ? seconds : 0L);
                if (t.longest>0) hits++;
                points++;
            }
            for (String code : reference.propertyNames()) assertThat(tracks.containsKey(code)).isTrue();
        }
        assertThat(points).isPositive();
        try (var local=LocalDb.open(work.resolve("stable.db"))) {
            var store=new ReviewStore(local);
            store.save(List.copyOf(days.values()));
            for (var m : ScreenLiveTest.MINES) {
                var entries=store.between(Set.of(m.code()),end.minusDays(30).atStartOfDay(),end.atStartOfDay());
                assertThat(entries).hasSize((int)days.values().stream().filter(r->r.mine().equals(m.code())).count());
                for (var e : entries) {
                    var expected=days.get(e.sensorCode()+e.observed().substring(0,10));
                    assertThat(e.rule()).isEqualTo("STABLE");
                    assertThat(e.start()).isEqualTo(DbTime.fmt(expected.start()));
                    assertThat(e.observed()).isEqualTo(DbTime.fmt(expected.observed()));
                    assertThat(e.magnitude()).isEqualTo(expected.magnitude());
                }
            }
            assertThat(local.jdbc().queryForObject("SELECT count(*) FROM derived_alarm",Integer.class)).isZero();
        }
        System.out.printf("STABLE points=%d rows=%d hits=%d pointDays=%d%n",points,rows,hits,days.size());
    }
}
