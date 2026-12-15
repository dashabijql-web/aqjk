package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 局扇 / 主扇主备成对分组与单台切换静默研判（2026-12-15 经 11 矿逐一核对确认）。
 *
 * <p>分组采用双保险：
 * <ol>
 * <li>优先使用矿端 {@code SENSOR_INFO.RELATE} 中 {@code Z-<测点编码>} 主备关联图（夏阔坦 1001、森泰 1001、红山能源 1010 已填）；</li>
 * <li>其余按同矿、同风机类型（局部通风机 {@link SensorKind#FAN_LOCAL} 含 1001 及天山俄矿/新安的局扇类 1004；
 *     主通风机 {@link SensorKind#FAN_MAIN} 为 1010）剥离“主/备/工作/备用/副/1#/2#/一级/二级/前机/后机/一路/二路”等词后的安装位置归组；</li>
 * <li>虚拟汇总点（编码第 21 位起形如 {@code D00xxx} 或名称含“关联”，如夏阔坦 4 个局扇汇总点、红山能源主扇关联点、森泰 4 个 {@code D00xxx} 点）
 *     挂载到对应真实风机组作为 {@code summaryMembers}：不参与“全部真实成员为 0”的阻断（防汇总点卡 1 掩盖真实同停），
 *     但它们自身在主备切换 2～3 秒瞬间产生的 001 报警纳入同组防抖/去重；</li>
 * <li>百贯沟带 {@code （测试）} 的重复主扇测点挂载到 {@code testMembers}：不参与真实同停阻断，防止测试点卡 1 掩盖真实全停；</li>
 * <li>未成对的单台风机（{@code realMembers.size() < 2}）不做静默，保守保留矿上原报警。</li>
 * </ol>
 */
public final class FanGroups {

    private static final Pattern Z_LINK = Pattern.compile("Z-([A-Za-z0-9]+)");
    private static final Pattern SUMMARY_SUFFIX = Pattern.compile("^D\\d{4,}$");
    private static final Pattern P_TEST = Pattern.compile("[（(]测试[)）]");
    private static final Pattern P_LONG_FAN = Pattern.compile("(?:局部通风机|主要通风机|主通风机|局部风机|副局部通风机|主局部通风机)");
    private static final Pattern P_SHORT_FAN = Pattern.compile("[-—\\s]*(?:局通|局扇|局部|主扇|备扇|主通|主风机|备风机|副风机|风机(?!房)|主机|备机|主一|主二|备一|备二)");
    private static final Pattern P_ROLE_WORDS = Pattern.compile("(?:工作(?!面)|备用|前机|后机|开停|电机|关联)");
    private static final Pattern P_STAGE_NUM = Pattern.compile("(?:[一二三四1-4]级|[一二三四1-4]路|[一二三四1-4]号|[1-4]#)");
    private static final Pattern P_EDGE_ROLE = Pattern.compile("(?:^[主副备]|[主副备]$)");
    private static final Pattern P_TAIL_DIGIT = Pattern.compile("[-—\\s]*[1-4]+$");
    private static final Pattern P_TAIL_FAN = Pattern.compile("(?:风机(?!房)|主扇|备扇|主|副|备)$");
    private static final Pattern P_TAIL_SEP = Pattern.compile("[-—\\s]+$");
    private static final Pattern P_MATCH_NOISE = Pattern.compile("(?:掘进工作面|掘进面|工作面|掘面)");

    private static final Set<String> FAULT_TYPES = Set.of(Codes.T_BREAK, Codes.T_STATION_POWER, Codes.T_STATION_DOWN);
    private static final Duration CUTOFF_LINK_WINDOW = SnapshotBuilder.SAME_INCIDENT;

    private FanGroups() {}

    /** 一组主备风机（同矿、同掘进面/风井）。 */
    public record FanGroup(
            String groupId,
            String mine,
            SensorKind kind,
            String locationKey,
            String displayName,
            List<Sensor> realMembers,
            List<Sensor> summaryMembers,
            List<Sensor> testMembers) {

        public boolean isPaired() {
            return realMembers.size() >= 2;
        }

        /** 代表测点（用于落盘 sensor_code 及前端点击“查曲线”直达真实风机曲线）：优先主扇/工作/1#/一级。 */
        public Sensor primaryMember() {
            return realMembers.stream()
                    .min(Comparator.comparingInt(FanGroups::primaryRank).thenComparing(Sensor::code))
                    .orElseThrow();
        }

        /** 所有关联成员（真实 + 汇总 + 测试）。 */
        public List<Sensor> allMembers() {
            List<Sensor> out = new ArrayList<>(realMembers.size() + summaryMembers.size() + testMembers.size());
            out.addAll(realMembers);
            out.addAll(summaryMembers);
            out.addAll(testMembers);
            return out;
        }

        /** 真实成员测点编码 JSON 数组（存入 derived_alarm.member_codes）。 */
        public String memberCodesJson() {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < realMembers.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(escapeJson(realMembers.get(i).code())).append('"');
            }
            return sb.append(']').toString();
        }
    }

    /** 一次按实时测点集合构建好的风机分组索引。 */
    public static final class Index {
        private final List<FanGroup> allGroups;
        private final List<FanGroup> pairedGroups;
        private final Map<String, FanGroup> pairedBySensor;
        private final Map<String, FanGroup> pairedById;
        private final Set<String> summaryCodes;
        private final Set<String> testCodes;

        Index(List<FanGroup> allGroups, Set<String> summaryCodes, Set<String> testCodes) {
            this.allGroups = List.copyOf(allGroups);
            List<FanGroup> paired = new ArrayList<>();
            Map<String, FanGroup> bySensor = new HashMap<>();
            Map<String, FanGroup> byId = new HashMap<>();
            for (FanGroup g : allGroups) {
                if (!g.isPaired()) continue;
                paired.add(g);
                byId.put(g.groupId(), g);
                for (Sensor s : g.allMembers()) bySensor.put(s.code(), g);
            }
            this.pairedGroups = List.copyOf(paired);
            this.pairedBySensor = Map.copyOf(bySensor);
            this.pairedById = Map.copyOf(byId);
            this.summaryCodes = Set.copyOf(summaryCodes);
            this.testCodes = Set.copyOf(testCodes);
        }

        public List<FanGroup> allGroups() { return allGroups; }
        public List<FanGroup> pairedGroups() { return pairedGroups; }
        public FanGroup groupOfSensor(String sensorCode) { return sensorCode == null ? null : pairedBySensor.get(sensorCode); }
        public FanGroup groupById(String groupId) { return groupId == null ? null : pairedById.get(groupId); }
        public boolean isSummary(String sensorCode) { return sensorCode != null && summaryCodes.contains(sensorCode); }
        public boolean isTest(String sensorCode) { return sensorCode != null && testCodes.contains(sensorCode); }
    }

    /** 过滤后的正式事件与被静默的单机切换/并组事件（后者保留给报警中心原始口径与单机长停异常线索）。 */
    public record SuppressionResult(List<AlarmEvent> formal, List<AlarmEvent> suppressed) {}

    /** 构建全量风机分组索引（纯内存、无 I/O）。 */
    public static Index build(Collection<Sensor> sensors, SensorRules rules) {
        if (sensors == null || sensors.isEmpty()) return new Index(List.of(), Set.of(), Set.of());
        Map<String, List<Sensor>> byMine = new LinkedHashMap<>();
        Map<String, SensorKind> kindByCode = new HashMap<>();
        Set<String> summaryCodes = new HashSet<>();
        Set<String> testCodes = new HashSet<>();

        List<Sensor> sorted = new ArrayList<>(sensors);
        sorted.sort(Comparator.comparing(Sensor::mine).thenComparing(Sensor::code));

        for (Sensor s : sorted) {
            if (s.mine() == null || s.code() == null) continue;
            SensorKind k = rules.kindOf(s.mine(), s.type(), s.address());
            if (k != SensorKind.FAN_LOCAL && k != SensorKind.FAN_MAIN) continue;
            kindByCode.put(s.code(), k);
            byMine.computeIfAbsent(s.mine(), x -> new ArrayList<>()).add(s);
        }

        List<FanGroup> allGroups = new ArrayList<>();
        for (Map.Entry<String, List<Sensor>> entry : byMine.entrySet()) {
            String mine = entry.getKey();
            List<Sensor> items = entry.getValue();
            List<Sensor> reals = new ArrayList<>();
            List<Sensor> sums = new ArrayList<>();
            List<Sensor> tests = new ArrayList<>();

            for (Sensor s : items) {
                if (isSummarySensor(s)) {
                    sums.add(s);
                    summaryCodes.add(s.code());
                } else if (isTestSensor(s)) {
                    tests.add(s);
                    testCodes.add(s.code());
                } else {
                    reals.add(s);
                }
            }
            if (reals.isEmpty()) continue;

            Map<String, Sensor> realByCode = new HashMap<>();
            Map<String, String> parent = new HashMap<>();
            for (Sensor s : reals) {
                realByCode.put(s.code(), s);
                parent.put(s.code(), s.code());
            }

            // 1) RELATE Z- 显式主备关联优先归组
            Set<String> hasZ = new HashSet<>();
            for (Sensor s : reals) {
                if (s.relate() == null || s.relate().isBlank()) continue;
                SensorKind myKind = kindByCode.get(s.code());
                Matcher m = Z_LINK.matcher(s.relate());
                while (m.find()) {
                    String target = m.group(1);
                    Sensor other = realByCode.get(target);
                    if (other != null && !target.equals(s.code()) && kindByCode.get(target) == myKind) {
                        union(parent, s.code(), target);
                        hasZ.add(s.code());
                        hasZ.add(target);
                    }
                }
            }

            // 2) 未填 Z- 关联的按 (类型, 归一化安装位置) 归组
            Map<String, List<String>> locBuckets = new LinkedHashMap<>();
            for (Sensor s : reals) {
                if (hasZ.contains(s.code())) continue;
                SensorKind k = kindByCode.get(s.code());
                String loc = normalizeLocation(s.address(), k);
                String bk = k.name() + "|" + loc;
                locBuckets.computeIfAbsent(bk, x -> new ArrayList<>()).add(s.code());
            }
            for (List<String> codes : locBuckets.values()) {
                for (int i = 1; i < codes.size(); i++) union(parent, codes.get(0), codes.get(i));
            }

            // 3) 收集连通分量
            Map<String, List<Sensor>> comps = new LinkedHashMap<>();
            for (Sensor s : reals) {
                String root = find(parent, s.code());
                comps.computeIfAbsent(root, x -> new ArrayList<>()).add(s);
            }

            record MutableGroup(String mine, SensorKind kind, String loc, String disp, List<Sensor> real,
                    List<Sensor> sum, List<Sensor> test) {}
            List<MutableGroup> mGroups = new ArrayList<>();
            for (List<Sensor> members : comps.values()) {
                members.sort(Comparator.comparing(Sensor::code));
                SensorKind k = kindByCode.get(members.get(0).code());
                String loc = normalizeLocation(members.get(0).address(), k);
                mGroups.add(new MutableGroup(mine, k, loc, displayName(loc, k), members, new ArrayList<>(), new ArrayList<>()));
            }

            // 4) 挂载测试重复点（如百贯沟主通风机（测试））
            for (Sensor t : tests) {
                SensorKind k = kindByCode.get(t.code());
                String loc = normalizeLocation(t.address(), k);
                for (MutableGroup g : mGroups) {
                    if (g.kind == k && g.loc.equals(loc)) {
                        g.test.add(t);
                        break;
                    }
                }
            }

            // 5) 挂载虚拟汇总点（如夏阔坦 4 局扇汇总、红山主扇关联、森泰 4 个 D00xxx 汇总点）
            for (Sensor sm : sums) {
                SensorKind k = kindByCode.get(sm.code());
                String sloc = normalizeForMatch(normalizeLocation(sm.address(), k));
                MutableGroup hit = null;
                for (MutableGroup g : mGroups) {
                    if (normalizeForMatch(g.loc).equals(sloc)) {
                        hit = g;
                        break;
                    }
                }
                if (hit == null && !sloc.isEmpty()) {
                    for (MutableGroup g : mGroups) {
                        String gloc = normalizeForMatch(g.loc);
                        if (!gloc.isEmpty() && (gloc.startsWith(sloc) || sloc.startsWith(gloc))) {
                            hit = g;
                            break;
                        }
                    }
                }
                if (hit == null) {
                    List<MutableGroup> sameKind = mGroups.stream().filter(g -> g.kind == k).toList();
                    if (sameKind.size() == 1) hit = sameKind.get(0);
                }
                if (hit != null) hit.sum.add(sm);
            }

            // 6) 生成确定性不可变 FanGroup（若同矿同位置键极少数撞名，补首成员短后缀防碰撞）
            Set<String> usedIds = new HashSet<>();
            for (MutableGroup g : mGroups) {
                String tag = g.kind == SensorKind.FAN_MAIN ? "MAIN" : "LOCAL";
                String gid = mine + "|" + tag + "|" + g.loc;
                if (!usedIds.add(gid)) {
                    gid = gid + "#" + g.real.get(0).code();
                    usedIds.add(gid);
                }
                g.sum.sort(Comparator.comparing(Sensor::code));
                g.test.sort(Comparator.comparing(Sensor::code));
                allGroups.add(new FanGroup(gid, g.mine, g.kind, g.loc, g.disp,
                        List.copyOf(g.real), List.copyOf(g.sum), List.copyOf(g.test)));
            }
        }
        allGroups.sort(Comparator.comparing(FanGroup::groupId));
        return new Index(allGroups, summaryCodes, testCodes);
    }

    /**
     * 过滤掉属于成对风机且满足静默条件的矿端 001（单机切换 / 已归并到同停），严守两条兜底红线：
     * <ol>
     * <li>伴生 002 断电（同测点 ±10 分钟内存在 002）：永不静默；</li>
     * <li>实时进行中且无任何真实备机可靠运行（1）、也不处于 15 秒防抖窗或已触发同停，或历史时段内同组真实成员存在 004/005/006 故障：永不静默。</li>
     * </ol>
     */
    public static SuppressionResult filterEvents(
            List<AlarmEvent> events,
            Index index,
            Map<String, Sensor> sensorByCode,
            Set<String> liveMineKeys,
            Set<String> pendingGraceGroupIds,
            Set<String> offlineMines,
            LocalDateTime now,
            SensorRules rules) {
        if (events == null || events.isEmpty() || index == null || index.pairedGroups().isEmpty()) {
            return new SuppressionResult(events == null ? List.of() : events, List.of());
        }
        Set<String> pending = pendingGraceGroupIds == null ? Set.of() : pendingGraceGroupIds;
        Set<String> offline = offlineMines == null ? Set.of() : offlineMines;
        Map<String, Sensor> byCode = sensorByCode == null ? Map.of() : sensorByCode;

        // 预建索引：同测点 002 断电、各组活跃 PAIR_* 同停、各组真实成员故障（004/005/006）
        Map<String, List<AlarmEvent>> cutoffsBySensor = new HashMap<>();
        Map<String, List<AlarmEvent>> pairByGroup = new HashMap<>();
        Map<String, List<AlarmEvent>> faultsByGroup = new HashMap<>();
        Set<String> liveFaultSensors = new HashSet<>();

        for (AlarmEvent e : events) {
            if (e.isPairFan()) {
                String gid = groupIdOf(e);
                if (gid != null) pairByGroup.computeIfAbsent(gid, k -> new ArrayList<>(1)).add(e);
                continue;
            }
            if (!e.fromMine()) continue;
            if (Codes.T_CUTOFF.equals(e.type())) {
                cutoffsBySensor.computeIfAbsent(e.sensor(), k -> new ArrayList<>(1)).add(e);
            } else if (e.type() != null && FAULT_TYPES.contains(e.type())) {
                boolean liveFault = isLiveMineEvent(e, liveMineKeys);
                if (liveFault) liveFaultSensors.add(e.sensor());
                FanGroup g = index.groupOfSensor(e.sensor());
                if (g != null && !index.isSummary(e.sensor()) && !index.isTest(e.sensor())) {
                    // 未闭合的老孤儿故障按开始时刻封口，防止数月前的坏行永久阻断正常切换静默
                    AlarmEvent norm = (!e.ended() && !liveFault && e.start().isBefore(now.minus(SnapshotBuilder.ORPHAN_GRACE)))
                            ? e.endedAtStart() : e;
                    faultsByGroup.computeIfAbsent(g.groupId(), k -> new ArrayList<>(1)).add(norm);
                }
            }
        }

        // 预计算每组此刻是否有真实成员可靠运行（1）
        Map<String, Boolean> anyRunningNow = new HashMap<>();
        for (FanGroup g : index.pairedGroups()) {
            boolean run = false;
            if (!offline.contains(g.mine())) {
                for (Sensor m : g.realMembers()) {
                    Sensor cur = byCode.getOrDefault(m.code(), m);
                    if (isReliablyRunning(cur, now, rules, liveFaultSensors)) {
                        run = true;
                        break;
                    }
                }
            }
            anyRunningNow.put(g.groupId(), run);
        }

        List<AlarmEvent> formal = new ArrayList<>(events.size());
        List<AlarmEvent> suppressed = new ArrayList<>();

        for (AlarmEvent e : events) {
            if (!e.fromMine() || !Codes.T_OVER.equals(e.type())) {
                formal.add(e);
                continue;
            }
            FanGroup g = index.groupOfSensor(e.sensor());
            if (g == null) {
                formal.add(e);
                continue;
            }
            // 红线 1：同测点存在伴生 002 断电 -> 永不静默
            if (hasCompanionCutoff(e, cutoffsBySensor.get(e.sensor()), now, liveMineKeys)) {
                formal.add(e);
                continue;
            }

            boolean live = isLiveMineEvent(e, liveMineKeys);
            if (live) {
                if (offline.contains(g.mine())) {
                    formal.add(e);
                    continue;
                }
                boolean activePair = hasActivePair(pairByGroup.get(g.groupId()));
                boolean inGrace = pending.contains(g.groupId());
                boolean siblingRunning = Boolean.TRUE.equals(anyRunningNow.get(g.groupId()));
                if (activePair || inGrace || siblingRunning) {
                    suppressed.add(e);
                } else {
                    // 红线 2：既未触发同停、也不在防抖窗，且无真实备机确认运行（备机断线/故障/未知）-> 保守保留正式报警
                    formal.add(e);
                }
            } else {
                // 历史已结束（或非进行中）事件：若同组存在覆盖该时段的同停事件则去重；否则仅在无同组备机故障时按正常切换静默
                boolean coveredByPair = hasOverlappingPair(e, pairByGroup.get(g.groupId()), now);
                if (coveredByPair) {
                    suppressed.add(e);
                } else if (hasSiblingFaultOverlap(e, faultsByGroup.get(g.groupId()), now)) {
                    formal.add(e);
                } else {
                    suppressed.add(e);
                }
            }
        }
        return new SuppressionResult(formal, suppressed);
    }

    /** 判断一个真实风机测点此刻是否可靠在线且处于运行态（"1"）。 */
    public static boolean isReliablyRunning(Sensor s, LocalDateTime now, SensorRules rules, Set<String> liveFaultSensors) {
        return isReliable(s, now, rules, liveFaultSensors) && "1".equals(trim(s.other()));
    }

    /** 判断一个真实风机测点此刻是否可靠在线且处于停机态（"0"）。 */
    public static boolean isReliablyStopped(Sensor s, LocalDateTime now, SensorRules rules, Set<String> liveFaultSensors) {
        return isReliable(s, now, rules, liveFaultSensors) && "0".equals(trim(s.other()));
    }

    /** 测点读数可靠：近 onlineWindowMinutes 有实时值、状态位无故障/暂停/不巡检/标校、不在矿端进行中故障列表里。 */
    public static boolean isReliable(Sensor s, LocalDateTime now, SensorRules rules, Set<String> liveFaultSensors) {
        if (s == null || s.valueTime() == null) return false;
        if (s.valueTime().isBefore(now.minusMinutes(rules.onlineWindowMinutes()))) return false;
        if ((s.status() & (Codes.ST_NOT_REAL | Codes.ST_CALIBRATE)) != 0) return false;
        if (s.warn() != null && FAULT_TYPES.contains(s.warn())) return false;
        return liveFaultSensors == null || !liveFaultSensors.contains(s.code());
    }

    /** 从平台同停报警事件的 key（PAIR|<groupId>|<19位开始时间>）提取 groupId。 */
    public static String groupIdOf(AlarmEvent e) {
        if (e == null || !e.isPairFan() || e.key() == null) return null;
        String k = e.key();
        if (!k.startsWith("PAIR|") || k.length() <= 25) return null;
        return k.substring(5, k.length() - 20);
    }

    static boolean isSummarySensor(Sensor s) {
        String code = s.code();
        if (code != null && code.length() > 20 && SUMMARY_SUFFIX.matcher(code.substring(20)).matches()) return true;
        return s.address() != null && s.address().contains("关联");
    }

    static boolean isTestSensor(Sensor s) {
        return s.address() != null && P_TEST.matcher(s.address()).find();
    }

    static String normalizeLocation(String address, SensorKind kind) {
        String s = address == null ? "" : address.trim();
        s = P_TEST.matcher(s).replaceAll("");
        s = P_LONG_FAN.matcher(s).replaceAll("");
        s = P_SHORT_FAN.matcher(s).replaceAll("");
        s = P_ROLE_WORDS.matcher(s).replaceAll("");
        s = P_STAGE_NUM.matcher(s).replaceAll("");
        s = P_EDGE_ROLE.matcher(s).replaceAll("");
        s = P_TAIL_DIGIT.matcher(s).replaceAll("");
        s = P_TAIL_FAN.matcher(s).replaceAll("");
        s = P_TAIL_SEP.matcher(s).replaceAll("").trim();
        if (s.isEmpty()) return kind == SensorKind.FAN_MAIN ? "主通风机" : "局部通风机";
        return s;
    }

    static String displayName(String loc, SensorKind kind) {
        if (kind == SensorKind.FAN_MAIN && !loc.contains("主通风机") && !loc.contains("主扇")) {
            return loc + "主通风机";
        }
        return loc;
    }

    private static String normalizeForMatch(String loc) {
        return loc == null ? "" : P_MATCH_NOISE.matcher(loc).replaceAll("").trim();
    }

    private static int primaryRank(Sensor s) {
        String a = s.address() == null ? "" : s.address();
        int r = 50;
        if (a.contains("主") || a.contains("工作") || a.contains("1#") || a.contains("1号") || a.contains("一号")) r -= 20;
        if (a.contains("备") || a.contains("副") || a.contains("2#") || a.contains("2号") || a.contains("二号")) r += 20;
        if (a.contains("一级") || a.contains("前机") || a.contains("一路") || a.endsWith("1") || a.endsWith("一")) r -= 5;
        return r;
    }

    private static boolean isLiveMineEvent(AlarmEvent e, Set<String> liveMineKeys) {
        if (e.ended()) return false;
        return liveMineKeys == null || liveMineKeys.contains(e.key());
    }

    private static boolean hasCompanionCutoff(AlarmEvent e, List<AlarmEvent> cutoffs, LocalDateTime now, Set<String> liveMineKeys) {
        if (cutoffs == null || cutoffs.isEmpty()) return false;
        LocalDateTime eEnd = e.ended() ? e.until(now) : (isLiveMineEvent(e, liveMineKeys) ? now : e.start());
        LocalDateTime from = e.start().minus(CUTOFF_LINK_WINDOW);
        LocalDateTime to = eEnd.plus(CUTOFF_LINK_WINDOW);
        for (AlarmEvent c : cutoffs) {
            LocalDateTime cEnd = c.ended() ? c.until(now) : (isLiveMineEvent(c, liveMineKeys) ? now : c.start());
            if (!c.start().isAfter(to) && !cEnd.isBefore(from)) return true;
        }
        return false;
    }

    private static boolean hasActivePair(List<AlarmEvent> pairs) {
        if (pairs == null || pairs.isEmpty()) return false;
        for (AlarmEvent p : pairs) if (!p.ended()) return true;
        return false;
    }

    private static boolean hasOverlappingPair(AlarmEvent e, List<AlarmEvent> pairs, LocalDateTime now) {
        if (pairs == null || pairs.isEmpty()) return false;
        LocalDateTime eEnd = e.ended() ? e.until(now) : e.start();
        LocalDateTime from = e.start().minusSeconds(60);
        LocalDateTime to = eEnd.plusSeconds(60);
        for (AlarmEvent p : pairs) {
            if (!p.start().isAfter(to) && !p.until(now).isBefore(from)) return true;
        }
        return false;
    }

    private static boolean hasSiblingFaultOverlap(AlarmEvent e, List<AlarmEvent> faults, LocalDateTime now) {
        if (faults == null || faults.isEmpty()) return false;
        LocalDateTime eEnd = e.ended() ? e.until(now) : e.start();
        for (AlarmEvent f : faults) {
            if (e.sensor().equals(f.sensor())) continue;
            if (!f.start().isAfter(eEnd) && !f.until(now).isBefore(e.start())) return true;
        }
        return false;
    }

    private static String find(Map<String, String> parent, String x) {
        String r = x;
        while (!r.equals(parent.get(r))) r = parent.get(r);
        String c = x;
        while (!c.equals(r)) {
            String next = parent.get(c);
            parent.put(c, r);
            c = next;
        }
        return r;
    }

    private static void union(Map<String, String> parent, String a, String b) {
        String ra = find(parent, a), rb = find(parent, b);
        if (!ra.equals(rb)) parent.put(rb, ra);
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
