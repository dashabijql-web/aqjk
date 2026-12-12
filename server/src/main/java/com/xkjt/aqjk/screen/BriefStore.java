package com.xkjt.aqjk.screen;

import java.time.LocalDate;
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

    List<MineDay> scoped(AuthorizedMines am, LocalDate day) {
        var rows = load(am.codes(), day);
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
}
