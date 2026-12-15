package com.xkjt.aqjk.screen;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleDbs;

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

    public ScreenCache(OracleDbs oracle, AqjkProperties props, CollectProperties p, DetectProperties detect, LocalDb localDb) {
        this.p = p;
        SensorRules rules = new SensorRules(props.rules());
        DerivedAlarmStore store = new DerivedAlarmStore(localDb, detect.ruleVersion());
        for (OracleDb db : oracle.all()) {
            if (oracle.mines(db.key()).isEmpty()) continue;
            AtomicReference<DbSnapshot> ref = new AtomicReference<>();
            DbCollector c = new DbCollector(db.key(), db.name(), oracle.mines(db.key()),
                    new OracleSource(db, oracle.mines(db.key()), p.alarmWindowDays(),
                            rules.gasTypes(oracle.mines(db.key()).stream().map(m -> m.code()).toList())),
                    rules, p, detect, store, localDb, Clock.systemDefaultZone(),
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

    /** 当前各库主备风机组；只暴露快照状态，不触发 Oracle 查询。 */
    List<FanMonitor.Group> fanGroups() {
        List<FanMonitor.Group> out = new ArrayList<>();
        for (DbCollector c : collectors.values()) out.addAll(c.fanGroups());
        return List.copyOf(out);
    }
}
