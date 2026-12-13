package com.xkjt.aqjk.anomaly;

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
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.screen.CollectProperties;
import com.xkjt.aqjk.screen.DbSnapshot;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.ScreenCache;

/**
 * F 异常发现定时巡检与查询服务，以及 F0 突变试算隔离查询服务。
 * 定时巡检只读 {@link ScreenCache} 内存快照，不增加任何 Oracle 压力。
 */
@Service
public class AnomalyService {

    private static final Logger log = LoggerFactory.getLogger(AnomalyService.class);

    private final ScreenCache cache;
    private final AnomalyStore store;
    private final AnomalyProperties props;
    private final CollectProperties collectProps;
    private final AnomalyEngine engine;
    private final Map<String, Mine> mineMeta = new HashMap<>();

    public AnomalyService(ScreenCache cache, AnomalyStore store, AnomalyProperties props,
            CollectProperties collectProps, AqjkProperties aqjkProps) {
        this.cache = cache;
        this.store = store;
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

    /** 每 5 分钟扫一次内存快照，刷新 SQLite 中的活跃异常线索（纯内存计算，零 Oracle 查库）。 */
    @Scheduled(fixedDelay = 300_000L, initialDelay = 60_000L)
    public void scheduledEvaluate() {
        if (!props.enabled() || !collectProps.enabled()) return;
        evaluateAllNow();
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
        };
    }

    static String mutationTypeName(GasMutationEngine.MutationType t) {
        return switch (t) {
            case A_JUMP -> "A类 · 瞬时跳变";
            case B_SPIKE -> "B类 · 统计尖峰";
            case C_STEP -> "C类 · 基线换台阶";
        };
    }
}
