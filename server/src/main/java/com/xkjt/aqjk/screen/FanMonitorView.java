package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;

/** 主备风机专页的数据投影。查询只读本机 SQLite 和内存快照。 */
@Component
public final class FanMonitorView {
    public record Member(String sensorCode, String address, String type, String status, Double value, String time, boolean on, boolean reliable) {}
    public record Group(String id, String mineCode, String mineName, String kind, String address, String state, List<Member> members,
            String start, String end) {}
    public record History(String eventUid, String mineCode, String mineName, String kind, String groupId, String members,
            String start, String end, String closeReason) {}
    public record Response(int activeStopped, int standbyCovering, int longStopped, int faultCheck, int localCount, int mainCount,
            int groupCount, List<Group> groups, List<History> history, List<History> switchRecords) {}

    private final ScreenCache cache;
    private final LocalDb local;
    private final List<AqjkProperties.Mine> mines;

    public FanMonitorView(ScreenCache cache, LocalDb local, AqjkProperties props) {
        this.cache = cache;
        this.local = local;
        this.mines = props.mines() == null ? List.of() : List.copyOf(props.mines());
    }

    public Response query(AuthorizedMines scope, String mine, String region, String kind, int days) {
        Set<String> allowed = scope.codes();
        String wantedMine = mine == null || mine.isBlank() ? null : mine.trim();
        Set<String> selected = allowed.stream().filter(c -> wantedMine == null || wantedMine.equals(c))
                .filter(c -> region == null || region.isBlank() || mine(c).map(AqjkProperties.Mine::region).filter(region::equals).isPresent()).collect(Collectors.toSet());
        String k = kind == null || kind.isBlank() ? "ALL" : kind.toUpperCase();
        if (!Set.of("ALL", "LOCAL", "MAIN").contains(k)) throw new IllegalArgumentException("kind 只能是 all、LOCAL 或 MAIN");
        int span = Math.max(1, Math.min(90, days));
        List<Group> groups = cache.fanGroups().stream().filter(g -> selected.contains(g.mine()))
                .filter(g -> "ALL".equals(k) || g.kind().name().equals(k)).map(this::group).sorted(groupOrder()).toList();
        long active = groups.stream().filter(g -> "同停报警".equals(g.state())).count();
        List<History> history = local.jdbc().query("SELECT event_uid,mine_code,source_kind,group_id,member_codes,start_time,end_time,close_reason FROM derived_alarm "
                        + "WHERE source_kind IN ('PAIR_LOCAL_FAN','PAIR_MAIN_FAN') AND start_ms >= ? ORDER BY start_ms DESC",
                (rs, i) -> new History(rs.getString(1), rs.getString(2), name(rs.getString(2)), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8)), ms(LocalDateTime.now(DbTime.ZONE).minusDays(span)));
        history = history.stream().filter(h -> selected.contains(h.mineCode()) && ("ALL".equals(k) || h.kind().endsWith(k + "_FAN"))).toList();
        int localCount = (int) history.stream().filter(h -> h.kind().contains("LOCAL")).count();
        int mainCount = (int) history.stream().filter(h -> h.kind().contains("MAIN")).count();
        List<History> switches = local.jdbc().query("SELECT event_uid,mine_code,source_kind,group_id,member_codes,start_time,end_time,close_reason FROM derived_alarm "
                        + "WHERE source_kind='SINGLE_LOCAL_FAN' AND start_ms >= ? ORDER BY start_ms DESC",
                (rs, i) -> new History(rs.getString(1), rs.getString(2), name(rs.getString(2)), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8)), ms(LocalDateTime.now(DbTime.ZONE).minusHours(24)))
                .stream().filter(h -> selected.contains(h.mineCode())).toList();
        return new Response((int) active, (int) groups.stream().filter(g -> "备机顶班".equals(g.state())).count(),
                (int) groups.stream().filter(g -> "单机长停".equals(g.state())).count(),
                (int) groups.stream().filter(g -> "故障待查".equals(g.state())).count(),
                localCount, mainCount, groups.size(), groups, history, switches);
    }

    private Group group(FanMonitor.Group g) {
        boolean active = g.derivedActive();
        String state = active ? "同停报警" : g.singleStopped() ? "单机长停" : g.waiting() ? "观察中"
                : g.members().stream().anyMatch(m -> m.reliable() && m.on()) ? "备机顶班" : "故障待查";
        return new Group(g.id(), g.mine(), name(g.mine()), g.kind().name(), g.address(), state, g.members().stream()
                .map(m -> new Member(m.code(), m.address(), m.type(), m.status(), m.value(), m.time() == null ? null : DbTime.fmt(m.time()), m.on(), m.reliable())).toList(),
                g.start() == null ? g.singleStart() == null ? null : DbTime.fmt(g.singleStart()) : DbTime.fmt(g.start()),
                g.end() == null ? null : DbTime.fmt(g.end()));
    }
    private Comparator<Group> groupOrder() { return Comparator.comparingInt((Group g) -> switch (g.state()) { case "同停报警" -> 0; case "故障待查" -> 1; case "单机长停" -> 2; case "备机顶班" -> 3; default -> 4; }).thenComparing(Group::mineCode).thenComparing(Group::id); }
    private String name(String code) { return mine(code).map(AqjkProperties.Mine::name).orElse(code); }
    private java.util.Optional<AqjkProperties.Mine> mine(String code) { return mines.stream().filter(m -> m.code().equals(code)).findFirst(); }
    private static long ms(LocalDateTime t) { return t.atZone(DbTime.ZONE).toInstant().toEpochMilli(); }
}
