package com.xkjt.aqjk.screen;

import java.time.Instant;
import java.util.ArrayList;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.config.AqjkProperties;

@Component
class ReviewJob {
    private final ScreenCache cache;
    private final ReviewStore store;
    private final SensorRules rules;
    private final int breaks, overs;
    private final StableReadings stable;

    ReviewJob(ScreenCache cache, ReviewStore store, AqjkProperties props, @Value("${aqjk.review.breaks-hour:5}") int breaks,
            @Value("${aqjk.review.overs-hour:5}") int overs,
            @Value("${aqjk.review.stable-hours:24}") int hours) {
        if (breaks < 2 || overs < 2) throw new IllegalArgumentException("反复次数至少为 2");
        this.cache = cache;
        this.store = store;
        this.rules = new SensorRules(props.rules());
        this.breaks = breaks;
        this.overs = overs;
        this.stable = new StableReadings(java.time.Duration.ofHours(hours));
    }

    static boolean fresh(DbSnapshot.Part part, Instant now) {
        return part.loaded() && part.failsInRow() == 0 && part.okAt() != null && !part.okAt().isBefore(now.minusSeconds(60));
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 15000)
    void poll() {
        var at = Instant.now();
        for (var db : cache.snapshots()) {
            if (db == null) continue;
            if (!fresh(db.realtime(), at) || !fresh(db.alarms(), at)) {
                db.mines().keySet().forEach(stable::reset);
                continue;
            }
            var rows = new ArrayList<ReviewRules.Finding>();
            for (var m : db.mines().values()) {
                rows.addAll(ReviewRules.scan(m, db.now(), rules, breaks, overs));
                rows.addAll(stable.scan(m, db.now()));
            }
            store.save(rows);
        }
    }
}
