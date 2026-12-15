package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Codes.Level;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 实时值判报警（计划"实时值判出的报警也算"3.5；口径是第十四轮"用户的决定"）。每轮实时之后跑一次，纯内存；要写本地库的变化由调用方存。
 *
 * <p>怎么判（用户 12-11 定：<b>能多严就多严</b>）：
 * <ul>
 * <li>模拟量（值类型 MN）：读数 ≥ 报警值（ALARM_MAX &gt; 0）算超上限；氧气、风速、水位这几类读数 ≤ 报警下限（ALARM_MIN &gt; 0）算低于下限；
 *     读数没超、只有状态位带超限 / 断电（1 / 2）的也算，但要防拖尾（矿上同一测点的报警刚结束 6 分钟内不算、连着两次读数都带着才算）</li>
 * <li>开关量：局扇、主扇、风门（1001 / 1010 / 1002，及算局扇的 1004）不按单个测点判（等同停的规则）；别的开关量只看状态位 1 / 2（同样防拖尾）</li>
 * <li>不判：分站电源 4002（算故障）；状态位带故障（16 / 32 / 64 / 128）或矿上正报着断线、基站断电、基站不通（004～006）；
 *     读数 30 分钟没更新；矿离线；<b>标校只认实时状态位带标校（4）</b>，前后不留余量，标校位连着挂 30 分钟以上不再信</li>
 * <li>矿上已经报着（或刚结束 90 秒以内的旧读数；哈密能源实时晚将近 3 分钟，放宽到 4 分钟）的不另开；平台先判出、矿上后来报的，记"对上了"，以矿上那条为准；
 *     矿上那条结束 90 秒后读数还超着，另开一条接着报。<b>矿上只报着馈电异常 003 的不算"已经报着"</b>：读数超了照样另报、也不拿它来对
 *     （用户 12-12 定；只报着断电 002 的照旧不另报，读数没超、只有状态位带着的也照旧，见 {@link AlarmEvent#standsFor}）</li>
 * <li>读数回到解除值以下就结束；3 分钟内又越限算同一次（接着原来那条，次数 +1；方向不同、或原来那条已经对上矿上记录的另开，第十五轮 #1）</li>
 * <li>中途断线 / 故障：井下甲烷、CO 照挂（读不到不等于安全，用户 12-11 同意），别的就此结束；测点连着两轮不见了算删了、结束；矿离线结束</li>
 * <li>判出来先算"等矿上的报警记录"，90 秒还没对上才记"矿上没传"</li>
 * </ul>
 * 只在这个库的采集线程上用。
 */
final class RealtimeDetector {

    enum Dir { HIGH, LOW, STATUS, PAIR }

    /** 有下限报警的几类（12-11 查三个库：ALARM_MIN &gt; 0 的只有风速 0002、温度 0003、负压 0006、水位 0007 / 0049、氧气 0012） */
    static final Set<String> LOW_TYPES = Set.of("0002", "0003", "0006", "0007", "0012", "0049");
    /** 局扇、风门、主扇：P0 不按单个测点自判（同停那次按成对规则判；单台局扇停是每天的主备切换试验） */
    static final Set<String> PAIR_TYPES = Set.of("1001", "1002", "1010");
    private static final Set<String> FAULT_TYPES = Set.of(Codes.T_BREAK, Codes.T_STATION_POWER, Codes.T_STATION_DOWN);

    /** 标校位从几点起一直挂着（矿上的时钟）；看不出来是 null。正式的先看内存里的状态位历史，没有再查日表。 */
    interface CalibrationClock {
        LocalDateTime since(Sensor s);
    }

    /** 平台判出的这条和矿上的报警记录对得怎么样（本机库 derived_alarm.ycbj_match_state 存的就是名字） */
    enum Ycbj {
        /** 刚判出来，还在等矿上的报警记录 */
        PENDING,
        /** 等够了也没有：矿上没传 */
        UNREPORTED,
        /** 对上了：以矿上那条为准 */
        MERGED,
        /** 先记了"矿上没传"，后来又补来了 */
        LATE_MERGED,
        /** 不需要拿单个矿上报来对（如局扇/主扇同停这类按组研判的报警） */
        NOT_APPLICABLE;

        boolean matched() {
            return this == MERGED || this == LATE_MERGED;
        }
    }

    /** 一条平台判出的报警（和本地库 derived_alarm 一行对应）。可变，只在采集线程上用。 */
    static final class Derived {
        Long id;
        final String uid, db, mine, sensor, sensorType, alarmType;
        final Dir dir;
        final SensorKind gas;
        String address, unit;
        Double threshold, disThreshold;
        Double peak, lastValue;
        LocalDateTime peakTime;
        final LocalDateTime start;
        LocalDateTime end, lastSeen;
        int repeat = 1;
        boolean active = true;
        String closeReason;
        Ycbj ycbj = Ycbj.PENDING;
        String matchedKey;
        LocalDateTime matchedAt;
        /** 判出来时库的时钟（等矿上的报警记录从这算） */
        final LocalDateTime detectedAt;
        boolean backfilled;
        /** 来源：null = 实时（按 dir 是 REALTIME_VALUE / REALTIME_STATUS）；STAT_EXTREME = 5 分钟统计判的；PAIR_LOCAL_FAN / PAIR_MAIN_FAN = 局扇/主扇同停 */
        String source;
        /** 按组判定的报警（局扇/主扇同停）使用 GROUP，并记录组 ID 与成员编码 JSON；单测点默认 SENSOR */
        String targetKind = "SENSOR";
        String groupId;
        String memberCodes;
        /** 统计判的：矿上标的统计时段（原样）、起止都取极值时刻（页面写"<1分"）、备注（如"极值时刻加了 100 万秒"） */
        LocalDateTime slotStart, slotEnd;
        boolean estimated;
        String meta;
        /** 开的时候矿上这个测点已经结束了的报警（矿上结束后读数还超才另开的这条，不能再拿它们来"对上"） */
        Set<String> knownEnded = Set.of();
        /** 上次写本地库时库的时钟；null = 还没写过 */
        LocalDateTime writtenAt;
        boolean dirty = true;
        int missing;

        Derived(String uid, String db, String mine, String sensor, String sensorType, String alarmType, Dir dir, SensorKind gas,
                LocalDateTime start, LocalDateTime detectedAt) {
            this.uid = uid;
            this.db = db;
            this.mine = mine;
            this.sensor = sensor;
            this.sensorType = sensorType;
            this.alarmType = alarmType;
            this.dir = dir;
            this.gas = gas;
            this.start = start;
            this.detectedAt = detectedAt;
        }

        String sourceKind() {
            if (source != null) return source;
            return dir == Dir.STATUS ? "REALTIME_STATUS" : "REALTIME_VALUE";
        }

        /** 这些已经写进本机库了（实时、统计判出的写完都用这个）。 */
        static void saved(Collection<Derived> ds, LocalDateTime now) {
            for (Derived d : ds) {
                d.dirty = false;
                d.writtenAt = now;
            }
        }

        /** 读数到了报警值判的（不是只靠状态位） */
        boolean byValue() {
            return dir != Dir.STATUS;
        }

        /** 没对上矿上的报警记录（还在等、或等过了没有）：这种才单独算一条报警 */
        boolean unmatched() {
            return !ycbj.matched();
        }

        /** 转成报警事件（并进今日报警等计数；key 用 event_uid，和矿上的不会重） */
        AlarmEvent toEvent() {
            String src = switch (sourceKind()) {
                case "STAT_EXTREME" -> AlarmEvent.STAT;
                case "PAIR_LOCAL_FAN" -> AlarmEvent.PAIR_LOCAL;
                case "PAIR_MAIN_FAN" -> AlarmEvent.PAIR_MAIN;
                default -> AlarmEvent.REALTIME;
            };
            return new AlarmEvent(uid, mine, sensor, sensorType, gas, alarmType, start, end, !active, address, unit, peak, threshold,
                    src, active ? null : closeReason, repeat, estimated, ycbj == Ycbj.UNREPORTED, null, dir == Dir.LOW);
        }

        /** [start, until(now)] 和 [from, to] 有没有重叠 */
        boolean overlaps(LocalDateTime from, LocalDateTime to, LocalDateTime now) {
            return !start.isAfter(to) && !until(now).isBefore(from);
        }

        /** 持续到什么时候：结束了是结束时间，没结束是 now（矿的钟比库快时是最后那条读数的时间） */
        LocalDateTime until(LocalDateTime now) {
            return !active ? end : now.isAfter(lastSeen) ? now : lastSeen;
        }

        @Override
        public String toString() {
            return uid + (active ? " 进行中" : " 结束 " + DbTime.fmt(end) + " " + closeReason) + " 峰值 " + peak + " ×" + repeat + " " + ycbj;
        }
    }

    private final String db;
    private final SensorRules rules;
    private final DetectProperties p;
    /** 测点 → 这个测点眼下的那一条（进行中的，或刚结束、3 分钟内可能续上的）。一个测点同时只有一条 */
    private final Map<String, Derived> open = new HashMap<>();
    /** 结束了、被新的一条顶掉、但还在等矿上报警记录的 */
    private final List<Derived> settling = new ArrayList<>();
    /** 只靠状态位的：测点 → 这一段状态位第一次看到时的读数时间（连着两次读数都带着才算） */
    private final Map<String, LocalDateTime> statusRun = new HashMap<>();
    /**
     * 测点 → 不是因为读数恢复收尾的（矿离线、测点没了、断线……）那条报警的最后一条读数。恢复以后实时表里还是这同一条时不拿它重开：
     * 不是新情况，编号（开始时间）也会和收了尾的那条一样、在本机库里互相覆盖（第十五轮 #6）
     */
    private final Map<String, LocalDateTime> closedFrame = new HashMap<>();
    /** 正在按日表回放（停机补算，3.8）：这时判出的记"补算出的"（backfilled） */
    private boolean replaying;
    /** 矿上的报警记录取到库的几点为止；null = 和 now 一样新。取不到的时候判出来的先等着，不说"矿上没传"（第十五轮 #14） */
    private LocalDateTime alarmsAsOf;

    RealtimeDetector(String db, SensorRules rules, DetectProperties p) {
        this.db = db;
        this.rules = rules;
        this.p = p;
    }

    /**
     * 后端重启：把本机库里没结束的、还在等矿上记录的、和刚结束的接回来。刚结束的也要（3.12a）：3 分钟内又越限要接着它，
     * 补算重新喂到停机前已经判过的读数时也靠它认出来。一个测点有几条时最新的放 open，别的放 settling（只等着对矿上的记录）。
     */
    void restore(Collection<Derived> rows) {
        open.clear();
        settling.clear();
        List<Derived> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing((Derived d) -> d.active).thenComparing(d -> d.start));
        for (Derived d : sorted) {
            d.dirty = false;
            d.writtenAt = null;
            if (!d.active && !"VALUE_RECOVERED".equals(d.closeReason)) closedFrame.put(d.sensor, d.lastSeen);
            Derived older = open.put(d.sensor, d);
            if (older != null) settling.add(older);
        }
    }

    /** 矿上的报警记录最后一次取成功时库的时钟（每轮之前设；不设就当和 now 一样新）。 */
    void alarmsAsOf(LocalDateTime t) {
        alarmsAsOf = t;
    }

    /**
     * 对上了的矿上报警里，平台按实时值看着还没完的（key）：矿上没结束它就是在进行中，不管实时表的报警状态跟没跟上
     * （对上以后平台那条不再显示，矿上那条又因为报警状态对不上不算进行中的话，两边都没有；3.10e）。
     */
    Set<String> confirmedYcbj(Predicate<Derived> pick) {
        Set<String> out = new HashSet<>();
        for (Derived d : open.values()) if (d.active && d.ycbj.matched() && d.matchedKey != null && pick.test(d)) out.add(d.matchedKey);
        return out;
    }

    /** 内存里的（进行中的 + 刚结束的），给快照、测试看。 */
    List<Derived> current() {
        List<Derived> out = new ArrayList<>(open.values());
        out.addAll(settling);
        return out;
    }


    /**
     * 跑一轮。
     *
     * @param now     库的时钟
     * @param sensors 实时表的有效测点
     * @param offline 离线的矿
     * @param ycbj    矿上报的（去重后的，内存里全部的）
     * @param cal     标校位挂了多久
     * @return 这一轮变了、要写本地库的（上一轮没写成的也在里面）
     */
    List<Derived> cycle(LocalDateTime now, List<Sensor> sensors, Set<String> offline, List<AlarmEvent> ycbj, CalibrationClock cal) {
        Map<String, List<AlarmEvent>> mine = new HashMap<>();
        Set<String> faulty = new HashSet<>(), calTail = new HashSet<>();
        Map<String, LocalDateTime> timeOf = new HashMap<>();
        if (!p.mineEndSlack().isEmpty()) for (Sensor s : sensors) if (s.valueTime() != null) timeOf.put(s.code(), s.valueTime());
        for (AlarmEvent e : ycbj) {
            Level lv = e.level();
            if (lv == Level.ALARM) mine.computeIfAbsent(e.sensor(), k -> new ArrayList<>(2)).add(e);
            else if (!e.ended() && e.type() != null && FAULT_TYPES.contains(e.type())) faulty.add(e.sensor());
            else if (calibrationTail(e, timeOf.get(e.sensor()))) calTail.add(e.sensor());
        }
        Set<String> present = new HashSet<>();
        for (Sensor s : sensors) {
            present.add(s.code());
            judge(now, s, offline.contains(s.mine()), mine.getOrDefault(s.code(), List.of()), faulty.contains(s.code()), calTail.contains(s.code()), cal);
        }
        statusRun.keySet().retainAll(present);
        // 实时表里没了的测点：连着两轮不见算删了
        for (Derived d : open.values()) {
            if (present.contains(d.sensor)) d.missing = 0;
            else if (d.active && ++d.missing >= 2) close(d, d.lastSeen, "SENSOR_REMOVED");
        }
        // 对矿上的报警记录：对上了记下；等够了还没有记"矿上没传"
        for (Derived d : open.values()) match(d, now, mine.getOrDefault(d.sensor, List.of()));
        for (Derived d : settling) match(d, now, mine.getOrDefault(d.sensor, List.of()));
        return collect(now);
    }

    /**
     * 停机补算（3.8）：按日表回放的一步，now 是这一步的时刻（这几条读数的时间，矿上的钟）。规则和 {@link #cycle} 一样，只是：
     * 只判这一步有新读数的测点，sweep 时再把手上进行中的过一遍（读数不来了要按"30 分钟没更新"、矿离线收尾）；
     * 日表看不出测点删没删，不按"实时表里没了"收尾；矿上的报警按 now 那一刻看到的样子给（还没开始的不给、now 以后才结束的当没结束）。
     *
     * @param changed 这一步有新读数的测点（读数、状态位、时间是日表的，报警值、类型、位置是此刻实时表的）
     * @param latest  测点 → 到这一步为止最新的那条（没读到过是 null）
     * @param ycbjAt  测点 → 矿上这个测点的报警（各档都给），按 now 那一刻的样子
     */
    List<Derived> replay(LocalDateTime now, List<Sensor> changed, Function<String, Sensor> latest, Set<String> offline,
            Function<String, List<AlarmEvent>> ycbjAt, CalibrationClock cal, boolean sweep) {
        replaying = true;
        try {
            Set<String> judged = new HashSet<>();
            for (Sensor s : changed) {
                judged.add(s.code());
                judgeAt(now, s, offline, ycbjAt, cal);
            }
            if (sweep)
                for (Derived d : new ArrayList<>(open.values())) {
                    if (!d.active || judged.contains(d.sensor)) continue;
                    Sensor s = latest.apply(d.sensor);
                    if (s != null) judgeAt(now, s, offline, ycbjAt, cal);
                    else if (offline.contains(d.mine)) close(d, d.lastSeen, "MINE_OFFLINE");
                }
            for (Derived d : open.values()) match(d, now, alarmsOf(ycbjAt.apply(d.sensor)));
            for (Derived d : settling) match(d, now, alarmsOf(ycbjAt.apply(d.sensor)));
            return collect(now);
        } finally {
            replaying = false;
        }
    }

    private void judgeAt(LocalDateTime now, Sensor s, Set<String> offline, Function<String, List<AlarmEvent>> ycbjAt, CalibrationClock cal) {
        List<AlarmEvent> es = ycbjAt.apply(s.code());
        boolean faulty = false, calTail = false;
        for (AlarmEvent e : es) {
            if (!e.ended() && e.type() != null && FAULT_TYPES.contains(e.type())) faulty = true;
            if (calibrationTail(e, s.valueTime())) calTail = true;
        }
        judge(now, s, offline.contains(s.mine()), alarmsOf(es), faulty, calTail, cal);
    }

    /**
     * 读数时间 t 落在矿上这条标校记录（007）结束后的放宽时间里：只有实时比自己的记录晚的矿（哈密能源）有，别的矿标校只认实时状态位、前后不留余量。
     * 12-09 哈密 CO：标校 11:11:52 结束，实时 11:15:36 标校位没了、读数还停在标气 141 上（用户 12-12 定和报警一样放宽 4 分钟）。
     */
    private boolean calibrationTail(AlarmEvent e, LocalDateTime t) {
        Duration slack = p.mineEndSlack().get(e.mine());
        return slack != null && t != null && Codes.T_CALIBRATE.equals(e.type()) && e.ended() && e.end() != null && !t.isBefore(e.end())
                && !t.isAfter(e.end().plus(slack));
    }

    private static List<AlarmEvent> alarmsOf(List<AlarmEvent> es) {
        if (es.isEmpty()) return es;
        List<AlarmEvent> out = new ArrayList<>(es.size());
        for (AlarmEvent e : es) if (e.level() == Level.ALARM) out.add(e);
        return out;
    }

    /** 这一轮要写本地库的（变了的、到心跳的）；结束了、写过了、不用再等矿上记录的从内存里拿掉 */
    private List<Derived> collect(LocalDateTime now) {
        List<Derived> out = new ArrayList<>();
        for (Iterator<Derived> it = open.values().iterator(); it.hasNext();) {
            Derived d = it.next();
            if (d.writtenAt == null && !d.dirty) d.writtenAt = now; // 重启接回来的
            if (d.active && !d.dirty && !now.isBefore(d.writtenAt.plus(p.heartbeat()))) d.dirty = true;
            if (d.dirty) out.add(d);
            else if (!d.active && now.isAfter(d.end.plus(p.mergeGap())) && d.ycbj != Ycbj.PENDING) it.remove(); // 本地库里有了
        }
        for (Iterator<Derived> it = settling.iterator(); it.hasNext();) {
            Derived d = it.next();
            if (d.dirty) out.add(d);
            else if (d.ycbj != Ycbj.PENDING) it.remove();
        }
        return out;
    }

    private void judge(LocalDateTime now, Sensor s, boolean mineOffline, List<AlarmEvent> ycbj, boolean ycbjFault, boolean calTail, CalibrationClock cal) {
        Derived d = open.get(s.code());
        boolean live = d != null && d.active;
        boolean analog = "MN".equals(s.valueType());
        if (s.type() == null || Codes.FAULT_SENSOR_TYPES.contains(s.type()) || (!analog && !switchJudged(s))) {
            // 报着的时候测点改了类型、值类型、名字（带上了"局扇"）：以后不再判它，收掉，不然永远停在进行中（第十五轮 #8）
            statusRun.remove(s.code());
            if (live) close(d, d.lastSeen, "RULE_CHANGED");
            return;
        }
        LocalDateTime t = s.valueTime();
        if (t == null) { // 读数时间没了：读不到。甲烷、CO 照挂，别的结束
            if (live && (mineOffline || d.gas == null)) close(d, d.lastSeen, mineOffline ? "MINE_OFFLINE" : "COLLECT_GAP");
            return;
        }
        // 停机补算从"判到哪了"往后喂，最多有一分钟是停机前已经判过的（上一段没写成、从断点重新喂也一样）：跳过，
        // 不然开始前的正常读数会把它结束掉、再续上多算一次，刚结束的会又开一条（3.12a；正好是收尾那条读数的由 closedFrame 挡）
        if (replaying && d != null) {
            if (now.isBefore(live ? d.lastSeen : d.end)) return;
            if (live && t.isBefore(d.lastSeen)) {
                // 别的测点带着扫一遍、这个测点手上还是停机前的旧读数：不看它的值，只看矿离没离线、是不是太久没读数了（第十五轮 #17）
                if (mineOffline) close(d, d.lastSeen, "MINE_OFFLINE");
                else if (d.gas == null && d.lastSeen.isBefore(now.minusMinutes(rules.onlineWindowMinutes()))) close(d, d.lastSeen, "COLLECT_GAP");
                return;
            }
        }
        int st = s.status();
        boolean stale = t.isBefore(now.minusMinutes(rules.onlineWindowMinutes()));
        // 断线看状态位和矿上的报警记录，不看实时表的报警状态（WARN_STATUS 会卡在断线上，断线早结束了还挡着判；真断着的话报警记录里有，第十五轮 #9）
        boolean notReal = (st & Codes.ST_NOT_REAL) != 0 || ycbjFault || stale;
        Double v = s.value();
        boolean hi = analog && v != null && positive(s.alarmMax()) && v >= s.alarmMax();
        boolean lo = analog && v != null && lowEnabled(s) && v <= s.alarmMin();
        int bits = st & (Codes.ST_OVER | Codes.ST_CUTOFF);
        boolean calibrating = (st & Codes.ST_CALIBRATE) != 0 && !stuck(s, cal, hi || lo || bits != 0);
        if (bits == 0 || calibrating || notReal) statusRun.remove(s.code());
        else statusRun.putIfAbsent(s.code(), t);

        if (mineOffline) {
            statusRun.remove(s.code()); // 恢复以后从新读数重新数（不然开始时间、编号和离线前那条一样，第十五轮 #7）
            if (live) close(d, d.lastSeen, "MINE_OFFLINE");
            return;
        }
        if (notReal) {
            // 甲烷、CO 照挂（读数不更新、峰值留着断线前的）；别的就此结束
            if (live && d.gas == null) close(d, d.lastSeen, stale ? "COLLECT_GAP" : "SENSOR_FAULT");
            return;
        }
        if (calibrating) {
            if (live) close(d, t, "ENTERED_CALIBRATION");
            return;
        }
        // 对上的矿上那条已经结束了，读数还超着：原来那条跟着矿上的收尾，下面另开一条接着报（和"矿上先报的、结束后读数还超"一样）。
        // 不这样的话对上了的不再显示、矿上那条又结束了，读数超多久页面上都没有（3.10e 查出来的，3.5 起就有）
        // 只靠状态位判的、对上的是馈电异常，读数后来真超了：馈电异常顶不了超限，也这样另开（12-12）
        if (live && d.ycbj.matched() && (d.dir == Dir.HIGH ? hi : d.dir == Dir.LOW ? lo : bits != 0)
                && !coveredByYcbj(s.mine(), t, ycbj, now, d.byValue() || hi || lo)) {
            LocalDateTime end = d.lastSeen;
            for (AlarmEvent e : ycbj) if (e.ended() && e.key().equals(d.matchedKey)) end = e.until(now);
            close(d, end, "YCBJ_ENDED");
            closedFrame.remove(s.code()); // 就是要拿这条读数另开
            live = false;
            if (bits != 0) statusRun.put(s.code(), t); // 只靠状态位的从这时候重新数，另开那条的开始（和编号）不能和原来那条一样
        }
        if (live) {
            switch (d.dir) {
                case HIGH -> {
                    if (!positive(s.alarmMax())) close(d, t, "RULE_CHANGED");
                    else if (v != null && v < highLine(s)) close(d, t, "VALUE_RECOVERED");
                    else touch(d, s); // 超着，或在报警值和解除值之间：还算报着
                }
                case LOW -> {
                    if (!lowEnabled(s)) close(d, t, "RULE_CHANGED");
                    else if (v != null && v > lowLine(s)) close(d, t, "VALUE_RECOVERED");
                    else touch(d, s);
                }
                case STATUS -> {
                    if (bits == 0) close(d, t, "VALUE_RECOVERED");
                    else touch(d, s);
                }
                case PAIR -> {}
            }
            return;
        }
        Dir dir = hi ? Dir.HIGH : lo ? Dir.LOW : bits != 0 ? Dir.STATUS : null;
        if (dir == null || coveredByYcbj(s.mine(), t, ycbj, now, dir != Dir.STATUS) || calTail) return;
        if (t.equals(closedFrame.get(s.code()))) return; // 矿离线、断线恢复了，可还是收尾前那条读数：等新的来
        LocalDateTime start = t;
        if (dir == Dir.STATUS) {
            // 只靠状态位：连着两次读数都带着；矿上的或平台的报警刚结束 6 分钟内的不算（状态位比报警多挂几分钟）
            LocalDateTime run = statusRun.get(s.code());
            if (run == null || !t.isAfter(run) || ycbjEndedWithin(t, ycbj, p.statusTrail())) return;
            if (d != null && d.dir != Dir.STATUS && !d.end.isBefore(t.minus(p.statusTrail()))) return;
            start = run;
        }
        // 读数恢复后 3 分钟内又越限：接着原来那条（中间标校、断线过的另开一条）。方向不同的不能接（原来那条按原来的方向看是正常的，
        // 下一轮又收掉，来回开关）；已经对上矿上记录的也不能接（那条不显示，接上去这次就看不到了）——第十五轮 #1、#3
        if (d != null && d.dir == dir && d.unmatched() && "VALUE_RECOVERED".equals(d.closeReason) && !t.isAfter(d.end.plus(p.mergeGap()))) {
            resume(d, s);
            return;
        }
        if (d != null && (d.dirty || d.ycbj == Ycbj.PENDING)) settling.add(d); // 还没写进本地库、还在等矿上记录的留着
        Derived n = create(now, s, dir, start, bits);
        Set<String> ended = new HashSet<>();
        for (AlarmEvent e : ycbj) if (e.ended()) ended.add(e.key());
        n.knownEnded = ended;
        closedFrame.remove(s.code());
        open.put(s.code(), n);
    }

    private static double highLine(Sensor s) {
        Double dis = s.disAlarmMax();
        return dis != null && dis > 0 && dis < s.alarmMax() ? dis : s.alarmMax();
    }

    private static double lowLine(Sensor s) {
        Double dis = s.disAlarmMin();
        return dis != null && dis > s.alarmMin() ? dis : s.alarmMin();
    }

    /** 开关量里按单个测点看状态位的：局扇、主扇、风门除外 */
    private boolean switchJudged(Sensor s) {
        if (!s.type().startsWith("1") || PAIR_TYPES.contains(s.type())) return false;
        SensorKind k = rules.kindOf(s.mine(), s.type(), s.address());
        return k != SensorKind.FAN_LOCAL && k != SensorKind.FAN_MAIN;
    }

    private boolean lowEnabled(Sensor s) {
        return lowEnabled(rules, s);
    }

    /** 下限报警：这几类、ALARM_MIN &gt; 0、比上限小；甲烷、CO 不看下限（零漂、断线都是 0） */
    static boolean lowEnabled(SensorRules rules, Sensor s) {
        if (s.type() == null || !LOW_TYPES.contains(s.type()) || !positive(s.alarmMin())) return false;
        if (rules.isGasType(s.mine(), s.type())) return false;
        return !positive(s.alarmMax()) || s.alarmMin() < s.alarmMax();
    }

    /** 标校位挂太久（不再信它）。只在这一轮可能要报的时候才算（看不出起点时要查日表）。 */
    private boolean stuck(Sensor s, CalibrationClock cal, boolean wouldAlarm) {
        if (!wouldAlarm || cal == null) return false;
        LocalDateTime since = cal.since(s);
        return since != null && !s.valueTime().isBefore(since.plus(p.calibrateStuck()));
    }

    /** 矿上已经报着，或者刚结束、这条读数还是结束前的（读数时间 ≤ 结束 + 90 秒；哈密能源 4 分钟，见 {@link DetectProperties#mineEndSlack}）：不另开。byValue：这次是读数超了（馈电异常不算） */
    private boolean coveredByYcbj(String mine, LocalDateTime t, List<AlarmEvent> ycbj, LocalDateTime now, boolean byValue) {
        for (AlarmEvent e : ycbj) // 没结束的就是正报着（不拿 now 去比：矿的钟可能比库快）
            if (e.standsFor(byValue) && !e.start().isAfter(t.plus(p.matchSlack())) && (!e.ended() || !e.until(now).isBefore(t.minus(p.endSlack(mine))))) return true;
        return false;
    }

    private static boolean ycbjEndedWithin(LocalDateTime t, List<AlarmEvent> ycbj, Duration d) {
        for (AlarmEvent e : ycbj)
            if (e.ended() && e.end() != null && !e.end().isAfter(t) && !e.end().isBefore(t.minus(d))) return true;
        return false;
    }

    private Derived create(LocalDateTime now, Sensor s, Dir dir, LocalDateTime start, int bits) {
        String type = dir == Dir.STATUS && (bits & Codes.ST_CUTOFF) != 0 ? Codes.T_CUTOFF : Codes.T_OVER;
        Derived d = new Derived("RT|" + s.code() + "|" + dir + "|" + DbTime.fmt(start), db, s.mine(), s.code(), s.type(), type, dir,
                rules.envGas(s.mine(), s.type(), s.address()), start, now);
        d.address = s.address();
        d.unit = s.unit();
        if (dir == Dir.HIGH) {
            d.threshold = s.alarmMax();
            d.disThreshold = s.disAlarmMax();
        } else if (dir == Dir.LOW) {
            d.threshold = s.alarmMin();
            d.disThreshold = s.disAlarmMin();
        }
        d.lastSeen = s.valueTime();
        d.lastValue = s.value();
        d.peak = s.value();
        d.peakTime = s.valueTime();
        d.backfilled = replaying;
        return d;
    }

    private void resume(Derived d, Sensor s) {
        d.active = true;
        d.end = null;
        d.closeReason = null;
        d.repeat++;
        d.dirty = true;
        touch(d, s);
    }

    /** 又看到一条读数：峰值（超上限取大、低于下限取小）变了就要写库 */
    private void touch(Derived d, Sensor s) {
        if (!s.valueTime().isAfter(d.lastSeen)) return;
        d.lastSeen = s.valueTime();
        d.lastValue = s.value();
        Double v = s.value();
        if (v != null && (d.peak == null || (d.dir == Dir.LOW ? v < d.peak : v > d.peak))) {
            d.peak = v;
            d.peakTime = s.valueTime();
            d.dirty = true;
        }
    }

    private void close(Derived d, LocalDateTime end, String reason) {
        if (!"VALUE_RECOVERED".equals(reason)) closedFrame.put(d.sensor, d.lastSeen);
        d.active = false;
        d.end = end.isBefore(d.start) ? d.start : end;
        d.closeReason = reason;
        d.dirty = true;
    }

    /** 和矿上的报警对：同一测点、报警档（读数超限判的不拿馈电异常来对）、时间前后放宽 2 分钟有重叠 */
    private void match(Derived d, LocalDateTime now, List<AlarmEvent> ycbj) {
        if (d.ycbj.matched()) return;
        LocalDateTime from = d.start.minus(p.matchSlack()), to = d.until(now).plus(p.matchSlack());
        for (AlarmEvent e : ycbj) {
            if (!e.standsFor(d.byValue()) || e.start().isAfter(to) || e.until(now).isBefore(from) || d.knownEnded.contains(e.key())) continue;
            if (endedBefore(d, e, now)) continue;
            d.ycbj = d.ycbj == Ycbj.UNREPORTED && !d.active ? Ycbj.LATE_MERGED : Ycbj.MERGED;
            d.matchedKey = e.key();
            d.matchedAt = now;
            d.dirty = true;
            return;
        }
        LocalDateTime seen = replaying || alarmsAsOf == null || alarmsAsOf.isAfter(now) ? now : alarmsAsOf;
        if (d.ycbj == Ycbj.PENDING && !seen.isBefore(d.detectedAt.plus(p.ycbjGrace()))) {
            d.ycbj = Ycbj.UNREPORTED;
            d.dirty = true;
        }
    }

    /**
     * 矿上这条在平台那条开始以前就结束了、隔得超过"旧读数"的时限：是"矿上结束后读数还超才另开"的那种，不能拿它来对
     * （重启后 knownEnded 没了、30 分钟对账时都靠它认；第十五轮 #10）。
     */
    boolean endedBefore(Derived d, AlarmEvent e, LocalDateTime now) {
        return e.ended() && e.until(now).isBefore(d.start.minus(p.endSlack(d.mine)));
    }

    static boolean positive(Double v) {
        return v != null && v > 0;
    }

}
