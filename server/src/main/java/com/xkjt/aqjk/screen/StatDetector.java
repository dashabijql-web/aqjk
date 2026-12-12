package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Codes.Level;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Dir;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 5 分钟统计判报警（计划"实时值判出的报警也算"3.6）。实时 1 分钟才一个读数，两次之间的尖峰只有统计的最大 / 最小值看得到（用户 12-11 18:47 定两样都用）。
 *
 * <p>怎么判（用户 12-11 18:55、19:15、21:20 定）：
 * <ul>
 * <li>最大值 ≥ 报警值（或最小值 ≤ 下限，下限同实时那几类）就是报警，<b>以极值时刻为准</b>：不看矿上标的时段（玉华整体标晚一个 5 分钟、
 *     郭家河一半照抄上一段），报警的开始 = 结束 = 极值时刻，页面写"&lt;1分"；同一测点同一极值时刻只算一次</li>
 * <li>新疆几个测点的极值时刻早正好 100 万秒（厂家时间换算的毛病）：加回来再用；离标的时段 1 小时以上、又不是这种的，当坏数据不用。
 *     另外时段长过 15 分钟、最小 ≤ 平均 ≤ 最大不成立、极值时刻比现在还晚 5 分钟以上的也不用</li>
 * <li>极值时刻所在的那 5 分钟里（含开始时正处在的状态），日表的实时读数带标校位（没挂超 30 分钟的）或故障位：不算；
 *     极值时刻落在矿上的标校记录（007）开始～结束之间的也不算（哈密的实时晚 2～3 分钟，用户 12-11 定，不留余量）</li>
 * <li>矿上报了的（同测点报警档、前后 2 分钟重叠）不另算；平台实时已经判出的（前后 3 分钟）也不另算，统计的峰值更极端就补到那条上</li>
 * </ul>
 * 统计晚 5～10 分钟才到，判出来时多半已经过去了：直接是"已结束"；到时矿上还没有报警记录就记"矿上没传"。只在这个库的采集线程上用。
 */
final class StatDetector {

    /** 极值时刻最早可以比标的开始早多少（郭家河照抄上一段，最早见过 37 分钟） */
    static final Duration EARLIEST = Duration.ofMinutes(60);
    /** 极值时刻最晚可以比标的结束晚多少 */
    static final Duration LATEST = Duration.ofSeconds(60);
    /** 新疆几个测点极值时刻早的那么多 */
    static final long MILLION = 1_000_000L;
    /** 统计时段最长多长（协议是 5 分钟；郭家河 300～305 秒） */
    static final Duration MAX_SPAN = Duration.ofMinutes(15);
    /** 判过的 (测点, 方向, 极值时刻) 记多久（每次回看 60 分钟，同一行会被取到 12 次） */
    static final Duration REMEMBER = Duration.ofHours(3);

    private static final Set<String> FAULT_TYPES = Set.of(Codes.T_BREAK, Codes.T_STATION_POWER, Codes.T_STATION_DOWN);

    /** 判的时候要查的：日表的实时读数、附近已有的平台判出的报警（内存里的 + 本机库里的） */
    interface Lookup {
        List<Reading> readings(String sensor, LocalDateTime from, LocalDateTime to);

        List<Derived> nearby(String sensor, LocalDateTime from, LocalDateTime to);

        /** 内存里看到过这个测点在这段时间带着故障位：肯定不算，不用再去查日表（一个分站掉线几十个测点一起，一个个查会把采集线程占住，第十五轮 #28） */
        default boolean faultSeen(String sensor, LocalDateTime from, LocalDateTime to) {
            return false;
        }
    }

    private final String db;
    private final SensorRules rules;
    private final DetectProperties p;
    /** 判过的：测点|方向|极值时刻 → 判的时候（库的时钟） */
    private final Map<String, LocalDateTime> decided = new HashMap<>();
    /** 自己判出来的（近 3 小时）：同一测点 3 分钟内的统计点算同一次 */
    private final List<Derived> recent = new ArrayList<>();
    /** 变了、交出去了还没写成的（写成了 dirty 就没了）：下一轮接着交出去。极值时刻判过一次就不重判，不留着就再也写不进去了（3.12a） */
    private final List<Derived> unsaved = new ArrayList<>();
    /** 这一轮矿上的标校记录（007），测点 → 记录 */
    private Map<String, List<AlarmEvent>> calOf = Map.of();

    StatDetector(String db, SensorRules rules, DetectProperties p) {
        this.db = db;
        this.rules = rules;
        this.p = p;
    }

    /** 后端重启：把本机库里近 3 小时统计判出的接回来（接着等矿上记录、3 分钟内又来一个接在后面）；别的来源、更早的不要。 */
    void restore(Collection<Derived> rows, LocalDateTime now) {
        recent.clear();
        for (Derived d : rows) {
            if (!"STAT_EXTREME".equals(d.source) || d.end == null || d.end.isBefore(now.minus(REMEMBER))) continue;
            d.dirty = false;
            recent.add(d);
        }
        recent.sort(Comparator.comparing(d -> d.start));
    }

    /** 近 3 小时自己判出来的（测试看）。 */
    List<Derived> recent() {
        return recent;
    }

    /**
     * 跑一轮（每次取到统计以后）。
     *
     * @return 要写本机库的：新判出的、自己判的又并进新点的（结束、次数、峰值变了），被补了峰值的本机库里的老记录
     *         （内存里实时那条被补的，等实时那边下一轮写），和上一轮没写成的
     */
    List<Derived> cycle(LocalDateTime now, List<Stat> rows, Map<String, Sensor> sensors, List<AlarmEvent> ycbj, Lookup lookup) {
        Map<String, List<AlarmEvent>> alarmsOf = new HashMap<>(), faultsOf = new HashMap<>(), calOf = new HashMap<>();
        for (AlarmEvent e : ycbj) {
            if (e.level() == Level.ALARM) alarmsOf.computeIfAbsent(e.sensor(), k -> new ArrayList<>(2)).add(e);
            else if (e.type() != null && FAULT_TYPES.contains(e.type())) faultsOf.computeIfAbsent(e.sensor(), k -> new ArrayList<>(2)).add(e);
            else if (Codes.T_CALIBRATE.equals(e.type())) calOf.computeIfAbsent(e.sensor(), k -> new ArrayList<>(2)).add(e);
        }
        this.calOf = calOf;
        unsaved.removeIf(d -> !d.dirty);
        List<Derived> out = new ArrayList<>(unsaved);
        List<Stat> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing(Stat::start));
        for (Stat r : sorted) {
            Sensor s = sensors.get(r.sensor());
            if (s == null || !"MN".equals(s.valueType()) || s.type() == null || Codes.FAULT_SENSOR_TYPES.contains(s.type())) continue;
            if (!sane(r)) continue;
            if (RealtimeDetector.positive(s.alarmMax()) && r.max() != null && r.max() >= s.alarmMax())
                judge(now, r, s, Dir.HIGH, r.max(), r.maxTime(), alarmsOf, faultsOf, lookup, out);
            if (RealtimeDetector.lowEnabled(rules, s) && r.min() != null && r.min() <= s.alarmMin())
                judge(now, r, s, Dir.LOW, r.min(), r.minTime(), alarmsOf, faultsOf, lookup, out);
        }
        // 还没对上矿上记录的：每轮再对一次（判出来以后矿上才报、或才补了结束时间的，3.12a；不然要等 3 小时后出了内存、对账时才改）；
        // 还在等的（极少：统计晚到的少于 90 秒）等够了记"矿上没传"
        for (Derived d : recent) {
            if (d.ycbj.matched()) continue;
            boolean waiting = d.ycbj == Ycbj.PENDING;
            if (!matched(d, alarmsOf.getOrDefault(d.sensor, List.of()), now)) {
                if (!waiting || now.isBefore(d.start.plus(p.ycbjGrace()))) continue;
                d.ycbj = Ycbj.UNREPORTED;
            }
            d.dirty = true;
            if (!out.contains(d)) out.add(d);
        }
        LocalDateTime cut = now.minus(REMEMBER);
        decided.values().removeIf(t -> t.isBefore(cut));
        for (Iterator<Derived> it = recent.iterator(); it.hasNext();) if (it.next().end.isBefore(cut)) it.remove();
        unsaved.clear();
        unsaved.addAll(out);
        return out;
    }

    /** 时段不长过 15 分钟、最小 ≤ 平均 ≤ 最大（重传的、算错的不要） */
    static boolean sane(Stat r) {
        if (r.start() == null || r.end() == null || r.end().isBefore(r.start())) return false;
        if (Duration.between(r.start(), r.end()).compareTo(MAX_SPAN) > 0) return false;
        double eps = 1e-6;
        if (r.min() != null && r.max() != null && r.min() > r.max() + eps) return false;
        if (r.avg() != null && r.min() != null && r.avg() < r.min() - eps) return false;
        return r.avg() == null || r.max() == null || r.avg() <= r.max() + eps;
    }

    /**
     * 极值时刻能不能用：在 [标的开始 − 60 分钟, 标的结束 + 60 秒] 里就用；早了正好 100 万秒（加回来落在标的时段前后 5 分钟里）就加回来；
     * 别的、或比现在还晚 5 分钟以上的不用（null）。
     */
    static LocalDateTime usableTime(LocalDateTime ext, Stat r, LocalDateTime now) {
        if (ext == null) return null;
        LocalDateTime hi = r.end().plus(LATEST);
        LocalDateTime t = ext;
        if (t.isBefore(r.start().minus(EARLIEST))) {
            t = ext.plusSeconds(MILLION);
            if (t.isBefore(r.start().minusMinutes(5)) || t.isAfter(hi)) return null;
        }
        if (t.isAfter(hi) || t.isAfter(now.plusMinutes(5))) return null;
        return t;
    }

    private void judge(LocalDateTime now, Stat r, Sensor s, Dir dir, double value, LocalDateTime rawExt, Map<String, List<AlarmEvent>> alarmsOf,
            Map<String, List<AlarmEvent>> faultsOf, Lookup lookup, List<Derived> out) {
        LocalDateTime ext = usableTime(rawExt, r, now);
        if (ext == null) return;
        String key = s.code() + "|" + dir + "|" + DbTime.fmt(ext);
        if (decided.containsKey(key)) return;
        decided.put(key, now);

        LocalDateTime slotStart = ext.truncatedTo(ChronoUnit.HOURS).plusMinutes(ext.getMinute() / 5 * 5L), slotEnd = slotStart.plusMinutes(5);
        // 矿上报了的不另算；矿上正报着断线、基站断电、基站不通的不算
        if (ycbjAround(alarmsOf.get(s.code()), ext.minus(p.matchSlack()), ext.plus(p.matchSlack()), now)) return;
        if (ycbjAround(faultsOf.get(s.code()), slotStart, slotEnd, now)) return;
        // 极值时刻落在矿上的标校记录（007）开始～结束之间：算标校（用户 12-11 22:1x 定，只对统计；不留余量）。
        // 哈密能源的实时比它的统计、标校记录晚 2～3 分钟，标校刚开始那几分钟实时读数上还没有标校位（12-09、12-10 回放 14 条全是这种）
        if (ycbjAround(calOf.get(s.code()), ext, ext, now)) return;
        if (lookup.faultSeen(s.code(), slotStart, slotEnd)) return;
        // 那 5 分钟里标校、故障：查日表；平台已经判出的：内存里没有就查本机库（候选很少）。哪个查不了都下一轮再判。
        // 只认没对上矿上记录的（对上了的不显示，并进去这次就丢了，第十五轮 #12）、方向一样或只靠状态位判的（先低后高是两回事，#13）
        List<Derived> near = new ArrayList<>();
        Predicate<Derived> same = d -> d.unmatched() && (d.dir == dir || d.dir == Dir.STATUS);
        try {
            List<Reading> rd = lookup.readings(s.code(), slotStart.minus(p.calibrateStuck()).minusMinutes(5), slotEnd);
            if (excluded(rd, slotStart, slotEnd, p.calibrateStuck())) return;
            for (Derived d : recent)
                if (d.sensor.equals(s.code()) && same.test(d) && d.overlaps(ext.minus(p.mergeGap()), ext.plus(p.mergeGap()), now)) near.add(d);
            if (near.isEmpty())
                for (Derived d : lookup.nearby(s.code(), ext.minus(p.mergeGap()), ext.plus(p.mergeGap()))) if (same.test(d)) near.add(d);
        } catch (RuntimeException e) { // 取数、查库的那边自己记日志
            decided.remove(key);
            return;
        }
        // 平台已经判出的（实时的、统计的）前后 3 分钟有：不另算，峰值更极端就补上
        if (!near.isEmpty()) {
            for (Derived d : near) {
                if (d.dir != dir) continue;
                boolean mine = recent.contains(d), changed = false;
                if (mine && ext.isAfter(d.end)) { // 自己判的统计点：3 分钟内又一个，接在后面
                    d.end = ext;
                    d.repeat++;
                    changed = true;
                }
                if (d.peak == null || (dir == Dir.LOW ? value < d.peak : value > d.peak)) {
                    d.peak = value;
                    d.peakTime = ext;
                    changed = true;
                }
                if (!changed) continue;
                d.dirty = true;
                // 自己判的、本机库里的老记录：交出去写（自己判的多半一出生就是"矿上没传"，不交出去就只改了内存，12-11 Gemini 抽查查出）；
                // 内存里实时那条：等实时那边下一轮写
                if ((mine || (d.writtenAt == null && d.id != null)) && !out.contains(d)) out.add(d);
            }
            return;
        }
        Derived d = new Derived("STAT|" + s.code() + "|" + dir + "|" + DbTime.fmt(ext), db, s.mine(), s.code(), s.type(), Codes.T_OVER, dir,
                rules.envGas(s.mine(), s.type(), s.address()), ext, now);
        d.source = "STAT_EXTREME";
        d.address = s.address();
        d.unit = s.unit();
        d.threshold = dir == Dir.HIGH ? s.alarmMax() : s.alarmMin();
        d.disThreshold = dir == Dir.HIGH ? s.disAlarmMax() : s.disAlarmMin();
        d.peak = value;
        d.peakTime = ext;
        d.lastValue = value;
        d.lastSeen = ext;
        d.active = false;
        d.end = ext;
        d.closeReason = "STAT_POINT";
        d.estimated = true;
        d.slotStart = r.start();
        d.slotEnd = r.end();
        if (!ext.equals(rawExt)) d.meta = "{\"timeFixedSeconds\":" + MILLION + "}";
        d.ycbj = now.isBefore(ext.plus(p.ycbjGrace())) ? Ycbj.PENDING : Ycbj.UNREPORTED;
        recent.add(d);
        out.add(d);
    }

    private static boolean ycbjAround(List<AlarmEvent> es, LocalDateTime from, LocalDateTime to, LocalDateTime now) {
        if (es == null) return false;
        for (AlarmEvent e : es) if (!e.start().isAfter(to) && !e.until(now).isBefore(from)) return true;
        return false;
    }

    private boolean matched(Derived d, List<AlarmEvent> es, LocalDateTime now) {
        for (AlarmEvent e : es) {
            if (e.start().isAfter(d.end.plus(p.matchSlack())) || e.until(now).isBefore(d.start.minus(p.matchSlack()))) continue;
            d.ycbj = d.ycbj == Ycbj.UNREPORTED ? Ycbj.LATE_MERGED : Ycbj.MERGED;
            d.matchedKey = e.key();
            d.matchedAt = now;
            return true;
        }
        return false;
    }

    /**
     * 那 5 分钟 [slotStart, slotEnd) 里（含开始时正处在的状态 = 开始前最后一条读数）有没有：带故障位的，或带标校位、
     * 而且这段标校连着挂了不到 30 分钟的（挂太久的不再信）。读数按时间排好。
     */
    static boolean excluded(List<Reading> rd, LocalDateTime slotStart, LocalDateTime slotEnd, Duration stuck) {
        Reading before = null;
        LocalDateTime calRun = null; // 当前这段标校从哪条读数开始
        for (Reading r : rd) {
            boolean cal = (r.status() & Codes.ST_CALIBRATE) != 0;
            if (!cal) calRun = null;
            else if (calRun == null) calRun = r.time();
            if (r.time().isBefore(slotStart)) {
                before = r;
                continue;
            }
            if (!r.time().isBefore(slotEnd)) break;
            if (bad(r, calRun, stuck, r.time())) return true;
        }
        // 开始时正处在的状态：开始前最后一条（它所在那段标校的起点按读数往前找）
        if (before != null) {
            LocalDateTime run = null;
            for (Reading r : rd) {
                if (r.time().isAfter(before.time())) break;
                boolean cal = (r.status() & Codes.ST_CALIBRATE) != 0;
                if (!cal) run = null;
                else if (run == null) run = r.time();
            }
            return bad(before, run, stuck, slotStart); // 按这 5 分钟开始那一刻算标校已经挂了多久
        }
        return false;
    }

    /** 这条读数（在 at 那一刻）算不算标校、故障：故障算；标校位挂了不到 30 分钟算（挂太久不再信；从查的第一条就带着的按第一条算起） */
    private static boolean bad(Reading r, LocalDateTime calRun, Duration stuck, LocalDateTime at) {
        if ((r.status() & Codes.ST_NOT_REAL) != 0) return true;
        if ((r.status() & Codes.ST_CALIBRATE) == 0) return false;
        return calRun == null || at.isBefore(calRun.plus(stuck));
    }
}
