package com.adx.platform;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class PartnerApiController {
    private final InterestService interests;
    private final AdDeliveryService delivery;
    private final JdbcTemplate jdbc;

    public PartnerApiController(InterestService interests, AdDeliveryService delivery,
                                JdbcTemplate jdbc) {
        this.interests = interests;
        this.delivery = delivery;
        this.jdbc = jdbc;
    }

    @PostMapping("/tracking/product-view")
    public Map<String, Object> track(@RequestBody ProductViewRequest request) {
        if (blank(request.eventId()) || blank(request.visitorId()) || blank(request.productRef())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "行为事件参数不完整");
        }
        boolean accepted = interests.recordBrowse(request.eventId().trim(), request.visitorId().trim(),
                request.productRef().trim(), safe(request.productName()), safe(request.category()),
                String.join(",", request.tags() == null ? List.of() : request.tags()),
                request.occurredAt() == null ? Instant.now().toString() : request.occurredAt());
        return Map.of("accepted", true, "duplicate", !accepted,
                "profileTags", interests.effectiveScores(request.visitorId()).keySet());
    }

    @PostMapping("/partner/ads")
    @Transactional
    public Map<String, Object> submitAd(@RequestBody AdSubmitRequest request) {
        Integer approvedMerchant = jdbc.queryForObject("""
                SELECT COUNT(*) FROM members WHERE external_ref=? AND member_type='ECOMMERCE'
                  AND status='APPROVED'
                """, Integer.class, request.merchantRef());
        if (approvedMerchant == null || approvedMerchant == 0) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "电商会员未通过平台审核");
        }
        if (blank(request.title()) || blank(request.landingUrl()) || request.budgetCents() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "广告参数不完整");
        }
        String sourceId = "ECO-" + UUID.randomUUID();
        String now = Instant.now().toString();
        jdbc.update("""
                INSERT INTO ads(source_ad_id,merchant_ref,merchant_name,product_ref,product_name,
                    category,tags,title,description,creative_type,creative_value,landing_url,
                    requested_budget_cents,review_status,submitted_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'PENDING',?)
                """, sourceId, request.merchantRef(), safe(request.merchantName()),
                safe(request.productRef()), safe(request.productName()), safe(request.category()),
                String.join(",", request.tags() == null ? List.of() : request.tags()),
                request.title().trim(), safe(request.description()),
                blank(request.creativeType()) ? "IMAGE" : request.creativeType(),
                safe(request.creativeValue()), request.landingUrl(), request.budgetCents(), now);
        Long adId = jdbc.queryForObject("SELECT id FROM ads WHERE source_ad_id=?", Long.class, sourceId);
        jdbc.update("""
                INSERT INTO campaigns(ad_id,advertiser_member_ref,status,billing_type,bid_cents,
                    total_budget_cents,daily_budget_cents,media_codes,target_tags,category,
                    spent_cents,created_at,updated_at)
                VALUES(?,?,'DRAFT','CPM',2000,?,?,?,?,?,0,?,?)
                """, adId, request.merchantRef(), request.budgetCents(),
                Math.max(10_000, request.budgetCents() / 4),
                "MEDIA-NEWS,MEDIA-FEED,MEDIA-VIDEO",
                String.join(",", request.tags() == null ? List.of() : request.tags()),
                safe(request.category()), now, now);
        return Map.of("adId", "AD-" + adId, "status", "PENDING", "submittedAt", now);
    }

    @GetMapping("/partner/ads/{id}/status")
    public Map<String, Object> adStatus(@PathVariable String id) {
        long numericId;
        try {
            numericId = Long.parseLong(id.replaceAll("[^0-9]", ""));
        } catch (NumberFormatException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "广告编号格式错误");
        }
        Map<String, Object> status = jdbc.query("""
                SELECT a.review_status,c.status campaign_status FROM ads a
                LEFT JOIN campaigns c ON c.ad_id=a.id WHERE a.id=?
                """, rs -> rs.next() ? Map.of(
                        "reviewStatus", rs.getString("review_status"),
                        "campaignStatus", rs.getString("campaign_status") == null
                                ? "DRAFT" : rs.getString("campaign_status"))
                        : null, numericId);
        if (status == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "广告不存在");
        }
        return status;
    }

    @PostMapping("/ads/request")
    public ResponseEntity<AdDeliveryService.DeliveryResult> requestAd(
            @RequestBody AdRequest request) {
        if (blank(request.mediaRef()) || blank(request.slotCode()) || blank(request.visitorId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "广告请求参数不完整");
        }
        AdDeliveryService.DeliveryResult result = delivery.deliver(
                request.mediaRef().trim(), request.slotCode().trim(), request.visitorId().trim());
        return result == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(result);
    }

    @PostMapping("/ads/events")
    public AdDeliveryService.EventResult event(@RequestBody AdEventRequest request) {
        if (blank(request.eventId()) || blank(request.serveToken()) || blank(request.mediaRef())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "广告事件参数不完整");
        }
        return delivery.recordEvent(request.eventId().trim(), request.eventType(),
                request.serveToken().trim(), request.mediaRef().trim(),
                request.occurredAt() == null ? Instant.now().toString() : request.occurredAt());
    }

    @GetMapping("/ads/landing")
    @ResponseBody
    public Map<String, Object> landing(String serveToken) {
        String url = delivery.landingUrl(serveToken);
        if (url == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "投放凭证不存在");
        }
        return Map.of("landingUrl", url);
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("site", "ad-platform", "status", "UP",
                "campaigns", jdbc.queryForObject("SELECT COUNT(*) FROM campaigns", Integer.class));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    public record ProductViewRequest(String eventId, String visitorId, String productRef,
                                     String productName, String category, List<String> tags,
                                     String occurredAt) {
    }

    public record AdSubmitRequest(String merchantRef, String merchantName, String productRef,
                                  String productName, String category, List<String> tags,
                                  String title, String description, String creativeType,
                                  String creativeValue, String landingUrl, int budgetCents,
                                  String submittedAt) {
    }

    public record AdRequest(String mediaRef, String slotCode, String visitorId) {
    }

    public record AdEventRequest(String eventId, String eventType, String serveToken,
                                 String mediaRef, String occurredAt) {
    }
}
