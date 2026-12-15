package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.GasTrial.Row;

/** 按测点逐小时试算。时间为相对窗口起点的北京本地秒，读取下一小时后再结算，留出遮挡和尖峰的后沿。 */
final class GasScreening {
    record Point(String code, String address, String gas, Double limit, String asOf) {}
    record Band(double average, double high, int peak, String original) {}
    private static final Set<String> BLOCK = Set.of("004","005","006","007","008");
    private static final Band INVALID = new Band(0,0,0,null);
    private final Point point;
    private final LocalDateTime origin;
    private final int end;
    private final double jumpLine, stepLine;
    private final TreeMap<Integer,Double> raw = new TreeMap<>();
    private final TreeMap<Integer,Integer> rawStatus = new TreeMap<>();
    private final TreeMap<Integer,Band> stats = new TreeMap<>();
    private final TreeMap<Integer,Integer> blocked = new TreeMap<>();
    private final TreeMap<Integer,Integer> alarmed = new TreeMap<>();
    private final TreeMap<Integer,Double> hours = new TreeMap<>();
    private final List<Row> rows = new ArrayList<>();
    private int nextHour = -7;
    private int lastHit;
    private Row run;
    long pairs, triples, windows;

    GasScreening(Point point, LocalDateTime origin, int days) {
        this.point = point;
        this.origin = origin;
        end = days * 86400;
        boolean co = "CO".equals(point.gas());
        if (!co && !"CH4".equals(point.gas())) throw new IllegalArgumentException("只支持环境甲烷和 CO");
        jumpLine = co ? 5 : .2;
        stepLine = co ? 5 : .05;
    }

    void event(String type, int start, int until) {
        int end = Math.max(until, start);
        if (BLOCK.contains(type)) block(start, end);
        if (Set.of("001", "002", "003").contains(type)) alarm(start, end);
    }

    private void block(int from, int until) {
        int a = from-900, b = until+900;
        var prev = blocked.floorEntry(a);
        if (prev != null && prev.getValue() >= a-1) {
            a = prev.getKey();
            b = Math.max(b,prev.getValue());
        }
        for (var e = blocked.ceilingEntry(a); e != null && e.getKey() <= b+1; e = blocked.ceilingEntry(a)) {
            b = Math.max(b,e.getValue());
            blocked.remove(e.getKey());
        }
        blocked.put(a,b);
    }

    private boolean hits(int a, int b) {
        var e = blocked.floorEntry(b);
        return e != null && e.getValue() >= a;
    }

    private void alarm(int from, int until) {
        int a = from - 900, b = until + 900;
        var prev = alarmed.floorEntry(a);
        if (prev != null && prev.getValue() >= a - 1) {
            a = prev.getKey();
            b = Math.max(b, prev.getValue());
        }
        for (var e = alarmed.ceilingEntry(a); e != null && e.getKey() <= b + 1; e = alarmed.ceilingEntry(a)) {
            b = Math.max(b, e.getValue());
            alarmed.remove(e.getKey());
        }
        alarmed.put(a, b);
    }

    private boolean alarmNear(int a, int b) {
        var e = alarmed.floorEntry(b);
        return e != null && e.getValue() >= a;
    }

    void sample(int t, int status, Double value) {
        rawStatus.put(t, status);
        if (status >= 0 && (status & (Codes.ST_OVER | Codes.ST_CUTOFF | Codes.ST_CALIBRATE | Codes.ST_NOT_REAL)) != 0) block(t,t);
        double v = status == 0 && valid(value) ? value : Double.NaN;
        raw.merge(t,v,(a,b) -> a.equals(b) ? a : Double.NaN);
    }

    private boolean rawOver(int from, int until) {
        for (var e : rawStatus.subMap(from, true, until, true).entrySet()) {
            if (e.getValue() >= 0 && (e.getValue() & Codes.ST_OVER) != 0) return true;
            var v = raw.get(e.getKey());
            if (point.limit() != null && valid(v) && v >= point.limit()) return true;
        }
        return false;
    }

    private boolean statOver(int from, int until) {
        return stats.subMap(from, true, until, true).values().stream()
                .anyMatch(b -> b != INVALID && point.limit() != null && b.high() >= point.limit());
    }

    private double noiseIqr(int at) {
        var values = raw.subMap(at - 1800, true, at, false).values().stream()
                .filter(GasScreening::valid).sorted().toList();
        if (values.size() < 30) return Double.NaN;
        return values.get((values.size() - 1) * 3 / 4) - values.get((values.size() - 1) / 4);
    }

    void statistic(int from, int duration, Double low, Double avg, Double high, Integer peak, String original) {
        Band b = duration >= 270 && duration <= 330 && valid(low) && valid(avg) && valid(high) && low <= avg && avg <= high
                && peak != null && peak >= from && peak < from+300 && original != null
                ? new Band(avg,high,peak,original) : INVALID;
        stats.merge(from,b,(x,y) -> x.equals(y) ? x : INVALID);
    }

    private static boolean valid(Double v) { return v != null && Double.isFinite(v) && v >= 0; }
    private static double round(double v) { return Math.rint(v * 1_000_000) / 1_000_000; }
    private String stamp(int t) { return DbTime.fmt(origin.plusSeconds(t)); }

    void closeHour(int hour) {
        if (hour != nextHour || hour > end/3600) throw new IllegalArgumentException("须按连续整小时结算，缺数小时也须结算");
        int from = hour*3600, to = from+3600;
        if (from >= 0 && from < end) peaks(from,to);
        var prior = raw.lowerEntry(from);
        int last = prior == null ? from-91 : prior.getKey();
        double prev = prior == null ? Double.NaN : prior.getValue();
        double[] sum = new double[60];
        int[] count = new int[60];
        boolean ok = !hits(from,to-1);
        for (var entry : raw.subMap(from,true,to,false).entrySet()) {
            int t = entry.getKey(), minute = (t-from)/60;
            double value = entry.getValue();
            if (Double.isNaN(value)) ok = false;
            else {
                sum[minute] += value;
                count[minute]++;
                if (from >= 0 && from < end && !Double.isNaN(prev) && t-last <= 90 && !hits(last,t)) {
                    pairs++;
                    double d = round(value-prev);
                    double iqr = noiseIqr(t);
                    // 窗口尚未积满时不擅自判为噪声；有足够正常样本后才启用 3×IQR。
                    boolean noise = Double.isFinite(iqr) && (iqr == 0 ? d >= jumpLine : d >= 3 * iqr);
                    boolean clean = !rawOver(last - 600, t + 900) && !alarmNear(last - 600, t + 900);
                    if (d >= jumpLine && noise && point.limit()!=null && value < point.limit() && clean)
                        rows.add(new Row(point.code(),point.address(),point.gas(),"A",stamp(t),stamp(last),stamp(t),round(prev),round(value),null,
                                d,d,jumpLine,d==jumpLine,point.limit(),null,null,point.asOf()));
                }
            }
            last = t;
            prev = value;
        }
        if (ok) {
            int minutes = 0, priorMinute = -3;
            double total = 0, extra = 0;
            for (int i=0;i<60;i++) if (count[i]>0) {
                if (i-priorMinute > 5) { ok=false; break; }
                double v = sum[i]/count[i], combined = total+v;
                extra += Math.abs(total)>=Math.abs(v) ? (total-combined)+v : (v-combined)+total;
                total = combined;
                priorMinute = i;
                minutes++;
            }
            if (ok && minutes>=45 && priorMinute>=57) hours.put(hour,(total+extra)/minutes);
        }
        // C 类“前 6 小时 vs 后 2 小时均值”已下线，不再生成持续变化候选。
        hours.headMap(hour-6,false).clear();
        raw.headMap(to-1800,false).clear();
        rawStatus.headMap(to-900,false).clear();
        stats.headMap(to-900,false).clear();
        while (!blocked.isEmpty() && blocked.firstEntry().getValue()<to-900) blocked.pollFirstEntry();
        nextHour++;
    }

    private void peaks(int from, int to) {
        Map.Entry<Integer,Band> left = null, middle = null;
        for (var right : stats.subMap(from-900,true,to+900,false).entrySet()) {
            if (left != null) {
                var a = left.getValue(); var b = middle.getValue(); var c = right.getValue();
                int x = left.getKey(), y = middle.getKey(), z = right.getKey();
                if (a != INVALID && b != INVALID && c != INVALID && b.peak()>=from && b.peak()<to
                        && Math.abs(y-x-300)<=30 && Math.abs(z-y-300)<=30 && !hits(x,z+299) && !alarmNear(x,z+299)
                        && (point.limit() == null || b.high() < point.limit())
                        && !rawOver(x - 900, z + 900) && !statOver(x - 900, z + 900)
                        && !alarmNear(x - 900, z + 900)) {
                    triples++;
                    double diff = round(b.high()-Math.max(a.average(),c.average()));
                    if (diff >= jumpLine && b.high()>Math.max(a.high(),c.high()))
                        rows.add(new Row(point.code(),point.address(),point.gas(),"B",stamp(b.peak()),stamp(y-300),stamp(y+600),
                                round(a.average()),round(b.high()),c.average(),diff,diff,jumpLine,diff==jumpLine,point.limit(),
                                b.original(),b.average(),point.asOf()));
                }
            }
            left=middle;
            middle=right;
        }
    }

    private void step(int h) {
        windows++;
        double base = hours.headMap(h).values().stream().mapToDouble(Double::doubleValue).sum()/6;
        double first = hours.get(h), second = hours.get(h+1);
        double d = round(first-base), following = round(second-base);
        double margin = Math.min(Math.abs(d),Math.abs(following));
        if (margin < stepLine || d*following<=0) return;
        if (run!=null && (lastHit+1!=h || run.change()*d<0)) {
            rows.add(run);
            run=null;
        }
        if (run==null || Math.abs(d)>Math.abs(run.change()))
            run = new Row(point.code(),point.address(),point.gas(),"C",stamp(h*3600),stamp((h-6)*3600),stamp((h+2)*3600),
                    round(base),round(first),round(second),d,margin,stepLine,margin==stepLine,point.limit(),null,null,point.asOf());
        lastHit=h;
    }

    List<Row> finish() {
        if (nextHour != end/3600+1) throw new IllegalStateException("回放窗口未结算完");
        var result = new ArrayList<>(rows);
        if (run!=null) result.add(run);
        return List.copyOf(result);
    }
}
