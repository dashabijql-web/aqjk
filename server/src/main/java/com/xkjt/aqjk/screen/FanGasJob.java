package com.xkjt.aqjk.screen;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDbs;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.screen.FanGasProperties.Link;
import com.xkjt.aqjk.screen.ReviewRules.Finding;

/** 只读已确认关系的局扇矿报和甲烷原始值。独立串行查询，不参与报警判定。 */
@Component
final class FanGasJob {
    private static final Set<String> INTERRUPT = Set.of("004","005","006","007","008");
    private final ScreenCache cache;
    private final OracleDbs oracle;
    private final ReviewStore store;
    private final List<Link> links;
    private final Set<Check> done = new HashSet<>();
    private final Map<Check,Instant> retry = new HashMap<>();
    private final AtomicBoolean running = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "fan-gas-review");
        t.setDaemon(true);
        return t;
    });
    record Check(String db, Link link, LocalDateTime at) {}

    FanGasJob(ScreenCache cache, OracleDbs oracle, ReviewStore store, FanGasProperties props) {
        this.cache = cache;
        this.oracle = oracle;
        this.store = store;
        links = props.links();
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 45000)
    void check() {
        if (links.isEmpty() || !running.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try { run(Instant.now()); }
            catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("局扇矿报复核中断 {}", e.getClass().getSimpleName()); }
            finally { running.set(false); }
        });
    }

    @PreDestroy void stop() { worker.shutdownNow(); }

    void run(Instant now) {
        retry.values().removeIf(deadline -> !deadline.isAfter(now));
        var pending = new ArrayList<Check>();
        for (var db : cache.snapshots()) {
            if (db == null || !ReviewJob.fresh(db.realtime(), now) || !ReviewJob.fresh(db.alarms(), now)) continue;
            done.removeIf(c -> c.db().equals(db.db()) && c.at().isBefore(db.now().minusMinutes(90)));
            for (var link : links) {
                var mine = db.mines().get(link.mine());
                if (mine == null || oracle.mines(db.db()).stream().noneMatch(m -> m.code().equals(link.mine()))) continue;
                for (var at : starts(mine,link,db.now())) {
                    var c = new Check(db.db(),link,at);
                    if (!done.contains(c) && !retry.containsKey(c)) pending.add(c);
                }
            }
        }
        pending.sort(Comparator.comparing(Check::at));
        var failed = new HashSet<String>();
        int budget = 8;
        for (var c : pending) {
            if (failed.contains(c.db())) continue;
            if (budget-- <= 0 || Thread.currentThread().isInterrupted()) break;
            try {
                var window = read(c);
                var result = window == null ? null : window.compare();
                if (result == null) {
                    // 缺表、样本不够或标校遮挡都不能作零升幅。延后复核，给其他点留出查询余量。
                    retry.put(c,now.plusSeconds(600));
                    continue;
                }
                var row = finding(c,result);
                if (row != null) store.save(List.of(row));
                done.add(c);
            } catch (DbException e) {
                failed.add(c.db());
                LoggerFactory.getLogger(getClass()).warn("局扇矿报复核等下轮重试 {} {}",c.db(),e.kind());
            }
        }
    }

    static List<LocalDateTime> starts(MineFacts m, Link link, LocalDateTime now) {
        if (!m.code().equals(link.mine()) || m.offline() || !m.realtimeLoaded() || !m.alarmsLoaded() || m.points() == null) return List.of();
        boolean fan = false, gas = false;
        for (var p : m.points()) {
            if (p.code().equals(link.fan())) fan = !p.analog() && "fanLocal".equals(p.kind()) && link.fanAddress().equals(p.address());
            if (p.code().equals(link.gas())) gas = p.analog() && "ch4".equals(p.kind()) && link.gasAddress().equals(p.address())
                    && ("%".equals(p.unit()) || "%CH4".equalsIgnoreCase(p.unit()));
        }
        if (!fan || !gas) return List.of();
        var blocks = m.events().stream().filter(e -> link.mine().equals(e.mine()) && INTERRUPT.contains(e.type())
                && (link.gas().equals(e.sensor()) || link.fan().equals(e.sensor()))).toList();
        return m.events().stream().filter(e -> e.fromMine() && link.mine().equals(e.mine()) && link.fan().equals(e.sensor())
                && Codes.T_OVER.equals(e.type())).map(AlarmEvent::start).distinct()
                .filter(t -> !t.isBefore(link.confirmedFrom()) && !t.isBefore(now.minusMinutes(90)) && !t.isAfter(now.minusMinutes(25)))
                .filter(t -> blocks.stream().noneMatch(b -> b.start().isBefore(t.plusMinutes(20))
                        && (!b.ended() || b.end() == null || !b.end().isBefore(t.minusMinutes(20)))))
                .toList();
    }

    private FanGasWindow read(Check c) {
        var db = oracle.get(c.db());
        var parts = db.tables().split(Family.SENSOR_MONITOR,c.at().minusMinutes(20),c.at().plusMinutes(20));
        if (parts.isEmpty() || parts.stream().anyMatch(p -> !p.exists())) return null;
        return db.online("局扇矿报复核", session -> {
            var window = new FanGasWindow(c.at());
            for (var p : parts) session.named("局扇关联甲烷日表").each(PointHistory.RAW.formatted(p.table().name()), rs -> {
                int status = rs.getInt(2);
                Integer state = rs.wasNull() ? null : status;
                window.add(DbTime.parse(rs.getString(1)),state,OracleSource.parse(rs.getString(3)));
            },c.link().mine(),c.link().gas(),p.from(),p.to());
            return window;
        });
    }

    static Finding finding(Check c, FanGasWindow.Change change) {
        var link = c.link();
        if (change == null || change.rise() < link.rise()) return null;
        return new Finding(link.mine(),link.gas(),link.gasAddress(),"FAN_GAS",c.at(),c.at().plusMinutes(5),change.rise(),
                "局扇矿报（" + link.fanAddress() + "）前后各 5 分钟，甲烷从 " + change.before() + "% 升至 " + change.after() + "%（中位数），请核实现场动作");
    }
}
