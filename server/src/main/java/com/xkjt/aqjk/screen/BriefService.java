package com.xkjt.aqjk.screen;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;

/** 客户端只收到已发布的正文和允许跳转的标识，不回传模型输入或库名。 */
@Component
public class BriefService {
    public record Point(String mineCode, String sensorCode, String text) {}
    public record Report(String date, String published, int mines, int missing, boolean ai, String overview,
            List<Point> points, List<String> attention) {}
    public record View(List<String> dates, String due, Report report) {}
    private final BriefStore store;
    public BriefService(BriefStore store) { this.store = store; }

    public View read(AuthorizedMines scope, String requested, Instant now) {
        var latest = BriefJob.latest(now);
        var dates = store.days(scope, latest);
        String selected = requested == null && !dates.isEmpty() ? dates.get(0) : requested;
        if (selected == null || !dates.contains(selected)) return new View(dates, latest.toString(), null);
        var day = LocalDate.parse(selected);
        var state = store.state(day);
        var rows = store.scoped(scope, day, state.publishedCodes());
        if (state.published() == null || rows.isEmpty()) return new View(dates, latest.toString(), null);
        var menu = BriefWriter.prepare(rows);
        var draft = store.validated(state, scope.codes(), menu);
        var content = draft.text();
        var points = content.points().stream().map(p -> new Point(p.mineCode(), p.sensorCode(), p.text())).toList();
        var report = new Report(selected, ReviewStore.time(state.published()),rows.size(),scope.codes().size()-rows.size(),
                draft.ai(),content.overview(), points, content.attention());
        return new View(dates, latest.toString(), report);
    }
}
