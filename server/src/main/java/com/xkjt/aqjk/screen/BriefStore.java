package com.xkjt.aqjk.screen;

import java.time.LocalDate;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.BriefFacts.MineDay;

@Component
class BriefStore {
    private final LocalDb local;
    private final JsonMapper json;

    BriefStore(LocalDb local, JsonMapper json) {
        this.local = local;
        this.json = json;
    }

    // 报告日的取数结果一旦保存就冻结，重试只补缺矿。不同范围取到的是同一份事实。
    void save(MineDay row) {
        BriefFacts.combine(List.of(row));
        local.jdbc().update("INSERT INTO brief_mine_day(day,mine_code,facts) VALUES(?,?,?) ON CONFLICT DO NOTHING",
                row.date(), row.code(), json.writeValueAsString(row));
    }

    List<BriefFacts.FanStop> fanStops(String db, String mine, LocalDate day, String name) {
        String from = day.toString() + " 00:00:00";
        String to = day.plusDays(1).toString() + " 00:00:00";
        return local.jdbc().query("SELECT source_kind,address,start_time,end_time,group_id FROM derived_alarm "
                + "WHERE db_key=? AND mine_code=? AND source_kind IN ('PAIR_LOCAL_FAN','PAIR_MAIN_FAN') "
                + "AND start_time < ? AND (end_time IS NULL OR end_time >= ?)", (rs, i) -> {
                    String start = rs.getString(3), end = rs.getString(4);
                    Long minutes = end == null ? null : Math.max(0, Duration.between(com.xkjt.aqjk.oracle.DbTime.parse(start), com.xkjt.aqjk.oracle.DbTime.parse(end)).toMinutes());
                    return new BriefFacts.FanStop(mine, name, rs.getString(1), rs.getString(2), start, end, minutes, rs.getString(5));
                }, db, mine, to, from);
    }

    List<MineDay> scoped(AuthorizedMines am, LocalDate day) {
        return scoped(am, day, am.codes());
    }

    List<MineDay> scoped(AuthorizedMines am, LocalDate day, Set<String> published) {
        var codes = new java.util.HashSet<>(am.codes());
        codes.retainAll(published);
        var rows = load(codes, day);
        for (var m : rows) if (!am.byDb().getOrDefault(m.db(), List.of()).contains(m.code()))
            throw new IllegalStateException("简报来源库不匹配");
        return rows;
    }

    List<MineDay> load(Set<String> codes, LocalDate day) {
        if (codes.isEmpty()) return List.of();
        String args = String.join(",", Collections.nCopies(codes.size(), "?"));
        return local.jdbc().query("SELECT mine_code,facts FROM brief_mine_day WHERE day=? AND mine_code IN (" + args + ") ORDER BY mine_code",
                ps -> {
                    int i = 1;
                    ps.setString(i++, day.toString());
                    for (String code : codes) ps.setString(i++, code);
                }, (rs,i) -> {
                    var row = json.readValue(rs.getString(2), MineDay.class);
                    if (!rs.getString(1).equals(row.code()) || !day.toString().equals(row.date()))
                        throw new IllegalStateException("简报内容与索引不一致");
                    return row;
                });
    }

    record State(long next, int dataAttempts, int modelAttempts, Long published, String scope, String draft) {
        static final State NEW = new State(0, 0, 0, null, null, null);
        Set<String> publishedCodes() {
            return published == null || scope == null || scope.isEmpty() ? Set.of() : Set.of(scope.split(","));
        }
    }

    State state(LocalDate day) {
        return local.jdbc().query("SELECT * FROM daily_brief WHERE day=?", (rs,i) -> new State(rs.getLong("next_ms"),
                rs.getInt("data_attempts"), rs.getInt("model_attempts"), rs.getObject("published_ms") == null ? null : rs.getLong("published_ms"),
                rs.getString("scope"), rs.getString("draft")), day.toString()).stream().findFirst().orElse(State.NEW);
    }

    static String scope(Set<String> codes) { return String.join(",", codes.stream().sorted().toList()); }

    void record(LocalDate day, long next, int dataAttempts, int modelAttempts, Long published,
            Set<String> codes, BriefModel.Draft draft) {
        local.jdbc().update("""
            INSERT INTO daily_brief(day,next_ms,data_attempts,model_attempts,published_ms,scope,draft) VALUES(?,?,?,?,?,?,?)
            ON CONFLICT(day) DO UPDATE SET next_ms=excluded.next_ms, data_attempts=excluded.data_attempts,
                model_attempts=excluded.model_attempts, published_ms=excluded.published_ms, scope=excluded.scope, draft=excluded.draft
            WHERE daily_brief.draft IS NULL
            """,day.toString(), next, dataAttempts, modelAttempts, published, scope(codes),
                draft == null ? null : json.writeValueAsString(draft));
    }

    BriefModel.Draft validated(State state, Set<String> codes, BriefWriter.Menu menu) {
        if (state.draft() != null && scope(codes).equals(state.scope())) {
            var draft = json.readValue(state.draft(), BriefModel.Draft.class);
            if (BriefWriter.check(menu, draft.text()) == null) return draft;
        }
        return new BriefModel.Draft(BriefWriter.template(menu), false);
    }

    List<String> days(AuthorizedMines am, LocalDate latest) {
        if (am.codes().isEmpty()) return List.of();
        var args = String.join(",", Collections.nCopies(am.codes().size(), "?"));
        return local.jdbc().query("SELECT DISTINCT d.day FROM daily_brief d JOIN brief_mine_day m ON d.day=m.day "
                + "WHERE d.published_ms IS NOT NULL AND d.day BETWEEN ? AND ? AND m.mine_code IN (" + args + ") "
                + "AND instr(',' || d.scope || ',', ',' || m.mine_code || ',') > 0 ORDER BY d.day DESC",
                ps -> {
                    ps.setString(1, latest.minusDays(29).toString());
                    ps.setString(2, latest.toString());
                    int i = 3;
                    for (String code : am.codes()) ps.setString(i++,code);
                },(rs,i) -> rs.getString(1));
    }
}
