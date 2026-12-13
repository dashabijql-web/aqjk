import java.nio.file.*;
import java.sql.Connection;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Stream;

/** A7 C 档。独立读取只读库，比对传入的首页快照。不读取账号会话，不写正在运行的 A/B 对账目录。 */
public class CurveCheck extends Reconcile {
    record Span(LocalDateTime start, LocalDateTime end) {
        boolean cuts(LocalDateTime a, LocalDateTime b) { return a.isBefore(end) && b.isAfter(start); }
    }
    record Slot(String sensor, LocalDateTime start, LocalDateTime end, double value) {}
    static LocalDateTime time(String s) {
        if (s == null || s.trim().length() != 19) return null;
        try {
            var parsed = LocalDateTime.parse(s.trim(), F);
            return parsed.format(F).equals(s.trim()) ? parsed : null;
        } catch (DateTimeException e) { return null; }
    }
    static Map<String,List<Span>> masks(Facts facts, Map<String,Sensor> sensors, LocalDateTime now) {
        // 同刻重传先取有效且较晚的结束。填过但无法解析的结束优先于空值，仅遮到开始时刻。
        var best = Comparator.comparing((Alarm a) -> a.end() != null)
                .thenComparing(a -> time(a.end()), Comparator.nullsFirst(Comparator.naturalOrder()));
        Map<String,Alarm> unique = new LinkedHashMap<>();
        Stream.of(facts.alarms, facts.ended, facts.open).flatMap(Collection::stream)
                .filter(a -> sensors.containsKey(a.sensor()) && sensors.get(a.sensor()).mine().equals(a.mine())
                        && (a.type().equals("004") || a.type().equals("007")) && time(a.start()) != null)
                .forEach(a -> unique.merge(a.id(), a, java.util.function.BinaryOperator.maxBy(best)));
        var events = unique.values();
        Map<String,String> newest = new HashMap<>();
        for (var a : events) newest.merge(a.sensor()+a.type(),a.start(),(x,y) -> x.compareTo(y)>0?x:y);
        Map<String,List<Span>> result = new HashMap<>();
        for (var a : events) {
            var s = sensors.get(a.sensor());
            boolean cal = a.type().equals("007");
            int bits = s.status()==null ? 0 : s.status();
            var start = time(a.start());
            var stop = time(a.end());
            if (a.end() != null) stop = (stop == null ? start : stop).plusSeconds(cal ? 120 : 0);
            else {
                boolean current = a.start().equals(newest.get(a.sensor()+a.type())) && (cal
                        ? (bits & 4) != 0 || !start.isBefore(now.minusHours(2))
                        : (bits & 128) != 0 || "004".equals(s.warn()));
                stop = current ? now : start.plusMinutes(cal ? 15 : 10);
            }
            result.computeIfAbsent(a.sensor(), k -> new ArrayList<>()).add(new Span(start.minusSeconds(cal ? 30 : 0),stop));
        }
        return result;
    }

    static int compare(Mine m, Map<String,Object> row, LocalDateTime now) throws Exception {
        var first = now.withMinute(0).withSecond(0).withNano(0).minusHours(23);
        var stop = now.plusMinutes(5);
        var facts = new Facts();
        load(m.db(),List.of(m),now,now,facts);
        Map<String,Sensor> sensors = new HashMap<>();
        for (var x : distinct(facts.sensors.getOrDefault(m.code(),List.of())))
            if (Set.of("ch4","co").contains(kindOf(m.code(),x))) sensors.put(x.code(),x);
        if (sensors.isEmpty()) throw new IllegalStateException("没有有效气体测点，无法抽查");
        var spans = masks(facts,sensors,now);
        Map<String,Slot> slots = new HashMap<>();
        try (Connection conn = connect(m.db())) {
            for (var lo = first; lo.isBefore(stop); lo = lo.plusHours(1)) {
                var hi = lo.plusHours(1).isAfter(stop) ? stop : lo.plusHours(1);
                var table = OWNER.get(m.db()) + ".SENSOR_STATISTIC_" + lo.format(DateTimeFormatter.ofPattern("yyyyMM"));
                query(conn, "select /*+ INDEX(s (STARTTIME)) */ sensor_code, starttime, endtime, max_value from " + table
                        + " s where mine_code in (?) and starttime>=? and starttime<? and substr(sensor_code,17,4) in ('0001','0011','0043','0044','0004')",
                        rs -> {
                            String code=rs.getString(1);
                            var a=time(rs.getString(2)); var b=time(rs.getString(3));
                            var v=num(rs.getString(4));
                            if (v==null || a==null || !sensors.containsKey(code)) return;
                            var slot = new Slot(code,a,b==null || !b.isAfter(a) ? a.plusMinutes(5) : b,v);
                            slots.merge(code+"|"+a,slot,(x,y)->x.value()>=y.value()?x:y);
                        },m.code(),lo.format(F),hi.format(F));
            }
        }
        return compareSlots(m, row, first, sensors, spans, slots.values());
    }

    static int compareSlots(Mine m, Map<String,Object> row, LocalDateTime first, Map<String,Sensor> sensors,
            Map<String,List<Span>> spans, Collection<Slot> slots) {
        int errors=0;
        for (String kind : List.of("ch4","co")) {
            var series=list(row.get(kind+"Trend"));
            if (series.size()!=24) throw new IllegalArgumentException("曲线不是 24 个时刻");
            Double[] highs=new Double[24];
            int masked=0;
            for (var s : slots) {
                if (s.start().isBefore(first)) continue;
                if (!kindOf(m.code(),sensors.get(s.sensor())).equals(kind)) continue;
                int index=(int)Duration.between(first,s.start()).toHours();
                if (index>=24) continue;
                if (spans.getOrDefault(s.sensor(),List.of()).stream().anyMatch(w->w.cuts(s.start(),s.end()))) { masked++; continue; }
                highs[index]=worst(highs[index],s.value(),true);
            }
            int missing=0, mismatch=0;
            for (int i=0;i<23;i++) {
                if (highs[i]==null && series.get(i)==null) missing++;
                if (Objects.equals(dbl(series.get(i)),highs[i])) continue;
                System.out.printf("差异 %s %s %s 接口=%s SQL=%s%n",m.name(),kind,first.plusHours(i),series.get(i),highs[i]);
                mismatch++;
            }
            var current=dbl(series.get(23));
            boolean low=highs[23]!=null && (current==null || current<highs[23]);
            System.out.printf("C %s %s 完整小时=23 双方缺值=%d 遮挡段=%d 差异=%d 当前小时接口=%s 统计下界=%s 低于下界=%s%n",
                    m.name(),kind,missing,masked,mismatch,current,highs[23],low);
            errors+=mismatch+(low?1:0);
        }
        return errors;
    }
    public static void main(String[] args) throws Exception {
        if (args.length==0) throw new IllegalArgumentException("请传入快照 JSON 文件路径");
        int errors=0;
        for (String arg : args) {
            var json=map(new Json(Files.readString(Path.of(arg))).value());
            var now=time(str(json.get("updateTime")));
            var input=list(json.get("mines"));
            var rows=byCode(input);
            if (now==null || rows.isEmpty() || rows.size()>3 || rows.size()!=input.size())
                throw new IllegalArgumentException("每份快照选 1 至 3 个不同矿，须含有效 updateTime");
            for (var code : rows.keySet()) {
                var mine=MINES.stream().filter(m->m.code().equals(code)).findFirst().orElseThrow();
                errors+=compare(mine,rows.get(code),now);
            }
        }
        if (errors!=0) throw new IllegalStateException("曲线待复核项 "+errors);
    }
}
