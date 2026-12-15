package com.xkjt.aqjk.screen;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.BriefFacts.Health;
import com.xkjt.aqjk.screen.BriefFacts.MineDay;

@Component
class BriefCollector {
    private static final Logger log = LoggerFactory.getLogger(BriefCollector.class);
    private final HistoryEvents history;
    private final ReviewStore reviews;
    private final BriefStore store;
    private final AlarmTally.Merge merge;
    private final Set<String> codes;

    BriefCollector(HistoryEvents history, ReviewStore reviews, BriefStore store, TallyProperties tally, AqjkProperties props) {
        this.history = history;
        this.reviews = reviews;
        this.store = store;
        this.merge = tally.merge();
        this.codes = props.mines().stream().map(AqjkProperties.Mine::code).collect(Collectors.toUnmodifiableSet());
    }

    Set<String> codes() { return codes; }

    List<MineDay> collect(LocalDate day, List<DbSnapshot> snapshots, Instant at) {
        var done = store.load(codes, day).stream().map(MineDay::code).collect(Collectors.toSet());
        var end = day.plusDays(1).atStartOfDay();
        for (var db : snapshots) {
            if (db == null || !ReviewJob.fresh(db.realtime(), at) || !ReviewJob.fresh(db.alarms(), at) || db.now().isBefore(end)) continue;
            var health = new Health(status(db.realtime(), at, 60), status(db.alarms(), at, 60), status(db.stats(), at, 600),
                    DbTime.fmt(LocalDateTime.ofInstant(at, DbTime.ZONE)));
            for (var mine : db.mines().values()) {
                String code = mine.code();
                if (!codes.contains(code) || done.contains(code) || !mine.alarmsLoaded() || !mine.realtimeLoaded()) continue;
                try {
                    var result = history.daily(db, mine, day);
                    var findings = reviews.between(Set.of(code), day.atStartOfDay(), end);
                    store.save(BriefFacts.mine(day, db.db(), health, mine, result, findings, merge,
                            store.fanStops(db.db(), code, day, mine.name())));
                } catch (DbException e) {
                    log.warn("简报 {} {} 缺历史，等待补取 {}", day, code, e.kind());
                    if (e.kind() != DbException.Kind.SQL) break;
                }
            }
        }
        return store.load(codes, day);
    }

    private static String status(DbSnapshot.Part p, Instant at, long secs) {
        if (!p.loaded() || p.okAt() == null) return "尚未载入";
        if (p.failsInRow() > 0) return "最近读取失败";
        return p.okAt().isBefore(at.minusSeconds(secs)) ? "更新滞后" : "已载入";
    }
}
