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

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.FanGroups.FanGroup;
import com.xkjt.aqjk.screen.RealtimeDetector.Derived;
import com.xkjt.aqjk.screen.RealtimeDetector.Dir;
import com.xkjt.aqjk.screen.RealtimeDetector.Ycbj;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 成对局扇 / 主扇同停状态机（每轮实时采集与停机日表回放共用，纯内存、零 I/O，结果写入本机 SQLite {@code derived_alarm}）。
 *
 * <p>判定规则（2026-12-15 用户确认）：
 * <ul>
 * <li>按 {@link FanGroups} 分出的每组成对风机（{@code realMembers.size() >= 2}），要求<b>所有真实成员均可靠在线且读数为 0（停）</b>，
 *     忽略虚拟汇总点（{@code D00xxx}）与百贯沟 {@code （测试）} 重复点，防其卡 1 掩盖真实同停；</li>
 * <li>只要组内任意 1 台真实成员可靠在线且为 1（含单级运行），即不算同停，已触发的同停按 {@code GROUP_RECOVERED} 结束；</li>
 * <li>全部真实成员连续为 0 满 {@code aqjk.detect.fan-dual-stop-grace}（默认 15 秒），<b>且至少跨越 2 帧不同读数时间戳、读数时间跨度同样满防抖时长</b>，
 *     才触发正式 {@code PAIR_LOCAL_FAN} / {@code PAIR_MAIN_FAN} 报警；既滤除 2～3 秒瞬间切换间隙，也防 1 分钟上传周期矿井单帧冻结误报；</li>
 * <li>结束后的 {@code mergeGap}（默认 3 分钟）内再次确认同停时续接原记录（{@code repeat++}），避免抖动刷屏；</li>
 * <li>矿离线按 {@code MINE_OFFLINE} 收尾；全部真实成员均断线/停传时按 {@code SENSOR_FAULT} / {@code COLLECT_GAP} 收尾。</li>
 * </ul>
 */
final class FanDualStopDetector {

    private static final Set<String> FAULT_TYPES = Set.of(Codes.T_BREAK, Codes.T_STATION_POWER, Codes.T_STATION_DOWN);

    private final String db;
    private final SensorRules rules;
    private final DetectProperties p;
    /** groupId → 当前这条同停（进行中，或刚结束、mergeGap 内可能续接） */
    private final Map<String, Derived> open = new HashMap<>();
    /** groupId → 全停防抖观察窗状态（要求观察时长满防抖时长且读数至少更新到下一帧、跨度满防抖时长） */
    private final Map<String, PendingStop> pendingAllStopped = new HashMap<>();
    /** groupId → 非正常恢复收尾时的最后读数时刻，防矿离线/断线恢复后拿旧帧重开 */
    private final Map<String, LocalDateTime> closedFrame = new HashMap<>();
    private boolean replaying;

    FanDualStopDetector(String db, SensorRules rules, DetectProperties p) {
        this.db = db;
        this.rules = rules;
        this.p = p;
    }

    /** 后端重启：接回本机库里未结束及近期结束的同停记录。 */
    void restore(Collection<Derived> rows) {
        open.clear();
        pendingAllStopped.clear();
        List<Derived> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing((Derived d) -> d.active).thenComparing(d -> d.start));
        for (Derived d : sorted) {
            if (d.groupId == null || d.groupId.isBlank()) continue;
            d.dirty = false;
            d.writtenAt = null;
            if (!d.active && !"GROUP_RECOVERED".equals(d.closeReason)) closedFrame.put(d.groupId, d.lastSeen);
            open.put(d.groupId, d);
        }
    }

    /** 内存里全部同停（进行中 + 刚结束 mergeGap 内），给快照合并用。 */
    List<Derived> current() {
        return new ArrayList<>(open.values());
    }

    /** 此刻处于全停防抖观察窗内（< fanDualStopGrace）的风机组 ID（用于实时抑制切换瞬间单机噪音）。 */
    Set<String> pendingGraceGroupIds() {
        return Set.copyOf(pendingAllStopped.keySet());
    }

    /** 实时一轮。返回这一轮变化、需写本机 SQLite 的记录。 */
    List<Derived> cycle(LocalDateTime now, List<Sensor> sensors, Set<String> offline, List<AlarmEvent> ycbj) {
        FanGroups.Index idx = FanGroups.build(sensors, rules);
        Set<String> ycbjFaulty = new HashSet<>();
        for (AlarmEvent e : ycbj) {
            if (!e.ended() && e.type() != null && FAULT_TYPES.contains(e.type())) ycbjFaulty.add(e.sensor());
        }
        Set<String> present = new HashSet<>();
        for (FanGroup g : idx.pairedGroups()) {
            present.add(g.groupId());
            judgeGroup(now, g, g.realMembers(), offline.contains(g.mine()), ycbjFaulty);
        }
        pendingAllStopped.keySet().retainAll(present);
        for (Derived d : open.values()) {
            if (present.contains(d.groupId)) d.missing = 0;
            else if (d.active && ++d.missing >= 2) close(d, d.lastSeen, "SENSOR_REMOVED", null);
        }
        return collect(now);
    }

    /** 停机补算 / 单矿恢复回放的一步（日表逐时刻推进）。 */
    List<Derived> replay(LocalDateTime now, FanGroups.Index idx, Function<String, Sensor> latest,
            Set<String> offline, Function<String, List<AlarmEvent>> ycbjAt) {
        if (idx == null || idx.pairedGroups().isEmpty()) return List.of();
        replaying = true;
        try {
            for (FanGroup g : idx.pairedGroups()) {
                List<Sensor> curMembers = new ArrayList<>(g.realMembers().size());
                Set<String> faulty = new HashSet<>();
                for (Sensor meta : g.realMembers()) {
                    Sensor cur = latest.apply(meta.code());
                    curMembers.add(cur);
                    for (AlarmEvent e : ycbjAt.apply(meta.code())) {
                        if (!e.ended() && e.type() != null && FAULT_TYPES.contains(e.type())) faulty.add(meta.code());
                    }
                }
                judgeGroup(now, g, curMembers, offline.contains(g.mine()), faulty);
            }
            return collect(now);
        } finally {
            replaying = false;
        }
    }

    private void judgeGroup(LocalDateTime now, FanGroup g, List<Sensor> curMembers, boolean mineOffline, Set<String> ycbjFaulty) {
        Derived d = open.get(g.groupId());
        boolean live = d != null && d.active;

        if (replaying && d != null && now.isBefore(live ? d.lastSeen : d.end)) return;

        if (mineOffline) {
            pendingAllStopped.remove(g.groupId());
            if (live) close(d, d.lastSeen, "MINE_OFFLINE", latestValueTime(curMembers));
            return;
        }

        int running = 0, stopped = 0, unreliable = 0, staleCnt = 0;
        LocalDateTime maxValTime = null;
        for (Sensor s : curMembers) {
            if (s != null && s.valueTime() != null && (maxValTime == null || s.valueTime().isAfter(maxValTime))) {
                maxValTime = s.valueTime();
            }
            if (FanGroups.isReliablyRunning(s, now, rules, ycbjFaulty)) {
                running++;
            } else if (FanGroups.isReliablyStopped(s, now, rules, ycbjFaulty)) {
                stopped++;
            } else {
                unreliable++;
                if (s == null || s.valueTime() == null || s.valueTime().isBefore(now.minusMinutes(rules.onlineWindowMinutes()))) {
                    staleCnt++;
                }
            }
        }

        boolean anyRunning = running > 0;
        boolean allStopped = stopped == curMembers.size() && unreliable == 0;

        if (live) {
            if (anyRunning) {
                pendingAllStopped.remove(g.groupId());
                close(d, now, "GROUP_RECOVERED", null);
            } else if (allStopped) {
                touch(d, now, g);
            } else if (stopped == 0) {
                // 全部真实成员均进入故障/断线/超时失联
                pendingAllStopped.remove(g.groupId());
                close(d, d.lastSeen, staleCnt == unreliable ? "COLLECT_GAP" : "SENSOR_FAULT", maxValTime);
            } else {
                // 部分成员仍可靠报停、部分成员异常、无任何成员报运行：保持同停进行中，不误判恢复
                touch(d, now, g);
            }
            return;
        }

        if (!allStopped) {
            pendingAllStopped.remove(g.groupId());
            return;
        }

        if (maxValTime != null && maxValTime.equals(closedFrame.get(g.groupId()))) return;

        PendingStop pending = pendingAllStopped.get(g.groupId());
        if (pending == null) {
            pending = new PendingStop(now, maxValTime);
            pendingAllStopped.put(g.groupId(), pending);
        } else {
            pending.observe(maxValTime);
        }
        Duration grace = p.fanDualStopGrace();
        if (Duration.between(pending.firstNow, now).compareTo(grace) < 0) return;
        if (!pending.confirmedAcrossFrames(grace)) return;

        LocalDateTime since = pending.firstNow;
        pendingAllStopped.remove(g.groupId());
        if (d != null && "GROUP_RECOVERED".equals(d.closeReason) && !since.isAfter(d.end.plus(p.mergeGap()))) {
            d.active = true;
            d.end = null;
            d.closeReason = null;
            d.repeat++;
            d.dirty = true;
            touch(d, now, g);
            closedFrame.remove(g.groupId());
            return;
        }

        String sourceKind = g.kind() == SensorKind.FAN_MAIN ? AlarmEvent.PAIR_MAIN : AlarmEvent.PAIR_LOCAL;
        String sensorType = g.kind() == SensorKind.FAN_MAIN ? "1010" : "1001";
        Sensor primary = g.primaryMember();
        String uid = "PAIR|" + g.groupId() + "|" + DbTime.fmt(since);
        Derived n = new Derived(uid, db, g.mine(), primary.code(), sensorType, Codes.T_OVER, Dir.PAIR, null, since, now);
        n.source = sourceKind;
        n.targetKind = "GROUP";
        n.groupId = g.groupId();
        n.memberCodes = g.memberCodesJson();
        n.address = g.displayName();
        n.unit = "";
        n.lastSeen = now;
        n.ycbj = Ycbj.NOT_APPLICABLE;
        n.backfilled = replaying;
        n.meta = buildMeta(g);
        closedFrame.remove(g.groupId());
        open.put(g.groupId(), n);
    }

    private void touch(Derived d, LocalDateTime now, FanGroup g) {
        if (now.isAfter(d.lastSeen)) d.lastSeen = now;
        if (!g.displayName().equals(d.address)) {
            d.address = g.displayName();
            d.dirty = true;
        }
        String members = g.memberCodesJson();
        if (!members.equals(d.memberCodes)) {
            d.memberCodes = members;
            d.dirty = true;
        }
    }

    private void close(Derived d, LocalDateTime end, String reason, LocalDateTime frameTime) {
        if (!"GROUP_RECOVERED".equals(reason) && frameTime != null) closedFrame.put(d.groupId, frameTime);
        d.active = false;
        d.end = end.isBefore(d.start) ? d.start : end;
        d.closeReason = reason;
        d.dirty = true;
    }

    private List<Derived> collect(LocalDateTime now) {
        List<Derived> out = new ArrayList<>();
        for (Iterator<Derived> it = open.values().iterator(); it.hasNext();) {
            Derived d = it.next();
            if (d.writtenAt == null && !d.dirty) d.writtenAt = now;
            if (d.active && !d.dirty && !now.isBefore(d.writtenAt.plus(p.heartbeat()))) d.dirty = true;
            if (d.dirty) out.add(d);
            else if (!d.active && now.isAfter(d.end.plus(p.mergeGap()))) it.remove();
        }
        return out;
    }

    private static LocalDateTime latestValueTime(List<Sensor> curMembers) {
        LocalDateTime max = null;
        for (Sensor s : curMembers) {
            if (s != null && s.valueTime() != null && (max == null || s.valueTime().isAfter(max))) max = s.valueTime();
        }
        return max;
    }

    private static String buildMeta(FanGroup g) {
        StringBuilder sb = new StringBuilder("{\"group\":\"");
        sb.append(esc(g.displayName())).append("\",\"kind\":\"").append(g.kind().name()).append("\",\"members\":[");
        for (int i = 0; i < g.realMembers().size(); i++) {
            if (i > 0) sb.append(',');
            Sensor s = g.realMembers().get(i);
            sb.append("{\"code\":\"").append(esc(s.code())).append("\",\"address\":\"").append(esc(s.address())).append("\"}");
        }
        return sb.append("]}").toString();
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 全停防抖观察状态：防单帧 1 分钟冻结误报（要求至少 2 帧且读数时间戳跨度 >= 防抖时长）。 */
    private static final class PendingStop {
        final LocalDateTime firstNow;
        LocalDateTime firstFrameTime;
        LocalDateTime lastFrameTime;
        int distinctFrames;

        PendingStop(LocalDateTime firstNow, LocalDateTime frameTime) {
            this.firstNow = firstNow;
            this.firstFrameTime = frameTime;
            this.lastFrameTime = frameTime;
            this.distinctFrames = frameTime == null ? 0 : 1;
        }

        void observe(LocalDateTime frameTime) {
            if (frameTime == null) return;
            if (firstFrameTime == null) {
                firstFrameTime = frameTime;
                lastFrameTime = frameTime;
                distinctFrames = 1;
            } else if (frameTime.isAfter(lastFrameTime)) {
                lastFrameTime = frameTime;
                distinctFrames++;
            }
        }

        boolean confirmedAcrossFrames(Duration grace) {
            if (grace.isZero()) return true;
            if (distinctFrames < 2 || firstFrameTime == null || lastFrameTime == null) return false;
            return Duration.between(firstFrameTime, lastFrameTime).compareTo(grace) >= 0;
        }
    }
}
