package com.xkjt.aqjk.screen;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleDbs;
import com.xkjt.aqjk.screen.Rows.Sensor;

/**
 * 首页数据的内存缓存（A3）：三个库各一个采集器，各自的最新快照放在 {@link AtomicReference} 里，整份替换。
 * 页面上看的人再多也只读这里，不加库的负担；一个库出错只影响它自己那份快照。
 *
 * <p>快照里是全部矿的数据，<b>只在本包里拿得到</b>（{@link #snapshots()} 包内可见）：接口（A4）必须先按账号能看的矿挑出来再给出去。
 */
@Component
public class ScreenCache {

    private static final Logger log = LoggerFactory.getLogger(ScreenCache.class);

    private final Map<String, AtomicReference<DbSnapshot>> snaps = new LinkedHashMap<>();
    private final Map<String, DbCollector> collectors = new LinkedHashMap<>();
    private final Map<String, OracleDb> dbs = new LinkedHashMap<>();
    private final CollectProperties p;
    private final SensorRules rules;
    private final DerivedAlarmStore derivedStore;

    public ScreenCache(OracleDbs oracle, AqjkProperties props, CollectProperties p, DetectProperties detect, LocalDb localDb) {
        this.p = p;
        this.rules = new SensorRules(props.rules());
        this.derivedStore = new DerivedAlarmStore(localDb, detect.ruleVersion());
        MineRecoveryStore recoveryStore = new MineRecoveryStore(localDb);
        for (OracleDb db : oracle.all()) {
            if (oracle.mines(db.key()).isEmpty()) continue;
            AtomicReference<DbSnapshot> ref = new AtomicReference<>();
            DbCollector c = new DbCollector(db.key(), db.name(), oracle.mines(db.key()),
                    new OracleSource(db, oracle.mines(db.key()), p.alarmWindowDays(),
                            rules.gasTypes(oracle.mines(db.key()).stream().map(m -> m.code()).toList())),
                    rules, p, detect, derivedStore, recoveryStore, Clock.systemDefaultZone(),
                    db.collector(), ref::set);
            ref.set(c.empty());
            snaps.put(db.key(), ref);
            collectors.put(db.key(), c);
            dbs.put(db.key(), db);
        }
    }

    /** 排在 OracleDbs.start（载入表名单）后面：同一个采集线程先进先出，第一轮实时开始时表名单已经查过一次。 */
    @EventListener(ApplicationReadyEvent.class)
    @Order(10)
    public void start() {
        if (!p.enabled()) {
            log.info("aqjk.collect.enabled=false：不采集");
            return;
        }
        collectors.forEach((key, c) -> {
            OracleDb db = dbs.get(key);
            db.scheduleCollect("实时", Duration.ZERO, p.realtimeInterval(), c::realtimeCycle);
            db.scheduleCollect("5 分钟统计", Duration.ofSeconds(3), p.statsInterval(), c::statsCycle);
            db.scheduleCollect("报警对账", p.alarmReconcile(), p.alarmReconcile(), c::reconcile);
        });
        log.info("开始采集：{}", collectors.keySet());
    }

    /** 三个库此刻的快照（顺序 xj、sg、tg）。包内可见：给出去之前必须按账号的矿过滤。 */
    List<DbSnapshot> snapshots() {
        List<DbSnapshot> out = new ArrayList<>(snaps.size());
        for (AtomicReference<DbSnapshot> r : snaps.values()) out.add(r.get());
        return Collections.unmodifiableList(out);
    }

    /**
     * 按通行证（{@link AuthorizedMines}）裁剪后的各库快照，供下钻查询（D/B/C）、异常引擎（F）与每日简报（E）读取。
     * 只包含通行证允许的矿，不在范围内的矿绝不漏出。
     */
    public List<DbSnapshot> snapshots(AuthorizedMines scope) {
        List<DbSnapshot> out = new ArrayList<>(snaps.size());
        for (AtomicReference<DbSnapshot> r : snaps.values()) {
            DbSnapshot raw = r.get();
            if (raw == null) continue;
            Map<String, MineFacts> allowed = new LinkedHashMap<>();
            raw.mines().forEach((code, facts) -> {
                if (scope.contains(code)) allowed.put(code, facts);
            });
            if (!allowed.isEmpty()) {
                out.add(new DbSnapshot(raw.db(), raw.name(), raw.version(), raw.builtAt(), raw.now(),
                        raw.realtime(), raw.alarms(), raw.reconcile(), raw.stats(), Collections.unmodifiableMap(allowed)));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** 系统内部定时任务（异常引擎 F / 每日简报 E）读取全矿只读快照；对外接口禁止直接调用此方法。 */
    public List<DbSnapshot> internalSnapshots() {
        return snapshots();
    }

    /**
     * 查找某测点真实归属的矿编码（用于 B 测点历史鉴权前置：先从实时缓存定位矿，再向 {@code MineAccessGuard} 申请通行证）。
     * 不返回测点业务内容，防止鉴权前泄露任何业务数据。
     */
    public Optional<String> mineOfSensor(String sensorCode) {
        if (sensorCode == null || sensorCode.isBlank()) return Optional.empty();
        for (AtomicReference<DbSnapshot> r : snaps.values()) {
            DbSnapshot s = r.get();
            if (s == null) continue;
            for (MineFacts mf : s.mines().values()) {
                for (Sensor pt : mf.pointRows()) {
                    if (sensorCode.equals(pt.code())) return Optional.of(mf.code());
                }
            }
        }
        return Optional.empty();
    }

    /** 跨包读取规则引擎实例（与首页采集共用同一份配置）。 */
    public SensorRules rules() {
        return rules;
    }

    /** 查询指定授权矿在 [from, to] 内本机库未对上矿上记录的平台判出报警（供 B/C/E/F 使用）。 */
    public List<AlarmEvent> loadDerivedEvents(AuthorizedMines scope, LocalDateTime from, LocalDateTime to) {
        return derivedStore.loadUnmatchedRange(scope.codes(), from, to, rules).stream()
                .map(RealtimeDetector.Derived::toEvent)
                .toList();
    }

    /** 查询单测点在 [from, to] 内本机库未对上矿上记录的平台判出报警（调用方已通过 AuthorizedMines 鉴权）。 */
    public List<AlarmEvent> loadDerivedEventsForSensor(AuthorizedMines scope, String sensorCode, LocalDateTime from, LocalDateTime to) {
        return derivedStore.overlapping(sensorCode, from, to, rules).stream()
                .filter(d -> d.unmatched() && scope.contains(d.mine))
                .map(RealtimeDetector.Derived::toEvent)
                .toList();
    }

    /** 系统内部（简报 E / 异常 F）按矿列表读取本机库未对上矿上记录的平台判出报警。 */
    public List<AlarmEvent> internalLoadDerivedEvents(List<String> mines, LocalDateTime from, LocalDateTime to) {
        return derivedStore.loadUnmatchedRange(mines, from, to, rules).stream()
                .map(RealtimeDetector.Derived::toEvent)
                .toList();
    }

    /** 查询指定授权矿在 [from, to] 内发生过的局扇 / 主扇同停记录（供风机同停专区使用）。 */
    public List<AlarmEvent> loadPairEvents(AuthorizedMines scope, LocalDateTime from, LocalDateTime to) {
        return derivedStore.loadPairRange(scope.codes(), from, to, rules).stream()
                .map(RealtimeDetector.Derived::toEvent)
                .toList();
    }

    /** 系统内部（每日简报 E）按矿列表查询 [from, to] 内的局扇 / 主扇同停记录。 */
    public List<AlarmEvent> internalLoadPairEvents(List<String> mines, LocalDateTime from, LocalDateTime to) {
        return derivedStore.loadPairRange(mines, from, to, rules).stream()
                .map(RealtimeDetector.Derived::toEvent)
                .toList();
    }
}
