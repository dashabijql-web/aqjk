package com.xkjt.aqjk.screen;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleDbs;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.screen.GasTrial.Batch;
import com.xkjt.aqjk.screen.Rows.Sensor;

/** 每次只算一个已结束的自然日。串行读库，全部配置矿验证通过后一次提交，绝不写告警。 */
@Component
final class GasDailyJob {
    private final GasTrial trial;
    private final OracleDbs oracle;
    private final SensorRules rules;
    private final CollectProperties collect;
    private final DetectProperties detect;
    private final List<String> keys;
    private final AtomicBoolean running = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r,"gas-daily-trial");
        t.setDaemon(true);
        return t;
    });

    GasDailyJob(GasTrial trial, OracleDbs oracle, AqjkProperties props, CollectProperties collect, DetectProperties detect) {
        this.trial = trial;
        this.oracle = oracle;
        this.rules = new SensorRules(props.rules());
        this.keys = props.mines().stream().map(Mine::db).distinct().toList();
        this.collect = collect;
        this.detect = detect;
    }

    @Scheduled(fixedDelay = 7200000, initialDelay = 40000)
    void check() {
        if (!trial.daily() || !collect.enabled() || oracle.all().isEmpty() || !running.compareAndSet(false,true)) return;
        worker.execute(() -> {
            try { run(LocalDateTime.now(DbTime.ZONE)); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (RuntimeException e) {
                LoggerFactory.getLogger(getClass()).warn("每日气体试算未发布，保留上批，下一轮重试 {}",e.getClass().getSimpleName());
            } finally { running.set(false); }
        });
    }

    @PreDestroy void stop() { worker.shutdownNow(); }

    void run(LocalDateTime now) throws InterruptedException {
        LocalDate end = GasTrial.dailyEnd(now);
        if (!trial.daily() || trial.hasDaily(end)) return;
        var batches = new ArrayList<Batch>();
        for (var key : keys) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            batches.addAll(read(oracle.get(key),oracle.mines(key),end));
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        trial.replace(batches);
        LoggerFactory.getLogger(getClass()).info("每日气体试算 {}，矿数 {}，候选 {}",end.minusDays(1),batches.size(),
                batches.stream().mapToInt(b -> b.rows().size()).sum());
    }

    List<Batch> read(OracleDb db, List<Mine> mines, LocalDate end) throws InterruptedException {
        var window = new GasWindow(end,1,mines);
        var codes = mines.stream().map(Mine::code).toList();
        var types = rules.gasTypes(codes);
        var src = new OracleSource(db,mines,collect.alarmWindowDays(),types);
        var rt = src.realtime(null);
        if (rt.now().isBefore(end.atStartOfDay().plusMinutes(75))) throw new IllegalStateException("后沿尚未到齐");
        var sensors = new HashMap<String,Sensor>();
        for (var s : rt.sensors()) {
            var gas = rules.envGas(s.mine(),s.type(),s.address());
            if (gas == null) continue;
            window.point(s.mine(),s.code(),gas.name(),s.address(),s.alarmMax(),s.unit(),DbTime.fmt(rt.now()));
            sensors.put(s.code(),s);
        }
        if (!sensors.values().stream().map(Sensor::mine).collect(java.util.stream.Collectors.toSet()).containsAll(codes))
            throw new IllegalStateException("缺少本矿有效气体测点");
        var book = new AlarmBook();
        book.replaceAll(GasInputs.eventRows(db,mines,window.start,rt.now()));
        var events = book.events(sensors::get,rules);
        var live = new SnapshotBuilder(rules,collect).mineLive(rt.sensors(),events,rt.now(),null,Map.of(),Set.of());
        for (var e : SnapshotBuilder.closeOrphans(events,live.keys(),rt.now(),detect.calibrateStuck())) {
            var point = sensors.get(e.sensor());
            if (point!=null && point.mine().equals(e.mine()))
                window.event(e.sensor(),e.type(),window.seconds(e.start()),window.seconds(e.until(rt.now())));
        }
        // 原始向前 7 小时，统计向前 8 小时。次日首小时完整读完，再加 15 分钟状态遮挡。
        var parts = db.tables().split(Family.SENSOR_MONITOR,window.start.minusHours(7),end.atStartOfDay().plusMinutes(75));
        if (parts.stream().anyMatch(p -> !p.exists()) || db.tables().split(Family.SENSOR_STATISTIC,
                window.start.minusHours(8),end.atStartOfDay().plusHours(1)).stream().anyMatch(p -> !p.exists()))
            throw new IllegalStateException("气体试算分表缺失");
        for (var part : parts) {
            String sql = GasInputs.RAW.formatted(part.table().name(),String.join(",",Collections.nCopies(codes.size(),"?")),
                    String.join(",",Collections.nCopies(types.size(),"?")));
            var extra = GasInputs.adjacentGas(db,part,sensors.keySet());
            var from = DbTime.parse(part.from());
            var stop = DbTime.parse(part.to());
            for (int h = from.isBefore(window.start) ? -8 : window.seconds(from)/3600; h*3600<window.seconds(stop); h++) {
                var hour = window.start.plusHours(h);
                if (h<=24) {
                    for (var r : src.stats(hour,hour.plusHours(1),true)) {
                        var point = sensors.get(r.sensor());
                        if (point==null || !point.mine().equals(r.mine())) continue;
                        var peak = StatDetector.sane(r) ? StatDetector.usableTime(r.maxTime(),r,rt.now()) : null;
                        int t = window.seconds(r.start());
                        window.statistic(r.sensor(),t,r.end()==null ? 0 : window.seconds(r.end())-t,r.min(),r.avg(),r.max(),
                                peak==null ? null : window.seconds(peak),r.maxTime()==null ? null : DbTime.fmt(r.maxTime()));
                    }
                    Thread.sleep(180);
                }
                if (h>=-7) {
                    for (var t=hour; t.isBefore(hour.plusHours(1)) && t.isBefore(stop); t=t.plusMinutes(15)) {
                        for (var r : GasInputs.samples(db,sql,codes,types,t,t.plusMinutes(15))) {
                            if (sensors.containsKey(r.sensor()))
                                window.sample(r.sensor(),window.seconds(r.time()),r.status(),OracleSource.parse(r.value()));
                        }
                        Thread.sleep(220);
                    }
                    for (var r : extra) {
                        int t = window.seconds(r.time());
                        if (t>=h*3600 && t<(h+1)*3600) window.sample(r.sensor(),t,r.status(),OracleSource.parse(r.value()));
                    }
                }
                window.fedHour(h);
            }
        }
        return window.finish();
    }
}
