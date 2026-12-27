package com.adx.ecommerce;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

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

    public SyncResult trackProductView(String eventId, String userUid, long productId,
                                       String productRef, String productName, String category,
                                       List<String> tags, String occurredAt) {
        try {
            Map<String, Object> response = restClient.post()
                    .uri("/api/tracking/product-view")
                    .header("X-Partner-Key", partnerKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "eventId", eventId,
                            "userUid", userUid,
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

    public IdentityResult loginConsumer(String virtualPhone, String password) {
        return identityCall("/api/identity/login", Map.of(
                "virtualPhone", virtualPhone, "password", password));
    }

    public IdentityResult registerConsumer(String virtualPhone, String password, String displayName) {
        return identityCall("/api/identity/register", Map.of(
                "virtualPhone", virtualPhone, "password", password, "displayName", displayName));
    }

    public IdentityResult resolveConsumer(String virtualPhone) {
        return identityCall("/api/identity/resolve", Map.of("virtualPhone", virtualPhone));
    }

    private IdentityResult identityCall(String path, Map<String, Object> body) {
        try {
            Map<String, Object> response = restClient.post().uri(path)
                    .header("X-Partner-Key", partnerKey)
                    .contentType(MediaType.APPLICATION_JSON).body(body)
                    .retrieve().body(new ParameterizedTypeReference<>() {
                    });
            if (response == null || response.get("userUid") == null) {
                return IdentityResult.failed("账号平台未返回用户编号");
            }
            return new IdentityResult(true, String.valueOf(response.get("userUid")),
                    String.valueOf(response.get("virtualPhone")),
                    String.valueOf(response.get("displayName")), "成功");
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 409) return IdentityResult.failed("该虚拟手机号已经注册");
            if (status == 401) return IdentityResult.failed("虚拟手机号或密码不正确");
            if (status == 404) return IdentityResult.failed("没有找到该虚拟手机号账号");
            if (status == 403) return IdentityResult.failed("账号已停用");
            return IdentityResult.failed("账号请求失败，请检查输入或稍后重试");
        } catch (Exception ex) {
            return IdentityResult.failed(concise(ex));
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

    public record IdentityResult(boolean success, String userUid, String virtualPhone, String displayName, String message) {
        static IdentityResult failed(String message) { return new IdentityResult(false, null, null, null, message); }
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
