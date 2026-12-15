package com.xkjt.aqjk.anomaly;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.xkjt.aqjk.anomaly.AnomalyEngine.Finding;
import com.xkjt.aqjk.anomaly.AnomalyStore.StoredFinding;
import com.xkjt.aqjk.anomaly.AnomalyStore.StoredMutation;
import com.xkjt.aqjk.anomaly.GasMutationEngine.MaskWindow;
import com.xkjt.aqjk.anomaly.GasMutationEngine.MutationHit;
import com.xkjt.aqjk.anomaly.GasMutationEngine.RawSample;
import com.xkjt.aqjk.anomaly.GasMutationEngine.SensorContext;
import com.xkjt.aqjk.anomaly.GasMutationEngine.StatSample;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.drill.DrillOraclePort;
import com.xkjt.aqjk.drill.HistorySampler;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.CollectProperties;
import com.xkjt.aqjk.screen.DbSnapshot;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.Rows;
import com.xkjt.aqjk.screen.ScreenCache;
import com.xkjt.aqjk.screen.SensorKind;

/**
 * F 异常发现定时巡检与查询服务，以及 F0 突变试算隔离查询服务。
 * 定时巡检只读 {@link ScreenCache} 内存快照，不增加任何 Oracle 压力。
 */
@Service
public class AnomalyService {

    private static final Logger log = LoggerFactory.getLogger(AnomalyService.class);

    private final ScreenCache cache;
    private final AnomalyStore store;
    private final DrillOraclePort oracle;
    private final AnomalyProperties props;
    private final CollectProperties collectProps;
    private final AnomalyEngine engine;
    private final Map<String, Mine> mineMeta = new HashMap<>();

    public AnomalyService(ScreenCache cache, AnomalyStore store, DrillOraclePort oracle, AnomalyProperties props,
            CollectProperties collectProps, AqjkProperties aqjkProps) {
        this.cache = cache;
        this.store = store;
        this.oracle = oracle;
        this.props = props;
        this.collectProps = collectProps;
        this.engine = new AnomalyEngine(props, cache.rules());
        if (aqjkProps.mines() != null) aqjkProps.mines().forEach(m -> mineMeta.put(m.code(), m));
    }

    public record AnomalyItem(long id, String uid, String mine, String mineName, String region,
            String sensor, String address, String rule, String ruleName, String severity,
            String title, String detail, Double metricValue, String metricUnit, String occurredAt) {}

    public record AnomalyListView(int total, int highCount, int mediumCount, List<AnomalyItem> items) {}

    public record MutationItem(long id, String uid, String mine, String mineName, String sensor,
            String sensorType, String address, String gasKind, String type, String typeName,
            String eventTime, double baselineVal, double peakVal, double deltaVal, Double alarmLimit,
            boolean statUnreliable, String detail) {}

    public record MutationListView(boolean trialOnly, String ruleVersion, boolean mineStatUnreliable,
            int total, List<MutationItem> items) {}

    /** 每 5 分钟扫一次内存快照，刷新 SQLite 中的活跃异常线索（纯内存计算，零 Oracle 查库；开机 15 秒后即跑首轮）。 */
    @Scheduled(fixedDelay = 300_000L, initialDelay = 15_000L)
    public void scheduledEvaluate() {
        if (!props.enabled() || !collectProps.enabled()) return;
        evaluateAllNow();
    }

    /**
     * 每 2 小时礼貌只读扫描一次三库近 48 小时甲烷/CO 5 分钟统计与显著波动测点原始读数，刷新 F0 试算结果（严守只读、分块限流）。
     * 开机 40 秒后执行首轮，确保单矿页「突变试算」页签上线即可见真实数据且完全独立于正式报警。
     */
    @Scheduled(fixedDelay = 7_200_000L, initialDelay = 40_000L)
    public void scheduledMutationScan() {
        if (!props.enabled() || !collectProps.enabled()) return;
        runMutationScanNow(48);
    }

    public int runMutationScanNow(int windowHours) {
        List<DbSnapshot> snaps = cache.internalSnapshots();
        if (snaps.isEmpty()) return 0;
        List<MutationHit> allHits = new ArrayList<>();
        List<String> scannedMines = new ArrayList<>();
        LocalDateTime overallFrom = null, overallTo = null;

        for (DbSnapshot snap : snaps) {
            if (snap.now() == null || snap.mines().isEmpty()) continue;
            LocalDateTime to = snap.now();
            LocalDateTime from = to.minusHours(Math.max(12, windowHours));
            if (overallFrom == null || from.isBefore(overallFrom)) overallFrom = from;
            if (overallTo == null || to.isAfter(overallTo)) overallTo = to;

            // 构建该库环境甲烷/CO 测点上下文及标校/故障屏蔽窗（全部来自内存快照，零额外报警查询）
            Map<String, SensorContext> gasSensors = new HashMap<>();
            Map<String, List<MaskWindow>> masksBySensor = new HashMap<>();
            List<String> mineCodes = new ArrayList<>();
            for (MineFacts mf : snap.mines().values()) {
                if (!mf.realtimeLoaded()) continue;
                mineCodes.add(mf.code());
                for (Rows.Sensor s : mf.pointRows()) {
                    SensorKind kind = cache.rules().envGas(mf.code(), s.type(), s.address());
                    if (kind == SensorKind.CH4 || kind == SensorKind.CO) {
                        gasSensors.put(s.code(), new SensorContext(mf.code(), s.code(), s.type(),
                                s.address() == null ? s.code() : s.address(), kind, s.alarmMax()));
                    }
                }
                if (mf.events() != null) {
                    for (AlarmEvent ev : mf.events()) {
                        if (!gasSensors.containsKey(ev.sensor())) continue;
                        if (Codes.T_OVER.equals(ev.type()) || Codes.T_CUTOFF.equals(ev.type())
                                || Codes.T_CALIBRATE.equals(ev.type()) || Codes.T_BREAK.equals(ev.type())
                                || Codes.T_STATION_POWER.equals(ev.type()) || Codes.T_STATION_DOWN.equals(ev.type())
                                || Codes.T_OVER_RANGE.equals(ev.type())) {
                            LocalDateTime ms = ev.start().minus(GasMutationEngine.MASK_PAD);
                            LocalDateTime rawEnd = ev.end() != null ? ev.end() : (to.isAfter(ev.start()) ? to : ev.start().plusMinutes(30));
                            LocalDateTime me = rawEnd.plus(GasMutationEngine.MASK_PAD);
                            masksBySensor.computeIfAbsent(ev.sensor(), k -> new ArrayList<>()).add(new MaskWindow(ms, me));
                        }
                    }
                }
            }
            if (gasSensors.isEmpty() || mineCodes.isEmpty()) continue;
            scannedMines.addAll(mineCodes);

            // 按 6 小时礼貌分块拉取 5 分钟统计（走 STARTTIME 索引）
            Map<String, List<StatSample>> statsBySensor = new HashMap<>();
            LocalDateTime cur = from;
            while (cur.isBefore(to)) {
                LocalDateTime next = cur.plusHours(6);
                if (next.isAfter(to)) next = to;
                try {
                    List<Rows.Stat> rows = oracle.loadGasStats(snap.db(), mineCodes, cur, next);
                    for (Rows.Stat st : rows) {
                        if (!gasSensors.containsKey(st.sensor()) || st.max() == null) continue;
                        double avg = st.avg() != null ? st.avg() : st.max();
                        double min = st.min() != null ? st.min() : avg;
                        LocalDateTime slot = HistorySampler.YUHUA_MINE.equals(st.mine())
                                ? st.start().minusMinutes(5) : st.start();
                        statsBySensor.computeIfAbsent(st.sensor(), k -> new ArrayList<>())
                                .add(new StatSample(slot, st.max(), avg, min));
                    }
                } catch (RuntimeException e) {
                    log.warn("F0 突变试算读取库 {} 统计分块 {} 失败：{}", snap.db(), DbTime.fmt(cur), e.toString());
                }
                cur = next;
            }

            // 执行 B 类（统计尖峰），并挑选近 6 小时有波动的候选点查 A 类原始跳变（已下线 C 类小时均值基线换台阶）
            List<SensorContext> rawCandidates = new ArrayList<>();
            LocalDateTime rawFrom = to.minusHours(6);
            for (var entry : statsBySensor.entrySet()) {
                SensorContext ctx = gasSensors.get(entry.getKey());
                if (ctx == null) continue;
                List<MaskWindow> masks = masksBySensor.getOrDefault(ctx.sensorCode(), List.of());
                List<StatSample> samples = entry.getValue();
                allHits.addAll(GasMutationEngine.detectTypeB(ctx, samples, masks));

                double recentMax = -1, recentMin = Double.MAX_VALUE;
                for (StatSample sp : samples) {
                    if (!sp.slotStart().isBefore(rawFrom)) {
                        if (sp.max() > recentMax) recentMax = sp.max();
                        if (sp.min() < recentMin) recentMin = sp.min();
                    }
                }
                double spread = recentMax - recentMin;
                double minSpread = ctx.gasKind() == SensorKind.CH4 ? 0.15 : 4.0;
                if (recentMax > 0 && spread >= minSpread && rawCandidates.size() < 12) {
                    rawCandidates.add(ctx);
                }
            }

            // A 类：仅对确有明显波动的少量候选测点按 SENSOR_CODE 索引查近 6 小时原始日表
            for (SensorContext ctx : rawCandidates) {
                try {
                    List<HistorySampler.RawPoint> rawPts = oracle.loadRawReadings(snap.db(), ctx.mineCode(), ctx.sensorCode(), rawFrom, to);
                    List<RawSample> rawSamples = new ArrayList<>(rawPts.size());
                    for (HistorySampler.RawPoint rp : rawPts) {
                        if (rp.value() != null) rawSamples.add(new RawSample(rp.time(), rp.value(), rp.status()));
                    }
                    allHits.addAll(GasMutationEngine.detectTypeA(ctx, rawSamples, masksBySensor.getOrDefault(ctx.sensorCode(), List.of())));
                } catch (RuntimeException e) {
                    log.debug("F0 A类扫描测点 {} 跳过：{}", ctx.sensorCode(), e.toString());
                }
            }
        }

        if (overallFrom != null && overallTo != null) {
            store.saveMutationBatch(DbTime.fmt(overallFrom), DbTime.fmt(overallTo),
                    GasMutationEngine.RULE_VERSION, allHits, scannedMines, System.currentTimeMillis());
            log.info("F0 突变试算巡检完成（{} ~ {}，共检出试算样本 {} 条）",
                    DbTime.fmt(overallFrom), DbTime.fmt(overallTo), allHits.size());
        }
        return allHits.size();
    }

    public void evaluateAllNow() {
        long nowMs = System.currentTimeMillis();
        int totalFindings = 0;
        for (DbSnapshot snap : cache.internalSnapshots()) {
            for (MineFacts mf : snap.mines().values()) {
                if (!mf.realtimeLoaded()) continue;
                try {
                    List<Finding> list = engine.evaluateMine(mf, snap.now());
                    store.syncMineFindings(mf.code(), list, nowMs);
                    totalFindings += list.size();
                } catch (RuntimeException e) {
                    log.warn("异常引擎扫描矿 {} 出错：{}", mf.code(), e.toString());
                }
            }
        }
        if (totalFindings > 0) log.debug("F 异常发现本轮共检出活跃线索 {} 条", totalFindings);
    }

    public AnomalyListView listAnomalies(AuthorizedMines scope, String rule, String severity, int limit) {
        List<StoredFinding> rows = store.listActive(scope.codes(), rule, severity, limit);
        int high = 0, med = 0;
        List<AnomalyItem> items = rows.stream().map(this::toItem).toList();
        for (AnomalyItem it : items) {
            if ("HIGH".equals(it.severity())) high++;
            else if ("MEDIUM".equals(it.severity())) med++;
        }
        return new AnomalyListView(items.size(), high, med, items);
    }

    /** 供每日简报 E 使用：取指定矿集合的 Top N 异常线索。 */
    public List<AnomalyItem> topFindingsForBrief(List<String> mines, int limit) {
        return store.listActive(mines, null, null, limit).stream().map(this::toItem).toList();
    }

    /** 单矿 F0 突变试算结果（严格标注 trialOnly=true，与正式报警隔离）。 */
    public MutationListView listMineMutations(AuthorizedMines scope, String mineCode, String type, int limit) {
        if (!scope.contains(mineCode)) throw new IllegalArgumentException("无权访问矿井：" + mineCode);
        List<StoredMutation> rows = store.listMutations(mineCode, type, limit);
        Mine m = mineMeta.get(mineCode);
        String mName = m == null ? mineCode : m.name();
        List<MutationItem> items = rows.stream().map(r -> new MutationItem(
                r.id(), r.hitUid(), r.mineCode(), mName, r.sensorCode(), r.sensorType(), r.address(),
                r.gasKind().name(), r.type().name(), mutationTypeName(r.type()),
                r.eventTime(), r.baselineVal(), r.peakVal(), r.deltaVal(), r.alarmLimit(),
                r.statUnreliable(), r.detail())).toList();
        return new MutationListView(true, GasMutationEngine.RULE_VERSION,
                GasMutationEngine.STAT_UNRELIABLE_MINES.contains(mineCode), items.size(), items);
    }

    private AnomalyItem toItem(StoredFinding f) {
        Mine m = mineMeta.get(f.mineCode());
        return new AnomalyItem(f.id(), f.uid(), f.mineCode(), m == null ? f.mineCode() : m.name(),
                m == null ? "" : m.region(), f.sensorCode(), f.address(), f.rule().name(), ruleName(f.rule()),
                f.severity().name(), f.title(), f.detail(), f.metricValue(), f.metricUnit(), f.occurredAt());
    }

    static String ruleName(AnomalyEngine.RuleCode c) {
        return switch (c) {
            case DEAD_VALUE -> "读数死数";
            case FREQUENT_BREAK -> "频繁断线";
            case REPEATED_OVER -> "反复越限";
            case FAN_STOP_GAS_RISE -> "停扇瓦斯上升";
            case UPLOAD_BLACKOUT -> "数据停传";
            case SINGLE_FAN_LONG_STOP -> "单机长停";
        };
    }

    static String mutationTypeName(GasMutationEngine.MutationType t) {
        return switch (t) {
            case A_JUMP -> "读数突升";
            case B_SPIKE -> "5分钟尖峰";
        };
    }
}
