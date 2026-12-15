package com.xkjt.aqjk.drill;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.xkjt.aqjk.anomaly.AnomalyProperties;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.DbSnapshot;
import com.xkjt.aqjk.screen.FanGroups;
import com.xkjt.aqjk.screen.FanGroups.FanGroup;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.ScreenCache;
import com.xkjt.aqjk.screen.SensorKind;
import com.xkjt.aqjk.screen.SensorRules;

/**
 * 局扇 / 主扇主备同停监控专区后端服务（{@code GET /api/fans/dual-stop}）。
 *
 * <p>整合三类数据，全部按 {@link AuthorizedMines} 严格隔离矿权：
 * <ol>
 * <li>全集团 55 组（按授权范围裁剪）主备配对风机的实时状态（同停报警 / 异常待查 / 单机长停 / 备机顶班 / 正常运行）；</li>
 * <li>近 1～90 天本机 SQLite {@code derived_alarm} 中记录的局扇/主扇同停历史记录；</li>
 * <li>近 24 小时已自动过滤的单台风机正常切换记录（供值班人员核查与溯源）。</li>
 * </ol>
 */
@Service
public class FanDualStopService {

    private static final Set<String> FAULT_TYPES = Set.of(Codes.T_BREAK, Codes.T_STATION_POWER, Codes.T_STATION_DOWN);
    private static final int MAX_DAYS = 90;
    private static final int MAX_SUPPRESSED = 120;

    private final ScreenCache cache;
    private final AnomalyProperties anomalyProps;
    private final Map<String, Mine> mineMeta;

    public FanDualStopService(ScreenCache cache, AnomalyProperties anomalyProps, AqjkProperties props) {
        this.cache = cache;
        this.anomalyProps = anomalyProps == null ? AnomalyProperties.defaults() : anomalyProps;
        Map<String, Mine> m = new LinkedHashMap<>();
        if (props != null && props.mines() != null) {
            props.mines().forEach(x -> m.put(x.code(), x));
        }
        this.mineMeta = m;
    }

    public record Summary(
            int totalGroups,
            int localGroups,
            int mainGroups,
            int dualStopNow,
            int backupFaultNow,
            int longStopNow,
            int backupRunningNow,
            int normalGroups,
            int historyCount,
            int localHistoryCount,
            int mainHistoryCount,
            int suppressed24hCount,
            int days,
            String updateTime) {}

    public record MemberItem(
            String code,
            String address,
            String state,
            String stateText,
            boolean warning,
            String valueTime) {}

    public record GroupItem(
            String groupId,
            String mine,
            String mineName,
            String region,
            String kind,
            String kindName,
            String displayName,
            String status,
            String statusLabel,
            String statusReason,
            String primarySensor,
            int runningCount,
            int realCount,
            boolean mineOffline,
            String activeSince,
            Long activeSeconds,
            List<MemberItem> members) {}

    public record DualStopRecord(
            String key,
            String mine,
            String mineName,
            String region,
            String kind,
            String typeName,
            String address,
            String sensor,
            String start,
            String end,
            boolean ongoing,
            Long durationSeconds,
            int repeatCount,
            String closeReasonText) {}

    public record SuppressedItem(
            String key,
            String mine,
            String mineName,
            String region,
            String kind,
            String groupName,
            String sensor,
            String address,
            String start,
            String end,
            boolean ongoing,
            Long durationSeconds,
            String mineReason) {}

    public record FanDualStopView(
            Summary summary,
            List<GroupItem> groups,
            List<DualStopRecord> history,
            List<SuppressedItem> suppressed) {}

    public FanDualStopView query(AuthorizedMines scope, String kindFilter, int rawDays) {
        int days = Math.max(1, Math.min(MAX_DAYS, rawDays <= 0 ? 7 : rawDays));
        String kf = normalizeKind(kindFilter);
        List<DbSnapshot> snaps = cache.snapshots(scope);
        LocalDateTime refNow = snaps.stream()
                .map(DbSnapshot::now)
                .filter(t -> t != null)
                .max(Comparator.naturalOrder())
                .orElseGet(() -> LocalDateTime.now(DbTime.ZONE).withNano(0));
        List<AlarmEvent> persistedPairs = cache.loadPairEvents(scope, refNow.minusDays(days), refNow);
        return assemble(snaps, persistedPairs, refNow, kf, days, cache.rules());
    }

    /** 纯组装方法（便于单元测试直接覆盖所有风机状态与历史过滤边界）。 */
    FanDualStopView assemble(List<DbSnapshot> snaps, List<AlarmEvent> persistedPairs, LocalDateTime refNow,
            String kindFilter, int days, SensorRules rules) {
        String kf = normalizeKind(kindFilter);
        int timeoutMinutes = Math.max(1, anomalyProps.singleFanTimeoutMinutes());

        List<GroupItem> groups = new ArrayList<>();
        Map<String, AlarmEvent> mergedPairs = new LinkedHashMap<>();
        List<SuppressedItem> suppressed = new ArrayList<>();

        for (AlarmEvent e : persistedPairs) {
            if (e != null && e.isPairFan()) mergedPairs.putIfAbsent(e.key(), e);
        }

        for (DbSnapshot snap : snaps) {
            LocalDateTime snapNow = snap.now() != null ? snap.now() : refNow;
            for (MineFacts mf : snap.mines().values()) {
                List<Sensor> pts = mf.pointRows() == null ? List.of() : mf.pointRows();
                FanGroups.Index idx = FanGroups.build(pts, rules);
                Map<String, Sensor> sensorByCode = new HashMap<>(pts.size() * 2);
                for (Sensor s : pts) sensorByCode.put(s.code(), s);

                // 收集此刻该矿进行中的同停、单机报警（未被过滤的红线保留）、以及设备故障
                Map<String, LiveAlarm> livePairByGroup = new HashMap<>();
                Map<String, LiveAlarm> liveSingleByGroup = new HashMap<>();
                Set<String> liveFaultSensors = new HashSet<>();
                if (mf.ongoing() != null) {
                    for (LiveAlarm la : mf.ongoing()) {
                        AlarmEvent ev = la.event();
                        if (ev.isPairFan()) {
                            mergedPairs.put(ev.key(), ev);
                            String gid = FanGroups.groupIdOf(ev);
                            if (gid != null) livePairByGroup.put(gid, la);
                        } else if (ev.type() != null && FAULT_TYPES.contains(ev.type())) {
                            liveFaultSensors.add(ev.sensor());
                        } else if (ev.fromMine() && Codes.T_OVER.equals(ev.type())) {
                            FanGroup g = idx.groupOfSensor(ev.sensor());
                            if (g != null) liveSingleByGroup.putIfAbsent(g.groupId(), la);
                        }
                    }
                }

                // 收集已过滤的单机切换记录（供审计栏展示，同时识别此刻“备机顶班 / 单机长停”）
                Map<String, LocalDateTime> liveSuppressedStartByGroup = new HashMap<>();
                if (mf.suppressedEvents() != null) {
                    for (AlarmEvent se : mf.suppressedEvents()) {
                        FanGroup g = idx.groupOfSensor(se.sensor());
                        String kindCode = g != null && g.kind() == SensorKind.FAN_MAIN ? "MAIN" : "LOCAL";
                        boolean isLiveSuppressed = !se.ended() && !mf.offline();
                        if (isLiveSuppressed && g != null && !idx.isSummary(se.sensor()) && !idx.isTest(se.sensor())) {
                            Sensor s = sensorByCode.get(se.sensor());
                            if (FanGroups.isReliablyStopped(s, snapNow, rules, liveFaultSensors)) {
                                liveSuppressedStartByGroup.merge(g.groupId(), se.start(),
                                        (a, b) -> a.isBefore(b) ? a : b);
                            }
                        }
                        if (matchesKind(kf, kindCode)) {
                            Long dur = se.ended() && se.end() != null
                                    ? Math.max(0L, Duration.between(se.start(), se.end()).getSeconds())
                                    : (isLiveSuppressed ? Math.max(0L, Duration.between(se.start(), snapNow).getSeconds()) : null);
                            String mineReason = (se.report() != null && se.report().reason() != null && !se.report().reason().isBlank())
                                    ? se.report().reason().trim() : null;
                            suppressed.add(new SuppressedItem(
                                    se.key(), mf.code(), mf.name(), mf.region(), kindCode,
                                    g != null ? g.displayName() : se.address(),
                                    se.sensor(), se.address(),
                                    DbTime.fmt(se.start()), se.end() == null ? null : DbTime.fmt(se.end()),
                                    isLiveSuppressed, dur, mineReason));
                        }
                    }
                }

                // 组装每组成对风机的实时状态
                for (FanGroup g : idx.pairedGroups()) {
                    String kindCode = g.kind() == SensorKind.FAN_MAIN ? "MAIN" : "LOCAL";
                    if (!matchesKind(kf, kindCode)) continue;

                    int running = 0, stopped = 0, faulty = 0, offline = 0;
                    List<MemberItem> members = new ArrayList<>(g.realMembers().size());
                    for (Sensor s : g.realMembers()) {
                        String st, stText;
                        if (mf.offline()) {
                            st = "offline";
                            stText = "矿离线";
                            offline++;
                        } else if (FanGroups.isReliablyRunning(s, snapNow, rules, liveFaultSensors)) {
                            st = "running";
                            stText = "开";
                            running++;
                        } else if (FanGroups.isReliablyStopped(s, snapNow, rules, liveFaultSensors)) {
                            st = "stopped";
                            stText = "停";
                            stopped++;
                        } else if (isSensorFaulty(s, liveFaultSensors)) {
                            st = "fault";
                            stText = "故障";
                            faulty++;
                        } else {
                            st = "offline";
                            stText = "无数据";
                            offline++;
                        }
                        members.add(new MemberItem(
                                s.code(), s.address(), st, stText,
                                Codes.T_OVER.equals(s.warn()),
                                s.valueTime() == null ? null : DbTime.fmt(s.valueTime())));
                    }

                    LiveAlarm livePair = livePairByGroup.get(g.groupId());
                    LiveAlarm liveSingle = liveSingleByGroup.get(g.groupId());
                    LocalDateTime supStart = liveSuppressedStartByGroup.get(g.groupId());

                    String status, statusLabel, statusReason;
                    String activeSince = null;
                    Long activeSeconds = null;

                    if (livePair != null) {
                        status = "dual_stop";
                        statusLabel = "同停报警";
                        statusReason = "主备风机全部停机，请立即核查通风";
                        activeSince = DbTime.fmt(livePair.event().start());
                        activeSeconds = Math.max(0L, Duration.between(livePair.event().start(), snapNow).getSeconds());
                    } else if (mf.offline()) {
                        status = "offline";
                        statusLabel = "矿井离线";
                        statusReason = "该矿暂时停止上传，无法判断风机状态";
                    } else if (liveSingle != null) {
                        status = "backup_fault";
                        boolean hasCutoff = liveSingle.companions() != null && liveSingle.companions().contains(Codes.T_CUTOFF);
                        statusLabel = hasCutoff ? "停机伴断电" : "备机异常";
                        statusReason = hasCutoff
                                ? "单台风机停机并伴随断电，已保留正式报警"
                                : "风机停机但备机未确认运行，已保留正式报警";
                        activeSince = DbTime.fmt(liveSingle.event().start());
                        activeSeconds = Math.max(0L, Duration.between(liveSingle.event().start(), snapNow).getSeconds());
                    } else if (faulty > 0 || offline > 0) {
                        status = "backup_fault";
                        statusLabel = "成员故障";
                        statusReason = running > 0
                                ? ("当前 " + running + " 台运行，但有 " + (faulty + offline) + " 台断线/无数据")
                                : "无可靠运行风机，存在断线或无数据测点";
                    } else if (supStart != null && running > 0) {
                        long sec = Math.max(0L, Duration.between(supStart, snapNow).getSeconds());
                        activeSince = DbTime.fmt(supStart);
                        activeSeconds = sec;
                        if (sec >= timeoutMinutes * 60L) {
                            status = "long_stop";
                            statusLabel = "单机长停";
                            statusReason = "单机已停 " + (sec / 60) + " 分钟，目前靠备机维持通风，建议安排检修";
                        } else {
                            status = "backup_running";
                            statusLabel = "备机顶班";
                            statusReason = "备机正常运行中，已自动过滤单机切换报警";
                        }
                    } else if (running == 0 && stopped == g.realMembers().size()) {
                        status = "backup_fault";
                        statusLabel = "切换观察中";
                        statusReason = "刚检测到全部为停，正等待下一帧确认（防切换瞬间误报）";
                    } else {
                        status = "normal";
                        statusLabel = "正常运行";
                        statusReason = stopped > 0
                                ? (running + " 台运行 · " + stopped + " 台待命")
                                : ("全部 " + running + " 台运行");
                    }

                    groups.add(new GroupItem(
                            g.groupId(), mf.code(), mf.name(), mf.region(),
                            kindCode, g.kind() == SensorKind.FAN_MAIN ? "主通风机" : "局部通风机",
                            g.displayName(), status, statusLabel, statusReason,
                            g.primaryMember().code(), running, g.realMembers().size(), mf.offline(),
                            activeSince, activeSeconds, List.copyOf(members)));
                }
            }
        }

        // 组排序：紧急度优先，再按矿井与名称排序
        groups.sort(Comparator.comparingInt((GroupItem g) -> statusRank(g.status()))
                .thenComparing(GroupItem::mineName)
                .thenComparing(GroupItem::kind)
                .thenComparing(GroupItem::displayName));

        // 组装历史同停记录（进行中置顶，按开始时间倒序）
        List<DualStopRecord> history = new ArrayList<>();
        int localHist = 0, mainHist = 0;
        for (AlarmEvent e : mergedPairs.values()) {
            String kindCode = e.isPairMain() ? "MAIN" : "LOCAL";
            if (!matchesKind(kf, kindCode)) continue;
            if (e.isPairMain()) mainHist++;
            else localHist++;
            Mine meta = mineMeta.get(e.mine());
            String mineName = meta != null ? meta.name() : e.mine();
            String region = meta != null ? meta.region() : "";
            boolean ongoing = !e.ended();
            Long dur = ongoing
                    ? Math.max(0L, Duration.between(e.start(), refNow).getSeconds())
                    : (e.end() == null ? null : Math.max(0L, Duration.between(e.start(), e.end()).getSeconds()));
            history.add(new DualStopRecord(
                    e.key(), e.mine(), mineName, region, kindCode,
                    e.isPairMain() ? "主扇同停" : "局扇同停",
                    e.address(), e.sensor(),
                    DbTime.fmt(e.start()), e.end() == null ? null : DbTime.fmt(e.end()),
                    ongoing, dur, Math.max(1, e.repeat()), closeReasonText(e.closeReason(), ongoing)));
        }
        history.sort(Comparator.comparing((DualStopRecord r) -> !r.ongoing())
                .thenComparing(DualStopRecord::start, Comparator.reverseOrder())
                .thenComparing(DualStopRecord::key));

        // 排序已过滤单机切换记录（进行中置顶，再按开始时间倒序）
        suppressed.sort(Comparator.comparing((SuppressedItem s) -> !s.ongoing())
                .thenComparing(SuppressedItem::start, Comparator.reverseOrder())
                .thenComparing(SuppressedItem::key));
        int supTotal = suppressed.size();
        if (suppressed.size() > MAX_SUPPRESSED) {
            suppressed = new ArrayList<>(suppressed.subList(0, MAX_SUPPRESSED));
        }

        int localGroups = 0, mainGroups = 0;
        int dualStopNow = 0, backupFaultNow = 0, longStopNow = 0, backupRunningNow = 0, normalGroups = 0;
        for (GroupItem g : groups) {
            if ("MAIN".equals(g.kind())) mainGroups++;
            else localGroups++;
            switch (g.status()) {
                case "dual_stop" -> dualStopNow++;
                case "backup_fault" -> backupFaultNow++;
                case "long_stop" -> longStopNow++;
                case "backup_running" -> backupRunningNow++;
                case "normal" -> normalGroups++;
                default -> {}
            }
        }

        Summary summary = new Summary(
                groups.size(), localGroups, mainGroups,
                dualStopNow, backupFaultNow, longStopNow, backupRunningNow, normalGroups,
                history.size(), localHist, mainHist, supTotal,
                days, DbTime.fmt(refNow));

        return new FanDualStopView(summary, List.copyOf(groups), List.copyOf(history), List.copyOf(suppressed));
    }

    private static String normalizeKind(String kind) {
        if (kind == null || kind.isBlank() || "all".equalsIgnoreCase(kind.trim())) return "ALL";
        String u = kind.trim().toUpperCase(Locale.ROOT);
        if ("LOCAL".equals(u) || "1001".equals(u) || "FAN_LOCAL".equals(u)) return "LOCAL";
        if ("MAIN".equals(u) || "1010".equals(u) || "FAN_MAIN".equals(u)) return "MAIN";
        return "ALL";
    }

    private static boolean matchesKind(String filter, String kindCode) {
        return "ALL".equals(filter) || filter.equals(kindCode);
    }

    private static boolean isSensorFaulty(Sensor s, Set<String> liveFaultSensors) {
        if (s == null) return false;
        if ((s.status() & (Codes.ST_NOT_REAL | Codes.ST_CALIBRATE)) != 0) return true;
        if (s.warn() != null && FAULT_TYPES.contains(s.warn())) return true;
        return liveFaultSensors.contains(s.code());
    }

    private static int statusRank(String status) {
        return switch (status) {
            case "dual_stop" -> 0;
            case "backup_fault" -> 1;
            case "long_stop" -> 2;
            case "backup_running" -> 3;
            case "offline" -> 4;
            default -> 5;
        };
    }

    private static String closeReasonText(String reason, boolean ongoing) {
        if (ongoing) return "正在同停";
        if (reason == null || reason.isBlank()) return "已恢复";
        return switch (reason) {
            case "GROUP_RECOVERED" -> "已有风机恢复运行";
            case "MINE_OFFLINE" -> "矿井离线结束";
            case "SENSOR_FAULT" -> "测点故障结束";
            case "COLLECT_GAP" -> "采集中断结束";
            case "SENSOR_REMOVED" -> "测点移除结束";
            default -> "已恢复";
        };
    }
}
