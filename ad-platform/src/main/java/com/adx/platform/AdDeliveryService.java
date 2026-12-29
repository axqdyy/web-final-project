package com.adx.platform;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

@Service
public class AdDeliveryService {
    private final JdbcTemplate jdbc;
    private final InterestService interests;

    public AdDeliveryService(JdbcTemplate jdbc, InterestService interests) {
        this.jdbc = jdbc;
        this.interests = interests;
    }

    @Transactional
    public DeliveryResult deliver(String mediaRef, String slotCode, String userUid) {
        validateMediaAndSlot(mediaRef, slotCode);
        Map<String, Double> profile = interests.effectiveScores(userUid);
        boolean hasEffectiveProfile = profile.values().stream()
                .anyMatch(score -> score >= InterestService.MIN_EFFECTIVE_SCORE);
        if (!hasEffectiveProfile) {
            return null;
        }
        String now = Instant.now().toString();
        List<Candidate> candidates = jdbc.query("""
                SELECT c.id campaign_id,c.status campaign_status,c.billing_type,c.bid_cents,
                       c.total_budget_cents,c.daily_budget_cents,c.start_at,c.end_at,
                       c.media_codes,c.target_tags,c.category,c.spent_cents,
                       (SELECT COALESCE(SUM(e.cost_cents),0) FROM ad_events e
                         WHERE e.campaign_id=c.id AND substr(e.received_at,1,10)=?) daily_spent,
                       a.id ad_id,a.title,a.description,a.merchant_name,a.creative_type,
                       a.creative_value,a.landing_url,a.product_name
                FROM campaigns c JOIN ads a ON a.id=c.ad_id
                WHERE c.status='RUNNING' AND a.review_status='APPROVED'
                  AND c.spent_cents < c.total_budget_cents
                """, (rs, i) -> new Candidate(
                rs.getLong("campaign_id"), rs.getLong("ad_id"), rs.getString("billing_type"),
                rs.getInt("bid_cents"), rs.getInt("total_budget_cents"),
                rs.getInt("daily_budget_cents"), rs.getString("start_at"), rs.getString("end_at"),
                rs.getString("media_codes"), rs.getString("target_tags"),
                rs.getString("category"), rs.getInt("spent_cents"),
                rs.getInt("daily_spent"), rs.getString("title"),
                rs.getString("description"), rs.getString("merchant_name"),
                rs.getString("creative_type"), rs.getString("creative_value"),
                rs.getString("landing_url"), rs.getString("product_name")),
                Instant.now().toString().substring(0, 10));

        Candidate chosen = candidates.stream()
                .filter(c -> inSchedule(c, now))
                .filter(c -> c.dailySpentCents() < c.dailyBudgetCents())
                .filter(c -> split(c.mediaCodes()).contains(mediaRef))
                .map(c -> new Ranked(c, relevance(c, profile))).max((a, b) -> {
                    int byRelevance = Double.compare(a.relevance(), b.relevance());
                    if (byRelevance != 0) {
                        return byRelevance;
                    }
                    return Integer.compare(a.candidate().bidCents(), b.candidate().bidCents());
                })
                .filter(ranked -> ranked.relevance() > 0)
                .map(Ranked::candidate).orElse(null);
        if (chosen == null) {
            return null;
        }

        String token = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO ad_serves(serve_token,campaign_id,ad_id,media_ref,slot_code,user_uid,served_at)
                VALUES(?,?,?,?,?,?,?)
                """, token, chosen.campaignId(), chosen.adId(), mediaRef, slotCode, userUid, now);
        String matchedTag = bestMatchedTag(chosen, profile);
        return new DeliveryResult(chosen.adId(), chosen.campaignId(), token, chosen.title(),
                chosen.description(), chosen.sponsor(), chosen.creativeType(),
                chosen.creativeValue(), chosen.landingUrl(), chosen.productName(),
                matchedTag == null ? "热门推荐" : matchedTag, chosen.billingType(), chosen.bidCents());
    }

    @Transactional
    public EventResult recordEvent(String eventId, String eventType, String serveToken,
                                   String mediaRef, String occurredAt) {
        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ad_events WHERE event_id=?", Integer.class, eventId);
        if (existing != null && existing > 0) {
            Integer existingCost = jdbc.queryForObject(
                    "SELECT cost_cents FROM ad_events WHERE event_id=?", Integer.class, eventId);
            return new EventResult(true, true, existingCost == null ? 0 : existingCost,
                    "重复事件已忽略");
        }
        if (!"IMPRESSION".equals(eventType) && !"CLICK".equals(eventType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知事件类型");
        }
        ServeView serve = jdbc.query("""
                SELECT s.*,c.bid_cents,c.billing_type,c.total_budget_cents,c.daily_budget_cents,
                       c.spent_cents,a.landing_url
                FROM ad_serves s JOIN campaigns c ON c.id=s.campaign_id
                JOIN ads a ON a.id=s.ad_id WHERE s.serve_token=?
                """, (rs, i) -> new ServeView(rs.getString("serve_token"),
                rs.getLong("campaign_id"), rs.getLong("ad_id"), rs.getString("media_ref"),
                rs.getString("slot_code"), rs.getString("user_uid"), rs.getInt("bid_cents"),
                rs.getString("billing_type"), rs.getInt("total_budget_cents"),
                rs.getInt("daily_budget_cents"), rs.getInt("spent_cents"),
                rs.getString("landing_url")), serveToken).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "投放凭证不存在"));
        if (!serve.mediaRef().equals(mediaRef)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "媒体与投放凭证不匹配");
        }
        Integer duplicateType = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ad_events WHERE serve_token=? AND event_type=?
                """, Integer.class, serveToken, eventType);
        if (duplicateType != null && duplicateType > 0) {
            return new EventResult(true, true, 0, "该投放事件已记录");
        }

        String today = Instant.now().toString().substring(0, 10);
        Integer spentToday = jdbc.queryForObject("""
                SELECT COALESCE(SUM(cost_cents),0) FROM ad_events
                WHERE campaign_id=? AND substr(received_at,1,10)=?
                """, Integer.class, serve.campaignId(), today);
        int requestedCost = switch (eventType) {
            case "CLICK" -> "CPC".equals(serve.billingType()) ? serve.bidCents() : 0;
            case "IMPRESSION" -> "CPM".equals(serve.billingType()) ? serve.bidCents() / 1000 : 0;
            default -> 0;
        };
        int totalRemaining = Math.max(0, serve.totalBudgetCents() - serve.spentCents());
        int dailyRemaining = Math.max(0, serve.dailyBudgetCents() - (spentToday == null ? 0 : spentToday));
        int cost = Math.min(requestedCost, Math.min(totalRemaining, dailyRemaining));
        String receivedAt = Instant.now().toString();
        jdbc.update("""
                INSERT INTO ad_events(event_id,serve_token,campaign_id,ad_id,media_ref,slot_code,
                    user_uid,event_type,cost_cents,occurred_at,received_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """, eventId, serveToken, serve.campaignId(), serve.adId(), mediaRef,
                serve.slotCode(), serve.userUid(), eventType, cost, occurredAt, receivedAt);
        if (cost > 0) {
            jdbc.update("""
                    UPDATE campaigns SET spent_cents=spent_cents+?,
                        status=CASE WHEN spent_cents+? >= total_budget_cents
                                     THEN 'PAUSED' ELSE status END,
                        updated_at=? WHERE id=?
                    """, cost, cost, receivedAt, serve.campaignId());
        }
        return new EventResult(true, false, cost,
                "IMPRESSION".equals(eventType) ? "曝光已结算" : "点击已结算。将跳转商品页");
    }

    public EventResult eventByServeAndType(String serveToken, String eventType) {
        return jdbc.query("""
                SELECT e.event_id,e.cost_cents,e.serve_token,e.event_type,a.landing_url
                FROM ad_events e JOIN ad_serves s ON s.serve_token=e.serve_token
                JOIN ads a ON a.id=e.ad_id
                WHERE e.serve_token=? AND e.event_type=?
                """, rs -> rs.next()
                ? new EventResult(true, true, rs.getInt("cost_cents"), rs.getString("landing_url"))
                : null, serveToken, eventType);
    }

    public String landingUrl(String serveToken) {
        return jdbc.query("""
                SELECT a.landing_url FROM ad_serves s JOIN ads a ON a.id=s.ad_id
                WHERE s.serve_token=?
                """, rs -> rs.next() ? rs.getString(1) : null, serveToken);
    }

    private void validateMediaAndSlot(String mediaRef, String slotCode) {
        Integer valid = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ad_slots s JOIN members m ON m.external_ref=s.media_ref
                WHERE s.media_ref=? AND s.slot_code=? AND s.enabled=1
                  AND m.member_type='MEDIA' AND m.status='APPROVED'
                """, Integer.class, mediaRef, slotCode);
        if (valid == null || valid == 0) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "媒体会员或广告位不可用");
        }
    }

    private boolean inSchedule(Candidate c, String now) {
        return (c.startAt() == null || c.startAt().compareTo(now) <= 0)
                && (c.endAt() == null || c.endAt().compareTo(now) >= 0);
    }

    private double relevance(Candidate c, Map<String, Double> profile) {
        double score = profile.getOrDefault(c.category(), 0.0) * 1.35;
        for (String tag : splitNullable(c.targetTags())) {
            score += profile.getOrDefault(tag, 0.0);
        }
        // Tiny creative preference only breaks ties between relevant campaigns.
        if (score > 0 && c.creativeType().equals("VIDEO")) {
            score += ThreadLocalRandom.current().nextDouble(0, 0.01);
        }
        return score;
    }

    private String bestMatchedTag(Candidate c, Map<String, Double> profile) {
        return splitNullable(c.targetTags()).stream()
                .filter(profile::containsKey)
                .max((a, b) -> Double.compare(profile.get(a), profile.get(b))).orElse(null);
    }

    private List<String> split(String raw) {
        return Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isBlank()).toList();
    }

    private List<String> splitNullable(String raw) {
        return raw == null ? List.of() : split(raw);
    }

    public record DeliveryResult(long adId, long campaignId, String serveToken, String title,
                                 String description, String sponsor, String creativeType,
                                 String creativeValue, String landingUrl, String productName,
                                 String matchedTag, String billingType, int bidCents) {
    }

    public record EventResult(boolean accepted, boolean duplicate, int costCents, String message) {
    }

    private record Candidate(long campaignId, long adId, String billingType, int bidCents,
                             int totalBudgetCents, int dailyBudgetCents, String startAt,
                             String endAt, String mediaCodes, String targetTags, String category,
                             int spentCents, int dailySpentCents, String title,
                             String description, String sponsor,
                             String creativeType, String creativeValue, String landingUrl,
                             String productName) {
    }

    private record Ranked(Candidate candidate, double relevance) {
    }

    private record ServeView(String serveToken, long campaignId, long adId, String mediaRef,
                             String slotCode, String userUid, int bidCents, String billingType,
                             int totalBudgetCents, int dailyBudgetCents, int spentCents,
                             String landingUrl) {
    }
}
