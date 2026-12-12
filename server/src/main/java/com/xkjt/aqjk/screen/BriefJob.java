package com.xkjt.aqjk.screen;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.xkjt.aqjk.oracle.DbTime;

/** 单线程串行取数、生成。Spring 调度线程只投递，不占采集、复核或监控线程。 */
@Component
class BriefJob {
    private static final Logger log = LoggerFactory.getLogger(BriefJob.class);
    private final ScreenCache cache;
    private final BriefCollector collector;
    private final BriefStore store;
    private final BriefModel model;
    private final boolean enabled;
    private final AtomicBoolean running = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "daily-brief");
        thread.setDaemon(true);
        return thread;
    });

    BriefJob(ScreenCache cache, BriefCollector collector, BriefStore store, BriefModel model, CollectProperties collect) {
        this.cache = cache;
        this.collector = collector;
        this.store = store;
        this.model = model;
        enabled = collect.enabled();
    }

    @Scheduled(cron="0 * * * * *", zone="Asia/Shanghai")
    void check() {
        if (!enabled || !running.compareAndSet(false,true)) return;
        worker.execute(() -> {
            try { run(Instant.now()); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (RuntimeException e) { log.error("简报生成中断 {}", e.getClass().getSimpleName()); }
            finally { running.set(false); }
        });
    }

    @PreDestroy void stop() { worker.shutdownNow(); }

    static LocalDate latest(Instant now) {
        var time = now.atZone(DbTime.ZONE);
        return time.toLocalDate().minusDays(time.toLocalTime().isBefore(LocalTime.of(7,30)) ? 2 : 1);
    }

    void run(Instant now) throws InterruptedException {
        var day = latest(now);
        var state = store.state(day);
        long ms = now.toEpochMilli();
        // 首次安装在早晨 7:30 之前不补造前一份；已有任务可重启接续。
        if (state.draft() != null || state.next() > ms || state.next() == 0 && day.plusDays(2).equals(now.atZone(DbTime.ZONE).toLocalDate())) return;
        var rows = collector.collect(day, cache.snapshots(), now);
        var codes = rows.stream().map(BriefFacts.MineDay::code).collect(Collectors.toSet());
        int data = state.dataAttempts(), attempts = state.modelAttempts();
        long retry = now.plusSeconds(900).toEpochMilli();
        if (!codes.equals(collector.codes())) {
            // 缺矿先补取，三轮后显示可用范围，继续等待缺矿。缺矿时不向模型发送部分事实。
            data++;
            Long partial = state.published();
            if (data > 3 && !codes.isEmpty() && (partial == null || !BriefStore.scope(codes).equals(state.scope())))
                partial = ms;
            store.record(day, retry, data, attempts, partial, codes, null);
            log.warn("简报 {} 第 {} 次取数，已取 {} 矿，共 {} 矿",day,data,codes.size(),collector.codes().size());
            return;
        }
        if (rows.isEmpty()) return;
        var menu = BriefWriter.prepare(rows);
        BriefModel.Draft draft;
        try {
            draft = model.compose(menu);
        } catch (IOException e) {
            attempts++;
            if (attempts <= 3) {
                // 补齐后模型仍在重试时，保留已发布的那一版，避免旧时间配上新数据。
                var publishedCodes = state.published() == null ? codes : state.publishedCodes();
                store.record(day, retry, data, attempts, state.published(), publishedCodes, null);
                log.warn("简报 {} 模型不可用，15 分钟后第 {} 次重试",day,attempts);
                return;
            }
            log.warn("简报 {} 模型重试用尽，发布模板",day);
            draft = new BriefModel.Draft(BriefWriter.template(menu),false);
        }
        store.record(day, 0, data, attempts, ms, codes, draft);
        log.info("简报 {} 已生成，矿数 {}，AI {}",day,codes.size(),draft.ai());
    }
}
