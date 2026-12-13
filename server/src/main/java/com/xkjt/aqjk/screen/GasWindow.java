package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.GasTrial.Batch;
import com.xkjt.aqjk.screen.GasTrial.Row;

/** 归档和每日取数共用同一套按矿汇总、单位检查、小时边界和原始状态处理。 */
final class GasWindow {
    private final int days;
    private final LocalDate end;
    final LocalDateTime start;
    private final Map<String,GasScreening> engines = new HashMap<>();
    private final Map<String,Summary> mines = new HashMap<>();
    private static final class Summary {
        final Set<Integer> raw = new HashSet<>(), stats = new HashSet<>();
        final List<GasScreening> points = new ArrayList<>();
    }

    GasWindow(LocalDate end, int days, List<Mine> configured) {
        this.end = end;
        this.days = days;
        start = end.minusDays(days).atStartOfDay();
        for (var m : configured) mines.put(m.code(),new Summary());
    }

    List<Batch> finish() {
        var results = new ArrayList<Batch>();
        mines.forEach((code,s) -> {
            if (s.points.isEmpty()) throw new IllegalArgumentException("缺少本矿有效气体测点");
            var order = Comparator.comparing(Row::time).thenComparing(Row::sensorCode).thenComparing(Row::kind).reversed();
            var batch = new Batch(code,end.minusDays(days).toString(),end.toString(),GasTrial.unreliable(code),s.raw.size(),s.stats.size(),
                    s.points.stream().mapToLong(p -> p.pairs).sum(),s.points.stream().mapToLong(p -> p.triples).sum(),
                    s.points.stream().mapToLong(p -> p.windows).sum(),s.points.stream().flatMap(p -> p.finish().stream()).sorted(order).toList());
            GasTrial.validate(code,batch,days);
            results.add(batch);
        });
        return results;
    }

    int seconds(String text) {
        return seconds(DbTime.parse(text));
    }

    int seconds(LocalDateTime time) {
        if (time==null) throw new IllegalArgumentException("回放时间无效");
        return Math.toIntExact(Duration.between(start,time).getSeconds());
    }

    void point(String code,String sensor,String gas,String address,Double limit,String unit,String asOf) {
        var mine = mines.get(code);
        if (mine==null || !sensor.startsWith(code) || engines.containsKey(sensor) || seconds(asOf)<days*86400
                || !(gas.equals("CO") ? "ppm".equalsIgnoreCase(unit) : "%".equals(unit) || "%ch4".equalsIgnoreCase(unit)))
            throw new IllegalArgumentException("气体清单与配置不一致");
        var p = new GasScreening.Point(sensor,address,gas,limit!=null && limit>0 ? limit : null,asOf);
        var engine = new GasScreening(p,start,days);
        engines.put(sensor,engine);
        mine.points.add(engine);
    }

    void event(String sensor,String type,int from,int until) {
        engine(sensor).event(type,from,until);
    }

    void sample(String sensor,int time,String status,Double value) {
        var p=engine(sensor);
        if (time>=0 && time<days*86400) mines.get(sensor.substring(0,12)).raw.add(time/86400);
        int flag;
        try { flag = status==null ? -1 : Integer.parseInt(status.strip()); }
        catch (NumberFormatException e) { flag = -1; }
        p.sample(time,flag,value);
    }

    void statistic(String sensor,int time,int duration,Double low,Double avg,Double high,Integer peak,String original) {
        var p=engine(sensor);
        var code=sensor.substring(0,12);
        if (time>=0 && time<days*86400) mines.get(code).stats.add(time/86400);
        p.statistic(time-(code.equals("141026014453") ? 300 : 0),duration,low,avg,high,peak,original);
    }

    void fedHour(int hour) {
        if (hour>=-6) for (var p : engines.values()) p.closeHour(hour-1);
    }

    private GasScreening engine(String code) {
        var p=engines.get(code);
        if (p==null) throw new IllegalArgumentException("未知气体测点");
        return p;
    }

}
