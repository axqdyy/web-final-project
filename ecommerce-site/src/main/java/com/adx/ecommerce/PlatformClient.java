package com.adx.ecommerce;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

@Component
public class PlatformClient {
    private final RestClient restClient;
    private final String partnerKey;

    public PlatformClient(RestClient.Builder builder,
                          @Value("${app.platform.base-url}") String platformBaseUrl,
                          @Value("${app.platform.partner-key}") String partnerKey) {
        this.restClient = builder.baseUrl(platformBaseUrl).build();
        this.partnerKey = partnerKey;
    }

    public SyncResult trackProductView(String eventId, String visitorId, long productId,
                                       String productRef, String productName, String category,
                                       List<String> tags, String occurredAt) {
        try {
            Map<String, Object> response = restClient.post()
                    .uri("/api/tracking/product-view")
                    .header("X-Partner-Key", partnerKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "eventId", eventId,
                            "visitorId", visitorId,
                            "productRef", productRef,
                            "productName", productName,
                            "category", category,
                            "tags", tags,
                            "occurredAt", occurredAt))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            return new SyncResult(true, response == null ? "已同步" : "兴趣档案已更新");
        } catch (Exception ex) {
            return new SyncResult(false, concise(ex));
        }
    }

    public SubmitResult submitAd(SubmitAd command) {
        try {
            Map<String, Object> response = restClient.post()
                    .uri("/api/partner/ads")
                    .header("X-Partner-Key", partnerKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.ofEntries(
                            Map.entry("merchantRef", command.merchantRef()),
                            Map.entry("merchantName", command.merchantName()),
                            Map.entry("productRef", command.productRef()),
                            Map.entry("productName", command.productName()),
                            Map.entry("category", command.category()),
                            Map.entry("tags", command.tags()),
                            Map.entry("title", command.title()),
                            Map.entry("description", command.description()),
                            Map.entry("creativeType", command.creativeType()),
                            Map.entry("creativeValue", command.creativeValue()),
                            Map.entry("landingUrl", command.landingUrl()),
                            Map.entry("budgetCents", command.budgetCents()),
                            Map.entry("submittedAt", command.submittedAt())))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            if (response == null || response.get("adId") == null) {
                return new SubmitResult(false, null, "平台未返回广告编号");
            }
            return new SubmitResult(true, String.valueOf(response.get("adId")), "已提交平台审核");
        } catch (Exception ex) {
            return new SubmitResult(false, null, concise(ex));
        }
    }

    public ReviewStatus reviewStatus(String platformAdId) {
        try {
            Map<String, Object> response = restClient.get()
                    .uri("/api/partner/ads/{id}/status", platformAdId)
                    .header("X-Partner-Key", partnerKey)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            if (response == null) {
                return null;
            }
            return new ReviewStatus(String.valueOf(response.get("reviewStatus")),
                    String.valueOf(response.get("campaignStatus")));
        } catch (Exception ex) {
            return null;
        }
    }

    private String concise(Exception ex) {
        String message = ex.getMessage();
        if (message == null) {
            return "广告平台暂时不可达";
        }
        return message.length() > 120 ? message.substring(0, 120) : message;
    }

    public record SyncResult(boolean success, String message) {
    }

    public record SubmitResult(boolean success, String adId, String message) {
    }

    public record ReviewStatus(String reviewStatus, String campaignStatus) {
    }

    public record SubmitAd(String merchantRef, String merchantName, String productRef,
                           String productName, String category, List<String> tags,
                           String title, String description, String creativeType,
                           String creativeValue, String landingUrl, int budgetCents,
                           String submittedAt) {
    }
}
