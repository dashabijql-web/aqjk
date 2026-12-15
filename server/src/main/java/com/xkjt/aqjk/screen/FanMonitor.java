package com.xkjt.aqjk.screen;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 主备风机同停观察器。只消费实时快照，不向 Oracle 写入；正式事件只落本机 SQLite。
 * 规则刻意和普通单点报警分开：必须所有真实成员可靠在线、全为 0，且跨两帧至少 15 秒才触发。
 */
final class FanMonitor {

    enum Kind { LOCAL, MAIN }

    record Member(String code, String address, String type, String relate, String status, Double value, LocalDateTime time,
            boolean reliable, boolean on, boolean auxiliary) {}

    record Group(String id, String db, String mine, Kind kind, String address, List<Member> members, boolean allStopped,
            boolean waiting, boolean derivedActive, LocalDateTime start, LocalDateTime end,
            boolean singleStopped, LocalDateTime singleStart) {}

    private record Observation(String id, String db, String mine, Kind kind, String address, List<String> members,
            LocalDateTime first, LocalDateTime firstFrame, LocalDateTime lastFrame, boolean active) {}

    private final String db;
    private final LocalDb local;
    private final String ruleVersion;
    private final Map<String, Observation> observations = new HashMap<>();
    private final Map<String, LocalDateTime> activeStarts = new HashMap<>();
    private final Map<String, LocalDateTime> singleStarts = new HashMap<>();
    private List<Group> latest = List.of();

    FanMonitor(String db, LocalDb local, String ruleVersion) {
        this.db = db;
        this.local = local;
        this.ruleVersion = ruleVersion;
        // 进程重启后接回本机库里仍在进行的同停记录，避免重启瞬间再次从 0 秒观察。
        local.jdbc().query("SELECT group_id,start_time FROM derived_alarm WHERE db_key=? AND state='ACTIVE' AND source_kind IN ('PAIR_LOCAL_FAN','PAIR_MAIN_FAN')",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> activeStarts.put(rs.getString(1), LocalDateTime.parse(rs.getString(2), DbTime.FMT)), db);
        local.jdbc().query("SELECT group_id,start_time FROM derived_alarm WHERE db_key=? AND state='ACTIVE' AND source_kind='SINGLE_LOCAL_FAN'",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> singleStarts.put(rs.getString(1), LocalDateTime.parse(rs.getString(2), DbTime.FMT)), db);
    }

    List<Group> latest() { return latest; }

    List<AlarmEvent> events(LocalDateTime now) {
        return latest.stream().filter(Group::derivedActive).map(g -> new AlarmEvent(
                "FAN|" + g.id(), g.mine(), g.members().stream().filter(m -> !m.auxiliary()).map(Member::code).findFirst().orElse(g.id()),
                g.kind() == Kind.LOCAL ? "1001" : "1010", null, g.kind() == Kind.LOCAL ? "001" : "001",
                g.start() == null ? now : g.start(), null, false, g.address(), null, null, null,
                AlarmEvent.REALTIME, null, 1, false, false, null, false)).toList();
    }

    /** 大屏展示用的单机 001 过滤。原始事件仍保留在内存和本机历史里，只有确认备机顶班或同停观察时才静默。 */
    List<AlarmEvent> filterVisible(List<AlarmEvent> events) {
        if (events == null || events.isEmpty() || latest.isEmpty()) return events;
        Map<String, Group> bySensor = new HashMap<>();
        for (Group g : latest) for (Member m : g.members()) if (!m.auxiliary()) bySensor.put(m.code(), g);
        return events.stream().filter(e -> {
            if (!Codes.T_OVER.equals(e.type())) return true;
            Group g = bySensor.get(e.sensor());
            if (g == null || g.kind() != Kind.LOCAL) return true;
            Member self = g.members().stream().filter(m -> e.sensor().equals(m.code())).findFirst().orElse(null);
            if (self == null || !self.reliable() || self.on()) return true;
            boolean covered = g.members().stream().filter(m -> !m.auxiliary() && !m.code().equals(e.sensor()))
                    .anyMatch(m -> m.reliable() && m.on());
            boolean observingOrStopped = g.waiting() || g.derivedActive();
            if (!covered && !observingOrStopped) return true;
            // 同测点 ±10 分钟有 002 断电时必须保留；备机不可靠时上面的 covered 本身不会成立。
            return events.stream().anyMatch(other -> e.sensor().equals(other.sensor()) && Codes.T_CUTOFF.equals(other.type())
                    && Math.abs(Duration.between(e.start(), other.start()).toMinutes()) <= 10);
        }).toList();
    }

    void cycle(LocalDateTime now, List<Sensor> sensors, Set<String> offlineMines, SensorRules rules) {
        List<Group> groups = group(sensors, rules, now, offlineMines);
        Map<String, Group> next = new LinkedHashMap<>();
        for (Group g : groups) {
            Observation old = observations.get(g.id());
            List<Member> real = g.members().stream().filter(m -> !m.auxiliary()).toList();
            boolean candidate = g.allStopped() && real.size() >= 2 && real.stream().allMatch(Member::reliable)
                    && real.stream().allMatch(m -> !m.on());
            if (!candidate) {
                // 进程重启后 activeStarts 可能已有持久化中的事件，但内存观察尚未恢复；第一帧恢复也必须正常收口。
                if ((old != null && old.active()) || activeStarts.containsKey(g.id())) finish(g, now, "GROUP_RECOVERED");
                LocalDateTime previousSingle = singleStarts.remove(g.id());
                if (previousSingle != null && hasActiveSingle(g.id())) persistSingle(g, previousSingle, now, "GROUP_RECOVERED");
                observations.remove(g.id());
                next.put(g.id(), new Group(g.id(), db, g.mine(), g.kind(), g.address(), g.members(), false, false, false, null, now, false, null));
                continue;
            }
            LocalDateTime first = old == null ? now : old.first();
            LocalDateTime firstFrame = old == null ? frameTime(g) : old.firstFrame();
            LocalDateTime lastFrame = frameTime(g);
            int frames = firstFrame == null || lastFrame == null ? 0 : firstFrame.isBefore(lastFrame) ? 2 : 1;
            boolean active = old != null && old.active() || activeStarts.containsKey(g.id());
            boolean trigger = !active && Duration.between(first, now).compareTo(Duration.ofSeconds(15)) >= 0
                    && frames >= 2 && Duration.between(firstFrame, lastFrame).compareTo(Duration.ofSeconds(15)) >= 0;
            if (trigger) {
                active = true;
                activeStarts.putIfAbsent(g.id(), first);
                persist(g, first, null, true, null);
            }
            observations.put(g.id(), new Observation(g.id(), db, g.mine(), g.kind(), g.address(), g.members().stream().map(Member::code).toList(),
                    first, firstFrame, lastFrame, active));
            LocalDateTime singleStart = singleStarts.get(g.id());
            boolean singleStopped = g.kind() == Kind.LOCAL && singleStart != null;
            next.put(g.id(), new Group(g.id(), db, g.mine(), g.kind(), g.address(), g.members(), true, !active, active,
                    activeStarts.getOrDefault(g.id(), first), null, singleStopped, singleStart));
        }
        // 成对风机中只有一台可靠停机、另一台可靠运行：保留为切换记录；持续 30 分钟才写故障事件。
        for (Group g : groups) {
            if (g.kind() != Kind.LOCAL) continue;
            List<Member> real = g.members().stream().filter(m -> !m.auxiliary()).toList();
            long stopped = real.stream().filter(m -> m.reliable() && !m.on()).count();
            boolean covered = stopped > 0 && real.stream().anyMatch(m -> m.reliable() && m.on())
                    && real.stream().allMatch(m -> m.reliable());
            if (!covered) {
                LocalDateTime previous = singleStarts.remove(g.id());
                if (previous != null && hasActiveSingle(g.id())) persistSingle(g, previous, now, "GROUP_RECOVERED");
                continue;
            }
            LocalDateTime first = singleStarts.computeIfAbsent(g.id(), k -> now);
            if (!local.jdbc().queryForList("SELECT 1 FROM derived_alarm WHERE group_id=? AND source_kind='SINGLE_LOCAL_FAN' AND state='ACTIVE'", g.id()).isEmpty()) continue;
            if (!first.plusMinutes(30).isAfter(now)) persistSingle(g, first, null, null);
            Group base = next.get(g.id());
            if (base != null) next.put(g.id(), new Group(base.id(), base.db(), base.mine(), base.kind(), base.address(), base.members(), base.allStopped(),
                    base.waiting(), base.derivedActive(), base.start(), base.end(), true, first));
        }
        latest = List.copyOf(next.values());
    }

    private void finish(Group g, LocalDateTime end, String reason) {
        LocalDateTime start = activeStarts.remove(g.id());
        if (start != null) persist(g, start, end, false, reason);
    }

    private void persistSingle(Group g, LocalDateTime start, LocalDateTime end, String reason) {
        if (start == null) return;
        String uid = "FAN-SINGLE|" + g.id() + "|" + DbTime.fmt(start);
        String members = g.members().stream().map(m -> m.code() + "=" + (m.on() ? "1" : "0")).collect(Collectors.joining(","));
        boolean active = end == null;
        local.jdbc().update("""
                INSERT INTO derived_alarm(event_uid,db_key,mine_code,source_kind,target_kind,group_id,member_codes,sensor_code,sensor_type,address,unit,
                  alarm_type,level,limit_dir,start_time,end_time,start_ms,end_ms,state,close_reason,ycbj_match_state,rule_version,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(event_uid) DO UPDATE SET end_time=excluded.end_time,end_ms=excluded.end_ms,state=excluded.state,
                  close_reason=excluded.close_reason,updated_at=excluded.updated_at""",
                uid, db, g.mine(), "SINGLE_LOCAL_FAN", "GROUP", g.id(), members,
                g.members().stream().filter(m -> !m.auxiliary()).map(Member::code).findFirst().orElse(null), "1001", g.address(), "", "001", "FAULT", "PAIR",
                DbTime.fmt(start), active ? null : DbTime.fmt(end), ms(start), active ? null : ms(end), active ? "ACTIVE" : "ENDED",
                active ? null : reason, "NOT_APPLICABLE", ruleVersion, System.currentTimeMillis(), System.currentTimeMillis());
    }

    private boolean hasActiveSingle(String groupId) {
        return !local.jdbc().queryForList("SELECT 1 FROM derived_alarm WHERE group_id=? AND source_kind='SINGLE_LOCAL_FAN' AND state='ACTIVE'", groupId).isEmpty();
    }

    private void persist(Group g, LocalDateTime start, LocalDateTime end, boolean active, String reason) {
        String uid = "FAN|" + g.id();
        String members = g.members().stream().map(m -> m.code() + "=" + (m.on() ? "1" : "0")).collect(Collectors.joining(","));
        String now = DbTime.fmt(end == null ? start : end);
        local.jdbc().update("""
                INSERT INTO derived_alarm(event_uid,db_key,mine_code,source_kind,target_kind,group_id,member_codes,sensor_code,sensor_type,address,unit,
                  alarm_type,level,limit_dir,start_time,end_time,start_ms,end_ms,state,close_reason,ycbj_match_state,rule_version,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(event_uid) DO UPDATE SET member_codes=excluded.member_codes,address=excluded.address,end_time=excluded.end_time,
                  end_ms=excluded.end_ms,state=excluded.state,close_reason=excluded.close_reason,updated_at=excluded.updated_at""",
                uid, db, g.mine(), g.kind() == Kind.LOCAL ? "PAIR_LOCAL_FAN" : "PAIR_MAIN_FAN", "GROUP", g.id(), members,
                g.members().stream().filter(m -> !m.auxiliary()).map(Member::code).findFirst().orElse(null), g.kind() == Kind.LOCAL ? "1001" : "1010",
                g.address(), "", "001", "ALARM", "PAIR", DbTime.fmt(start), active ? null : now, ms(start), active ? null : ms(end),
                active ? "ACTIVE" : "ENDED", active ? null : reason, "NOT_APPLICABLE", ruleVersion, System.currentTimeMillis(), System.currentTimeMillis());
    }

    private static long ms(LocalDateTime t) { return t == null ? 0 : t.atZone(DbTime.ZONE).toInstant().toEpochMilli(); }

    static List<Group> group(List<Sensor> sensors, SensorRules rules, LocalDateTime now, Set<String> offline) {
        Map<String, List<Sensor>> byMine = sensors.stream().filter(s -> s.mine() != null && !offline.contains(s.mine())).collect(Collectors.groupingBy(Sensor::mine));
        List<Group> out = new ArrayList<>();
        for (var mine : byMine.entrySet()) {
            for (Kind kind : Kind.values()) {
                List<Sensor> candidates = mine.getValue().stream().filter(s -> kindOf(rules, s) == kind).toList();
                Map<String, List<Sensor>> buckets = buckets(candidates);
                for (var e : buckets.entrySet()) {
                    List<Sensor> members = e.getValue();
                    List<Sensor> real = members.stream().filter(s -> !auxiliary(s)).toList();
                    if (real.size() < 2 || real.size() > 4) continue;
                    List<Member> ms = members.stream().map(s -> member(s, now, rules)).toList();
            boolean stopped = real.stream().allMatch(s -> "0".equals(s.other()));
                    out.add(new Group(e.getKey(), "", mine.getKey(), kind, real.get(0).address(), ms, stopped,
                            false, false, null, null, false, null));
                }
            }
        }
        return out;
    }

    private static Map<String, List<Sensor>> buckets(List<Sensor> xs) {
        Map<String, String> parent = new HashMap<>();
        for (Sensor s : xs) parent.put(s.code(), s.code());
        for (Sensor s : xs) {
            String r = s.relate();
            if (r != null && r.startsWith("Z-")) union(parent, s.code(), r.substring(2).trim());
        }
        Map<String, List<Sensor>> out = new TreeMap<>();
        for (Sensor s : xs) out.computeIfAbsent(root(parent, s.code()), k -> new ArrayList<>()).add(s);
        List<List<Sensor>> original = new ArrayList<>(out.values());
        out.clear();
        for (List<Sensor> list : original) {
            if (list.stream().noneMatch(s -> s.relate() != null && s.relate().startsWith("Z-"))) {
                String key = normalize(list.get(0).address());
                out.computeIfAbsent(key, k -> new ArrayList<>()).addAll(list);
            } else {
                out.computeIfAbsent(root(parent, list.get(0).code()), k -> new ArrayList<>()).addAll(list);
            }
        }
        return out;
    }

    private static void union(Map<String, String> p, String a, String b) {
        if (!p.containsKey(b)) return;
        p.put(root(p, a), root(p, b));
    }
    private static String root(Map<String, String> p, String x) { while (!p.get(x).equals(x)) { p.put(x, p.get(p.get(x))); x = p.get(x); } return x; }
    private static String normalize(String s) {
        if (s == null) return "";
        return s.replaceAll("（测试）|\\(测试\\)|备用机|主机|备机|主扇|备扇|工作|备用|副|前机|后机|一路|二路|一级|二级|[一二两]号|\\d+#?", "")
                .replaceAll("\\s+", "").trim();
    }
    private static Kind kindOf(SensorRules rules, Sensor s) {
        SensorKind k = rules.kindOf(s.mine(), s.type(), s.address());
        return k == SensorKind.FAN_LOCAL ? Kind.LOCAL : k == SensorKind.FAN_MAIN ? Kind.MAIN : null;
    }
    private static boolean auxiliary(Sensor s) {
        return s.code() != null && s.code().length() >= 21 && s.code().substring(20).startsWith("D00")
                || (s.address() != null && s.address().contains("关联")) || (s.mine().equals("610301006605") && s.address() != null && s.address().contains("（测试）"));
    }
    private static Member member(Sensor s, LocalDateTime now, SensorRules rules) {
        boolean reliable = s.valueTime() != null && !s.valueTime().isBefore(now.minusMinutes(rules.onlineWindowMinutes())) && (s.status() & Codes.ST_NOT_REAL) == 0
                && s.other() != null && !s.other().isBlank();
        boolean on = "1".equals(s.other());
        return new Member(s.code(), s.address(), s.type(), s.relate(), reliable ? "正常" : "故障/无数据", OracleSource.parse(s.other()), s.valueTime(), reliable, on, auxiliary(s));
    }
    private static LocalDateTime frameTime(Group g) { return g.members().stream().map(Member::time).filter(java.util.Objects::nonNull).min(LocalDateTime::compareTo).orElse(null); }
}
