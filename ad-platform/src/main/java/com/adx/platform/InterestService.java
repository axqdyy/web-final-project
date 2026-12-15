package com.adx.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class InterestService {
    private final JdbcTemplate jdbc;

    public InterestService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean recordBrowse(String eventId, String visitorId, String productRef,
                                String productName, String category, String tags, String occurredAt) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM browse_events WHERE event_id=?", Integer.class, eventId);
        if (exists != null && exists > 0) {
            return false;
        }
        jdbc.update("""
                INSERT INTO browse_events(event_id,visitor_id,product_ref,product_name,category,
                    tags,occurred_at,received_at)
                VALUES(?,?,?,?,?,?,?,?)
                """, eventId, visitorId, productRef, productName, category, tags,
                occurredAt, Instant.now().toString());
        upsert(visitorId, category, 2.6);
        Arrays.stream(tags.split(",")).map(String::trim).filter(s -> !s.isBlank())
                .forEach(tag -> upsert(visitorId, tag, 1.8));
        return true;
    }

    public void upsert(String visitorId, String tag, double increment) {
        String now = Instant.now().toString();
        jdbc.update("""
                INSERT INTO interest_scores(visitor_id,tag,score,updated_at)
                VALUES(?,?,?,?)
                ON CONFLICT(visitor_id,tag) DO UPDATE SET
                    score=ROUND(interest_scores.score * 0.93 + excluded.score, 4),
                    updated_at=excluded.updated_at
                """, visitorId, tag.trim(), increment, now);
    }

    public void setScore(String visitorId, String tag, double score) {
        jdbc.update("""
                INSERT INTO interest_scores(visitor_id,tag,score,updated_at) VALUES(?,?,?,?)
                ON CONFLICT(visitor_id,tag) DO UPDATE SET score=excluded.score,updated_at=excluded.updated_at
                """, visitorId, tag.trim(), score, Instant.now().toString());
    }

    public Map<String, Double> effectiveScores(String visitorId) {
        Map<String, Double> result = new LinkedHashMap<>();
        jdbc.query("SELECT tag,score,updated_at FROM interest_scores WHERE visitor_id=? ORDER BY score DESC",
                rs -> {
                    double ageDays = Math.max(0, Duration.between(
                            Instant.parse(rs.getString("updated_at")), Instant.now()).toHours() / 24.0);
                    double decay = Math.exp(-ageDays / 30.0);
                    result.put(rs.getString("tag"), rs.getDouble("score") * decay);
                }, visitorId);
        return result;
    }

    public List<InterestRow> profiles() {
        return jdbc.query("""
                SELECT visitor_id,tag,score,updated_at FROM interest_scores
                ORDER BY visitor_id,score DESC
                """, (rs, i) -> new InterestRow(rs.getString("visitor_id"), rs.getString("tag"),
                rs.getDouble("score"), rs.getString("updated_at")));
    }

    public void delete(String visitorId, String tag) {
        jdbc.update("DELETE FROM interest_scores WHERE visitor_id=? AND tag=?", visitorId, tag);
    }

    public record InterestRow(String visitorId, String tag, double score, String updatedAt) {
    }
}
