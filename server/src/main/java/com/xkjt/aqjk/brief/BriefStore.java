package com.xkjt.aqjk.brief;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.xkjt.aqjk.brief.BriefModels.BriefContent;
import com.xkjt.aqjk.brief.BriefModels.FactsPacket;
import com.xkjt.aqjk.local.LocalDb;

import tools.jackson.databind.json.JsonMapper;

/** E 每日安全简报 SQLite 持久化（对应 LocalSchema V6 daily_brief）。 */
@Repository
public class BriefStore {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public BriefStore(LocalDb db, JsonMapper json) {
        this.jdbc = db.jdbc();
        this.json = json;
    }

    public record StoredBrief(String reportDate, FactsPacket facts, BriefContent brief,
            boolean aiGenerated, String modelName, long publishedAt) {}

    public void save(FactsPacket facts, BriefContent brief, long nowMs) {
        String missing = facts.missingMines() == null ? "" : String.join(",", facts.missingMines());
        jdbc.update("""
                INSERT INTO daily_brief (report_date, facts_json, brief_json, ai_generated, model_name, missing_mines, published_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(report_date) DO UPDATE SET
                  facts_json = excluded.facts_json, brief_json = excluded.brief_json,
                  ai_generated = excluded.ai_generated, model_name = excluded.model_name,
                  missing_mines = excluded.missing_mines, published_at = excluded.published_at""",
                facts.reportDate(), json.writeValueAsString(facts), json.writeValueAsString(brief),
                brief.aiGenerated() ? 1 : 0, brief.modelName(), missing, nowMs, nowMs);
    }

    public Optional<StoredBrief> findByDate(String reportDate) {
        List<StoredBrief> list = jdbc.query(
                "SELECT report_date, facts_json, brief_json, ai_generated, model_name, published_at FROM daily_brief WHERE report_date = ?",
                (rs, i) -> row(rs), reportDate);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    public List<StoredBrief> listRecent(int limit) {
        return jdbc.query(
                "SELECT report_date, facts_json, brief_json, ai_generated, model_name, published_at"
                + " FROM daily_brief ORDER BY report_date DESC LIMIT ?",
                (rs, i) -> row(rs), Math.max(1, Math.min(90, limit)));
    }

    public boolean exists(String reportDate) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM daily_brief WHERE report_date = ?", Integer.class, reportDate);
        return n != null && n > 0;
    }

    private StoredBrief row(ResultSet rs) throws SQLException {
        FactsPacket facts = json.readValue(rs.getString("facts_json"), FactsPacket.class);
        BriefContent brief = json.readValue(rs.getString("brief_json"), BriefContent.class);
        return new StoredBrief(rs.getString("report_date"), facts, brief,
                rs.getInt("ai_generated") == 1, rs.getString("model_name"), rs.getLong("published_at"));
    }
}
