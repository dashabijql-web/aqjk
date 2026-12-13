package com.xkjt.aqjk.screen;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;

/** 每日只读试算、离线批次和归档回放三选一。没有对外上传、改规则或写报警的入口。 */
@Component
public class GasTrial {
    public record Row(String sensorCode, String address, String gas, String kind, String time, String start,
            String observed, double before, double value, Double after, double change, double margin, double threshold,
            boolean equal, Double limit, String original, Double average, String configTime) {}
    public record Batch(String mineCode, String start, String end, boolean unreliable, int rawDays, int statDays,
            long pairs, long triples, long windows, List<Row> rows) {}
    public record View(String mineCode, Batch batch, LocalDate dailyTarget) {}

    private final JsonMapper json;
    private final LocalDb local;
    private final Set<String> configured;
    private final boolean daily;
    private final String table;
    private volatile boolean ready;
    private Thread replay;

    GasTrial(LocalDb local, JsonMapper json, AqjkProperties props, String file) {
        this(local,json,props,file,"");
    }

    GasTrial(LocalDb local, JsonMapper json, AqjkProperties props, String file, String archive) {
        this(local,json,props,file,archive,false);
    }

    @Autowired
    public GasTrial(LocalDb local, JsonMapper json, AqjkProperties props, @Value("${aqjk.review.trial-file:}") String file,
            @Value("${aqjk.review.trial-archive:}") String archive,
            @Value("${aqjk.review.trial-daily:false}") boolean daily) {
        this.daily = daily;
        table = daily ? "gas_trial_daily" : "gas_trial";
        this.local = local;
        this.json = json;
        configured = props.mines().stream().map(AqjkProperties.Mine::code).collect(Collectors.toSet());
        if ((!file.isBlank() && !archive.isBlank()) || daily && (!file.isBlank() || !archive.isBlank()))
            throw new IllegalArgumentException("每日试算、试算批次和原始回放目录只能配置一项");
        ready = !file.isBlank() && load(file);
        if (!archive.isBlank()) {
            // 原始回放耗时较长，给首页采集和查询让路。整批提交前不展示旧数据。
            replay = new Thread(() -> {
                var log = LoggerFactory.getLogger(GasTrial.class);
                try {
                    var batches = GasArchive.replay(Path.of(archive), props.mines());
                    if (Thread.currentThread().isInterrupted()) return;
                    replace(batches);
                    ready = true;
                    log.info("气体回放完成，矿数 {}，候选 {}", batches.size(),batches.stream().mapToInt(b -> b.rows().size()).sum());
                } catch (Exception e) {
                    log.warn("气体回放不可用，已关闭试算展示 {}",e.getClass().getSimpleName());
                }
            }, "gas-trial-replay");
            replay.setDaemon(true);
            replay.start();
        }
    }

    @jakarta.annotation.PreDestroy void stop() throws InterruptedException {
        if (replay != null) {
            replay.interrupt();
            replay.join(5000);
        }
    }

    private boolean load(String file) {
        try {
            var path = Path.of(file);
            if (!path.isAbsolute() || !Files.isRegularFile(path) || Files.size(path) > 32L * 1024 * 1024)
                throw new IllegalArgumentException();
            Batch[] data = json.readerFor(Batch[].class)
                    .with(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(tools.jackson.databind.DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                    .readValue(Files.readAllBytes(path));
            replace(List.of(data));
            return true;
        } catch (Exception e) {
            LoggerFactory.getLogger(GasTrial.class).warn("气体试算批次不可用，已关闭试算展示 {}",e.getClass().getSimpleName());
            return false;
        }
    }

    boolean daily() { return daily; }

    // 启动后复用当天已经整批写入的结果。配置矿有变化时必须重新取数。
    boolean hasDaily(LocalDate end) {
        if (!daily || configured.isEmpty()) return false;
        var saved = local.jdbc().queryForList("SELECT mine_code FROM gas_trial_daily WHERE end_day=?",String.class,end.toString());
        return configured.equals(Set.copyOf(saved));
    }

    void replace(List<Batch> batches) {
        var mines = new HashSet<String>();
        if (batches.isEmpty()) throw new IllegalArgumentException();
        String end = batches.get(0).end();
        for (var b : batches) {
            if (!end.equals(b.end()) || !mines.add(b.mineCode())) throw new IllegalArgumentException();
            validate(b.mineCode(), b, daily ? 1 : 30);
        }
        if (!mines.equals(configured)) throw new IllegalArgumentException();
        local.tx().executeWithoutResult(tx -> {
            if (local.jdbc().queryForObject("SELECT COUNT(*) FROM "+table+" WHERE end_day>?",Integer.class,end) > 0)
                throw new IllegalArgumentException();
            // 事务内清掉配置中已移除的矿，避免下次启动误判为缺矿而重复整批取数。
            if (daily) local.jdbc().update("DELETE FROM gas_trial_daily");
            for (var b : batches) local.jdbc().update("""
                INSERT INTO %s(mine_code,end_day,batch) VALUES(?,?,?)
                ON CONFLICT(mine_code) DO UPDATE SET end_day=excluded.end_day, batch=excluded.batch
                """.formatted(table),b.mineCode(),end,json.writeValueAsString(b));
        });
    }

    private static LocalDateTime time(String text) {
        var t = DbTime.parse(text);
        if (t == null || !DbTime.fmt(t).equals(text)) throw new IllegalArgumentException();
        return t;
    }

    private static boolean finite(double v) { return Double.isFinite(v) && v >= 0; }
    private static boolean near(double x, double y) { return Math.abs(x-y) <= .000002; }

    static boolean unreliable(String mine) { return Set.of("610301006605","620823009201","620823009203").contains(mine); }

    static void validate(String mine, Batch b, int days) {
        var start = LocalDate.parse(b.start()).atStartOfDay();
        var end = LocalDate.parse(b.end()).atStartOfDay();
        if ((days!=1 && days!=30) || !mine.equals(b.mineCode()) || !end.equals(start.plusDays(days)) || b.rawDays()<0 || b.rawDays()>days
                || b.statDays()<0 || b.statDays()>days || b.pairs()<0 || b.triples()<0 || b.windows()<0
                || b.unreliable()!=unreliable(mine))
            throw new IllegalArgumentException();
        var seen = new HashSet<List<String>>();
        for (var r : b.rows()) {
            var at = time(r.time());
            var left = time(r.start());
            var right = time(r.observed());
            if (!r.sensorCode().startsWith(mine) || !seen.add(List.of(r.sensorCode(),r.kind(),r.time()))
                    || at.isBefore(start) || !at.isBefore(end) || time(r.configTime()).isBefore(days==1 ? end.plusMinutes(75) : end)
                    || !Set.of("CH4","CO").contains(r.gas()) || !finite(r.before()) || !finite(r.value())
                    || !finite(r.margin()) || r.limit()!=null && (!finite(r.limit()) || r.limit()==0)
                    || r.threshold() != (r.gas().equals("CO") ? 5 : r.kind().equals("C") ? .05 : .2)
                    || r.margin()<r.threshold() || r.equal()!=(r.margin()==r.threshold())) throw new IllegalArgumentException();
            if (r.after()!=null && !finite(r.after())) throw new IllegalArgumentException();
            boolean valid = switch (r.kind()) {
                case "A" -> b.pairs()>0 && r.limit()!=null && r.value()<r.limit() && r.after()==null
                        && left.isBefore(at) && !left.isBefore(at.minusSeconds(90)) && at.equals(right)
                        && near(r.change(),r.value()-r.before()) && r.change()==r.margin();
                case "B" -> b.triples()>0 && r.after()!=null && r.average()!=null && finite(r.average()) && r.average()<=r.value()
                        && !at.isBefore(left.plusMinutes(5)) && at.isBefore(left.plusMinutes(10)) && right.equals(left.plusMinutes(15))
                        && r.change()==r.margin() && near(r.margin(),r.value()-Math.max(r.before(),r.after()));
                case "C" -> b.windows()>0 && r.after()!=null && left.equals(at.minusHours(6)) && right.equals(at.plusHours(2))
                        && near(r.change(),r.value()-r.before()) && (r.after()-r.before())*r.change()>0
                        && near(r.margin(),Math.min(Math.abs(r.change()),Math.abs(r.after()-r.before())));
                default -> false;
            };
            if (!valid) throw new IllegalArgumentException();
        }
    }

    public View read(AuthorizedMines scope) {
        if (scope.codes().size()!=1) throw new IllegalArgumentException("请指定单矿");
        var mine = scope.codes().iterator().next();
        var target = daily ? dailyEnd(LocalDateTime.now(DbTime.ZONE)).minusDays(1) : null;
        if (!daily && !ready) return new View(mine,null,null);
        var rows = local.jdbc().queryForList("SELECT batch FROM "+table+" WHERE mine_code=?",String.class,mine);
        if (rows.isEmpty()) return new View(mine,null,target);
        var data = json.readValue(rows.get(0),Batch.class);
        validate(mine,data,daily ? 1 : 30);
        return new View(mine,data,target);
    }

    static LocalDate dailyEnd(LocalDateTime now) {
        return now.minusMinutes(75).toLocalDate();
    }
}
