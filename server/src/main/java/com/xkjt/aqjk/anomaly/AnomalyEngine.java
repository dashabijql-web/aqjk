package com.xkjt.aqjk.anomaly;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.FanGroups;
import com.xkjt.aqjk.screen.FanGroups.FanGroup;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.SensorKind;
import com.xkjt.aqjk.screen.SensorRules;
import com.xkjt.aqjk.screen.SensorTypes;

/**
 * F 纯规则设备与数据异常发现引擎（零大模型，全部 5 条确定性规则，秒级复算、结果完全可解释）：
 * <ol>
 * <li><b>DEAD_VALUE（读数长时间不变"死数"）</b>：模拟量持续收到新时间戳但数值纹丝不动超过阈值（甲烷/CO 正常 0.00 基线豁免）；</li>
 * <li><b>FREQUENT_BREAK（频繁断线）</b>：24 小时内同一测点断线（004）去重达阈值；</li>
 * <li><b>REPEATED_OVER（反复超限/断电）</b>：24 小时内同一测点超限/断电（001/002）原始次数达阈值；</li>
 * <li><b>FAN_STOP_GAS_RISE（局扇停后关联甲烷上升）</b>：按配置配对表（默认空，待现场确认），局扇停机后窗口内关联甲烷上升达标；</li>
 * <li><b>UPLOAD_BLACKOUT（矿井/测点突然不上传）</b>：整矿离线或在线矿单个有效测点长时间无新读数。</li>
 * </ol>
 *
 * <p><b>客观口径</b>：所有文案仅陈述客观传感器与传输现象（"断线 N 次""停传 X 小时""数值恒定"），严禁使用"隐瞒、造假、遮挡"等主观指控。
 */
public final class AnomalyEngine {

    public enum RuleCode { DEAD_VALUE, FREQUENT_BREAK, REPEATED_OVER, FAN_STOP_GAS_RISE, UPLOAD_BLACKOUT, SINGLE_FAN_LONG_STOP }
    public enum Severity { HIGH, MEDIUM, LOW }

    public record Finding(String uid, String mineCode, String sensorCode, String address,
            RuleCode rule, Severity severity, String title, String detail,
            Double metricValue, String metricUnit, LocalDateTime occurredAt) {}

    static final class ValueTracker {
        double value;
        LocalDateTime unchangedSince;
        LocalDateTime lastSampleAt;
        int sampleCount;

        ValueTracker(double value, LocalDateTime at) {
            this.value = value;
            this.unchangedSince = at;
            this.lastSampleAt = at;
            this.sampleCount = 1;
        }
    }

    static final class FanStopTracker {
        final LocalDateTime stoppedAt;
        final double baselineCh4;

        FanStopTracker(LocalDateTime stoppedAt, double baselineCh4) {
            this.stoppedAt = stoppedAt;
            this.baselineCh4 = baselineCh4;
        }
    }

    private final AnomalyProperties props;
    private final SensorRules rules;
    private final Map<String, ValueTracker> valueTrackers = new ConcurrentHashMap<>();
    private final Map<String, FanStopTracker> fanTrackers = new ConcurrentHashMap<>();
    private final Map<String, LocalDateTime> singleFanTrackers = new ConcurrentHashMap<>();

    public AnomalyEngine(AnomalyProperties props, SensorRules rules) {
        this.props = props;
        this.rules = rules;
    }

    /** 对一座矿的最新内存快照执行 5 条纯规则扫描，返回当前活跃异常线索列表。 */
    public List<Finding> evaluateMine(MineFacts mf, LocalDateTime now) {
        if (!props.enabled() || mf == null || !mf.realtimeLoaded()) return List.of();
        List<Finding> out = new ArrayList<>();
        String dayKey = now.toLocalDate().toString();

        // 规则 5A：整矿突然不上传（离线）
        if (mf.offline()) {
            long mins = mf.lastSeen() == null ? rules.mineOfflineMinutes()
                    : Math.max(rules.mineOfflineMinutes(), Duration.between(mf.lastSeen(), now).toMinutes());
            String uid = "UPLOAD_BLACKOUT|" + mf.code() + "|MINE|" + dayKey;
            out.add(new Finding(uid, mf.code(), null, mf.name() + "全矿",
                    RuleCode.UPLOAD_BLACKOUT, mins >= 60 ? Severity.HIGH : Severity.MEDIUM,
                    mf.name() + "数据上传中断",
                    String.format("%s已连续 %d 分钟未收到新的监控上传数据（最后同步 %s）",
                            mf.name(), mins, mf.lastSeen() == null ? "未知" : DbTime.fmt(mf.lastSeen())),
                    (double) mins, "分钟", mf.lastSeen() != null ? mf.lastSeen() : now));
        }

        Map<String, Sensor> sensorMap = new HashMap<>();
        for (Sensor s : mf.pointRows()) sensorMap.put(s.code(), s);

        // 规则 1（死数） & 规则 5B（单测点停传）
        for (Sensor s : mf.pointRows()) {
            if ((s.status() & Codes.ST_NOT_REAL) != 0) continue;
            if (!mf.offline() && s.valueTime() != null) {
                long staleMins = Duration.between(s.valueTime(), now).toMinutes();
                if (staleMins >= props.stalePointMinutes()) {
                    String uid = "UPLOAD_BLACKOUT|" + s.code() + "|" + dayKey;
                    Severity sev = isGasSensor(mf.code(), s) ? Severity.HIGH : Severity.MEDIUM;
                    out.add(new Finding(uid, mf.code(), s.code(), safeAddr(s),
                            RuleCode.UPLOAD_BLACKOUT, sev,
                            "测点长时间未更新读数",
                            String.format("%s已持续 %d 分钟无新实时读数（最后更新 %s），请排查分站及测点链路",
                                    safeAddr(s), staleMins, DbTime.fmt(s.valueTime())),
                            (double) staleMins, "分钟", s.valueTime()));
                }
            }
            boolean analog = "MN".equals(s.valueType()) || SensorTypes.analog(s.type());
            if (!mf.offline() && analog && s.value() != null && s.valueTime() != null
                    && !s.valueTime().isBefore(now.minusMinutes(rules.onlineWindowMinutes()))) {
                evaluateDeadValue(mf.code(), s, dayKey, out);
            }
        }

        // 规则 2（频繁断线 004） & 规则 3（反复超限/断电 001/002）
        if (mf.alarmsLoaded() && mf.events() != null) {
            LocalDateTime win24h = now.minusHours(24);
            Map<String, List<AlarmEvent>> breaksBySensor = new HashMap<>();
            Map<String, List<AlarmEvent>> oversBySensor = new HashMap<>();
            for (AlarmEvent e : mf.events()) {
                if (e.start().isBefore(win24h)) continue;
                if (Codes.T_BREAK.equals(e.type())) {
                    breaksBySensor.computeIfAbsent(e.sensor(), k -> new ArrayList<>()).add(e);
                } else if ((Codes.T_OVER.equals(e.type()) || Codes.T_CUTOFF.equals(e.type()))
                        && e.level() == Codes.Level.ALARM) {
                    oversBySensor.computeIfAbsent(e.sensor(), k -> new ArrayList<>()).add(e);
                }
            }
            for (var entry : breaksBySensor.entrySet()) {
                List<AlarmEvent> list = entry.getValue();
                int cnt = list.size();
                if (cnt >= props.frequentBreakThreshold()) {
                    AlarmEvent latest = list.stream().max(Comparator.comparing(AlarmEvent::start)).orElseThrow();
                    String addr = latest.address() != null ? latest.address() : entry.getKey();
                    Severity sev = cnt >= props.frequentBreakThreshold() * 3 ? Severity.HIGH : Severity.MEDIUM;
                    out.add(new Finding("FREQUENT_BREAK|" + entry.getKey() + "|" + dayKey,
                            mf.code(), entry.getKey(), addr,
                            RuleCode.FREQUENT_BREAK, sev,
                            String.format("24 小时频繁断线 %d 次", cnt),
                            String.format("%s近 24 小时累计断线 %d 次（最近一次 %s），建议检查线缆接头或分站供电",
                                    addr, cnt, DbTime.fmt(latest.start())),
                            (double) cnt, "次", latest.start()));
                }
            }
            for (var entry : oversBySensor.entrySet()) {
                List<AlarmEvent> list = entry.getValue();
                int cnt = list.stream().mapToInt(AlarmEvent::repeat).sum();
                if (cnt >= props.repeatedOverThreshold()) {
                    AlarmEvent latest = list.stream().max(Comparator.comparing(AlarmEvent::start)).orElseThrow();
                    String addr = latest.address() != null ? latest.address() : entry.getKey();
                    boolean gas = latest.gas() != null;
                    Severity sev = (gas || cnt >= props.repeatedOverThreshold() * 3) ? Severity.HIGH : Severity.MEDIUM;
                    out.add(new Finding("REPEATED_OVER|" + entry.getKey() + "|" + dayKey,
                            mf.code(), entry.getKey(), addr,
                            RuleCode.REPEATED_OVER, sev,
                            String.format("24 小时反复越限 %d 次", cnt),
                            String.format("%s近 24 小时累计触发越限/断电 %d 次（最近一次 %s），建议核查现场工况与报警门限",
                                    addr, cnt, DbTime.fmt(latest.start())),
                            (double) cnt, "次", latest.start()));
                }
            }
        }

        // 规则 4：局扇停后关联甲烷上升
        evaluateFanGasPairs(mf, sensorMap, now, dayKey, out);

        // 规则 6：成对局扇/主扇单台停机超 30 分钟（备机运行顶班，橙色检修提示，不算正式报警）
        evaluateSingleFanLongStop(mf, now, dayKey, out);

        out.sort(Comparator.comparing((Finding f) -> f.severity().ordinal())
                .thenComparing(Finding::occurredAt, Comparator.reverseOrder()));
        return out;
    }

    private void evaluateDeadValue(String mineCode, Sensor s, String dayKey, List<Finding> out) {
        double v = s.value();
        SensorKind gas = rules.envGas(mineCode, s.type(), s.address());
        boolean gasZeroNormal = (gas == SensorKind.CH4 || gas == SensorKind.CO) && Math.abs(v) < 1e-6;
        if (gasZeroNormal) {
            valueTrackers.remove(s.code());
            return;
        }
        ValueTracker tr = valueTrackers.get(s.code());
        if (tr == null) {
            valueTrackers.put(s.code(), new ValueTracker(v, s.valueTime()));
            return;
        }
        if (Math.abs(tr.value - v) > 1e-6) {
            tr.value = v;
            tr.unchangedSince = s.valueTime();
            tr.lastSampleAt = s.valueTime();
            tr.sampleCount = 1;
            return;
        }
        if (s.valueTime().isAfter(tr.lastSampleAt)) {
            tr.lastSampleAt = s.valueTime();
            tr.sampleCount++;
        }
        long stuckMins = Duration.between(tr.unchangedSince, tr.lastSampleAt).toMinutes();
        if (stuckMins >= props.deadValueMinutes() && tr.sampleCount >= 3) {
            String unit = SensorTypes.unit(s.unit(), s.type(), gas);
            String uid = "DEAD_VALUE|" + s.code() + "|" + dayKey;
            Severity sev = gas != null ? Severity.HIGH : Severity.MEDIUM;
            out.add(new Finding(uid, mineCode, s.code(), safeAddr(s),
                    RuleCode.DEAD_VALUE, sev,
                    String.format("读数恒定 %.2f%s 超过 %d 分钟", v, unit, stuckMins),
                    String.format("%s在持续上报期间（累计 %d 次刷新）读数恒定在 %.2f%s 达 %d 分钟，疑似元件卡死或量程异常",
                            safeAddr(s), tr.sampleCount, v, unit, stuckMins),
                    (double) stuckMins, "分钟", tr.lastSampleAt));
        }
    }

    private void evaluateFanGasPairs(MineFacts mf, Map<String, Sensor> sensorMap, LocalDateTime now,
            String dayKey, List<Finding> out) {
        if (props.fanGasPairs() == null || props.fanGasPairs().isEmpty()) return;
        for (AnomalyProperties.FanGasPair pair : props.fanGasPairs()) {
            if (!mf.code().equals(pair.mineCode())) continue;
            Sensor fan = sensorMap.get(pair.fanSensorCode());
            Sensor ch4 = sensorMap.get(pair.ch4SensorCode());
            if (fan == null || ch4 == null || ch4.value() == null) continue;
            boolean stopped = "0".equals(fan.other()) || Codes.T_OVER.equals(fan.warn()) || Codes.T_CUTOFF.equals(fan.warn());
            String key = pair.fanSensorCode() + "->" + pair.ch4SensorCode();
            if (!stopped) {
                fanTrackers.remove(key);
                continue;
            }
            FanStopTracker tr = fanTrackers.computeIfAbsent(key, k -> new FanStopTracker(now, ch4.value()));
            long elapsedMins = Duration.between(tr.stoppedAt, now).toMinutes();
            double delta = ch4.value() - tr.baselineCh4;
            if (elapsedMins <= pair.windowMinutes() && delta >= pair.riseDelta()) {
                String uid = "FAN_STOP_GAS_RISE|" + pair.ch4SensorCode() + "|" + dayKey;
                out.add(new Finding(uid, mf.code(), ch4.code(), safeAddr(ch4),
                        RuleCode.FAN_STOP_GAS_RISE, Severity.HIGH,
                        String.format("局扇停机后关联甲烷上升 +%.2f%%CH4", delta),
                        String.format("%s停机后 %d 分钟内，关联测点%s由 %.2f%% 升至 %.2f%%（增量 +%.2f%%），请立即关注迎头瓦斯积聚风险",
                                safeAddr(fan), Math.max(1, elapsedMins), safeAddr(ch4), tr.baselineCh4, ch4.value(), delta),
                        delta, "%CH4", now));
            }
        }
    }

    private void evaluateSingleFanLongStop(MineFacts mf, LocalDateTime now, String dayKey, List<Finding> out) {
        if (mf.offline() || props.singleFanTimeoutMinutes() <= 0 || mf.pointRows().isEmpty()) return;
        FanGroups.Index idx = FanGroups.build(mf.pointRows(), rules);
        if (idx.pairedGroups().isEmpty()) return;

        Set<String> liveFaultSensors = new HashSet<>();
        if (mf.ongoing() != null) {
            for (LiveAlarm la : mf.ongoing()) {
                if (la.event().level() == Codes.Level.FAULT) liveFaultSensors.add(la.event().sensor());
            }
        }
        Map<String, AlarmEvent> openSuppressed = new HashMap<>();
        if (mf.suppressedEvents() != null) {
            for (AlarmEvent e : mf.suppressedEvents()) {
                if (!e.ended()) {
                    openSuppressed.merge(e.sensor(), e, (a, b) -> b.start().isAfter(a.start()) ? b : a);
                }
            }
        }

        for (FanGroup g : idx.pairedGroups()) {
            List<Sensor> running = new ArrayList<>();
            List<Sensor> stoppedAlarm = new ArrayList<>();
            for (Sensor s : g.realMembers()) {
                if (FanGroups.isReliablyRunning(s, now, rules, liveFaultSensors)) {
                    running.add(s);
                } else if (FanGroups.isReliablyStopped(s, now, rules, liveFaultSensors)) {
                    boolean activeWarn = Codes.T_OVER.equals(s.warn());
                    AlarmEvent sup = openSuppressed.get(s.code());
                    if (activeWarn || (sup != null && !sup.start().isBefore(now.minusHours(24)))) {
                        stoppedAlarm.add(s);
                    }
                }
            }
            if (running.isEmpty() || stoppedAlarm.isEmpty()) {
                singleFanTrackers.remove(g.groupId());
                continue;
            }
            LocalDateTime since = null;
            for (Sensor s : stoppedAlarm) {
                AlarmEvent sup = openSuppressed.get(s.code());
                if (sup != null && !sup.start().isAfter(now)) {
                    if (since == null || sup.start().isBefore(since)) since = sup.start();
                }
            }
            if (since == null) {
                since = singleFanTrackers.computeIfAbsent(g.groupId(), k -> now);
            } else {
                singleFanTrackers.put(g.groupId(), since);
            }
            long mins = Duration.between(since, now).toMinutes();
            if (mins >= props.singleFanTimeoutMinutes()) {
                Sensor primaryStopped = stoppedAlarm.get(0);
                String fanKindLabel = g.kind() == SensorKind.FAN_MAIN ? "主扇" : "局扇";
                String stoppedNames = stoppedAlarm.stream().map(AnomalyEngine::safeAddr).collect(Collectors.joining("、"));
                String runningNames = running.stream().map(AnomalyEngine::safeAddr).collect(Collectors.joining("、"));
                String uid = "SINGLE_FAN_LONG_STOP|" + g.groupId() + "|" + dayKey;
                out.add(new Finding(uid, mf.code(), primaryStopped.code(), g.displayName(),
                        RuleCode.SINGLE_FAN_LONG_STOP, Severity.MEDIUM,
                        String.format("单台%s停机超 %d 分钟（备机运行中）", fanKindLabel, mins),
                        String.format("%s：%s 已持续停机 %d 分钟（%s 起），同组 %s 正在正常运行，已按单机切换规则静默；请及时排查停机风机",
                                g.displayName(), stoppedNames, mins, DbTime.fmt(since), runningNames),
                        (double) mins, "分钟", since));
            }
        }
    }

    private boolean isGasSensor(String mineCode, Sensor s) {
        return rules.envGas(mineCode, s.type(), s.address()) != null;
    }

    private static String safeAddr(Sensor s) {
        return s.address() != null && !s.address().isBlank() ? s.address() : s.code();
    }
}
