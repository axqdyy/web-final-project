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
    public static final double MIN_EFFECTIVE_SCORE = 0.05;
    private final JdbcTemplate jdbc;

    public InterestService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean recordBrowse(String eventId, String userUid, String productRef,
                                String productName, String category, String tags, String occurredAt) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM browse_events WHERE event_id=?", Integer.class, eventId);
        if (exists != null && exists > 0) {
            return false;
        }
        jdbc.update("""
                INSERT INTO browse_events(event_id,user_uid,product_ref,product_name,category,
                    tags,occurred_at,received_at)
                VALUES(?,?,?,?,?,?,?,?)
                """, eventId, userUid, productRef, productName, category, tags,
                occurredAt, Instant.now().toString());
        upsert(userUid, category, 2.6);
        Arrays.stream(tags.split(",")).map(String::trim).filter(s -> !s.isBlank())
                .forEach(tag -> upsert(userUid, tag, 1.8));
        return true;
    }

    public void upsert(String userUid, String tag, double increment) {
        String now = Instant.now().toString();
        jdbc.update("""
                INSERT INTO interest_scores(user_uid,tag,score,updated_at)
                VALUES(?,?,?,?)
                ON CONFLICT(user_uid,tag) DO UPDATE SET
                    score=ROUND(interest_scores.score * 0.93 + excluded.score, 4),
                    updated_at=excluded.updated_at
                """, userUid, tag.trim(), increment, now);
    }

    public void setScore(String userUid, String tag, double score) {
        jdbc.update("""
                INSERT INTO interest_scores(user_uid,tag,score,updated_at) VALUES(?,?,?,?)
                ON CONFLICT(user_uid,tag) DO UPDATE SET score=excluded.score,updated_at=excluded.updated_at
                """, userUid, tag.trim(), score, Instant.now().toString());
    }

    public Map<String, Double> effectiveScores(String userUid) {
        Map<String, Double> result = new LinkedHashMap<>();
        jdbc.query("SELECT tag,score,updated_at FROM interest_scores WHERE user_uid=? ORDER BY score DESC",
                rs -> {
                    double ageDays = Math.max(0, Duration.between(
                            Instant.parse(rs.getString("updated_at")), Instant.now()).toHours() / 24.0);
                    double decay = Math.exp(-ageDays / 30.0);
                    result.put(rs.getString("tag"), rs.getDouble("score") * decay);
                }, userUid);
        return result;
    }

    public boolean hasEffectiveProfile(String userUid) {
        return effectiveScores(userUid).values().stream()
                .anyMatch(score -> score >= MIN_EFFECTIVE_SCORE);
    }

    public List<InterestRow> profiles() {
        return jdbc.query("""
                SELECT user_uid,tag,score,updated_at FROM interest_scores
                ORDER BY user_uid,score DESC
                """, (rs, i) -> new InterestRow(rs.getString("user_uid"), rs.getString("tag"),
                rs.getDouble("score"), rs.getString("updated_at")));
    }

    public void delete(String userUid, String tag) {
        jdbc.update("DELETE FROM interest_scores WHERE user_uid=? AND tag=?", userUid, tag);
    }

    public record InterestRow(String userUid, String tag, double score, String updatedAt) {
    }
}
