package com.xkjt.aqjk.screen;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.ReviewRules.Finding;

@Component
public class ReviewStore {
    private final LocalDb local;
    public ReviewStore(LocalDb local) { this.local = local; }
    public record Entry(String mineCode, String sensorCode, String address, String rule, String start,
            String observed, double magnitude, String evidence) {}

    static long ms(LocalDateTime time) { return time.atZone(DbTime.ZONE).toInstant().toEpochMilli(); }
    static String time(long ms) { return DbTime.fmt(LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), DbTime.ZONE)); }

    void save(List<Finding> rows) {
        if (rows.isEmpty()) return;
        local.tx().executeWithoutResult(tx -> local.jdbc().batchUpdate("""
            INSERT INTO anomaly_review(mine_code,sensor_code,rule,day_ms,start_ms,observed_ms,address,magnitude,evidence)
              VALUES (?,?,?,?,?,?,?,?,?)
            ON CONFLICT(mine_code,sensor_code,rule,day_ms) DO UPDATE SET
              start_ms=excluded.start_ms, observed_ms=excluded.observed_ms, address=excluded.address,
              magnitude=excluded.magnitude, evidence=excluded.evidence
            WHERE excluded.magnitude>anomaly_review.magnitude OR
              (excluded.magnitude=anomaly_review.magnitude AND excluded.observed_ms>anomaly_review.observed_ms)
            """, rows, 200, (ps,r) -> {
                ps.setString(1, r.mine()); ps.setString(2, r.sensor()); ps.setString(3, r.rule());
                ps.setLong(4, ms(r.observed().toLocalDate().atStartOfDay())); ps.setLong(5, ms(r.start()));
                ps.setLong(6, ms(r.observed())); ps.setString(7, r.address() == null ? "位置未提供" : r.address());
                ps.setDouble(8, r.magnitude()); ps.setString(9, r.evidence());
            }));
    }

    public List<Entry> recent(AuthorizedMines scope, LocalDateTime until) {
        return between(scope.codes(), until.minusDays(7), until);
    }

    List<Entry> between(Set<String> mines, LocalDateTime from, LocalDateTime until) {
        if (mines.isEmpty()) return List.of();
        String binds = String.join(",", Collections.nCopies(mines.size(), "?"));
        return local.jdbc().query("SELECT * FROM anomaly_review WHERE mine_code IN (" + binds + ") AND observed_ms>=?"
                + " AND observed_ms<? ORDER BY observed_ms DESC, mine_code, sensor_code, rule", ps -> {
                    int n = 1;
                    for (String mine : mines) ps.setString(n++, mine);
                    ps.setLong(n++, ms(from)); ps.setLong(n, ms(until));
                }, (rs,i) -> new Entry(rs.getString("mine_code"), rs.getString("sensor_code"), rs.getString("address"),
                        rs.getString("rule"), time(rs.getLong("start_ms")), time(rs.getLong("observed_ms")),
                        rs.getDouble("magnitude"), rs.getString("evidence")));
    }
}
