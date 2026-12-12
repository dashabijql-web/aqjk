package com.xkjt.aqjk.screen;

import static org.junit.jupiter.api.Assertions.assertTrue;
import java.time.LocalDate;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleProperties;
import com.xkjt.aqjk.oracle.TableCatalog.Family;

@EnabledIfSystemProperty(named="aqjk.midnight.end", matches=".+")
class MidnightLiveTest {
    @Test void 郭家河零点核实() throws Exception {
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT")), Fx.SG_MINES, Fx.rawRules(), List.of());
        var end=LocalDate.parse(System.getProperty("aqjk.midnight.end")).atStartOfDay();
        try (var db=new OracleDb(new DbSettings(props).all().get("sg"),OracleProperties.defaults())) {
            db.refreshTablesAsync("跨日核实");
            for (int i=0;i<120 && !db.tables().loaded();i++) Thread.sleep(100);
            assertTrue(db.tables().loaded());
            var source=new OracleSource(db,List.of(Fx.SG_MINES.get(0)),35,List.of("0001","0004"));
            int days=Integer.getInteger("aqjk.midnight.days",7);
            assertTrue(days>=1 && days<=7);
            for (int i=days;i>0;i--) {
                var at=end.minusDays(i);
                var primary=db.tables().at(Family.SENSOR_MONITOR,at).orElseThrow();
                var extra=new HashSet<Row>();
                for (var date : List.of(at.minusDays(1),at.plusDays(1))) {
                    var table=db.tables().at(Family.SENSOR_MONITOR,date).orElseThrow();
                    var rows=read(db,table.name(),at,at.plusDays(1));
                    System.out.printf("MIDNIGHT %s previous=%s count=%d%n",at,date.isBefore(at),rows.size());
                    extra.addAll(rows);
                }
                var existing=new HashMap<String,Set<Row>>();
                for (int h=0;h<24;h++) {
                    var from=at.plusHours(h);
                    for (var row:read(db,primary.name(),from,from.plusHours(1)))
                        existing.computeIfAbsent(row.key(),k->new HashSet<>()).add(row);
                }
                int identical=0, conflicts=0, unique=0;
                for (var row:extra) {
                    var known=existing.get(row.key());
                    if (known==null) unique++;
                    else if (known.contains(row)) identical++;
                    else conflicts++;
                }
                var sample=extra.stream().filter(r -> !existing.containsKey(r.key()) &&
                        extra.stream().filter(s -> r.key().equals(s.key())).count()==1).findFirst();
                if (sample.isPresent()) {
                    var row=sample.get();
                    var start=DbTime.parse(row.time());
                    var stop=start.plusSeconds(1);
                    var actual=source.monitor(start,stop);
                    assertTrue(actual.stream().allMatch(r -> r.sensor().startsWith(Fx.GJH) && r.time().equals(start)));
                    assertTrue(actual.stream().filter(r -> r.sensor().equals(row.code())).count()==1);
                    var single=source.readings(row.code(),start,stop);
                    assertTrue(single.size()==1 && single.get(0).time().equals(start));
                    assertTrue(java.util.Objects.equals(single.get(0).value(),OracleSource.trim(row.value())));
                }
                System.out.printf("MIDNIGHT %s unique=%d identical=%d conflict=%d%n",at,unique,identical,conflicts);
            }
        }
    }
    record Row(String code,String time,String status,String value) {
        String key() {return code+"|"+time;}
    }
    private static List<Row> read(OracleDb db,String table,java.time.LocalDateTime from,java.time.LocalDateTime to) {
        return db.online("跨日核实",s->s.list(OracleSource.MONITOR_SQL.formatted(table,"?"),
                rs -> new Row(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)),
                DbTime.fmt(from),DbTime.fmt(to),Fx.GJH));
    }
}
