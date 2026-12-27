package com.adx.news;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;

@Component
public class AdPlatformClient {
    private final RestClient client;
    private final String mediaRef;

    public AdPlatformClient(RestClient.Builder builder,
                            @Value("${app.platform.base-url}") String baseUrl,
                            @Value("${app.platform.partner-key}") String partnerKey,
                            @Value("${app.media-ref}") String mediaRef) {
        this.client = builder.baseUrl(baseUrl)
                .defaultHeader("X-Partner-Key", partnerKey).build();
        this.mediaRef = mediaRef;
    }

    public Ad request(String slotCode, String userUid) {
        try {
            return client.post().uri("/api/ads/request")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("mediaRef", mediaRef, "slotCode", slotCode,
                            "userUid", userUid))
                    .retrieve().body(Ad.class);
        } catch (Exception ex) {
            return null;
        }
    }

    public IdentityResult resolveIdentity(String virtualPhone) {
        try {
            IdentityResult result = client.post().uri("/api/identity/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("virtualPhone", virtualPhone.trim()))
                    .retrieve().body(IdentityResult.class);
            if (result == null || result.userUid() == null) return IdentityResult.failed("平台未返回账号");
            return new IdentityResult(true, result.userUid(), result.virtualPhone(), result.displayName());
        } catch (RestClientResponseException ex) {
            return IdentityResult.failed(ex.getStatusCode().value() == 404
                    ? "平台中没有找到这个虚拟手机号" : "账号查询失败，请稍后重试");
        } catch (Exception ex) {
            return IdentityResult.failed("广告平台暂时不可达");
        }
    }

    public EventResult report(String eventId, String eventType, String serveToken, String occurredAt) {
        try {
            EventResult result = client.post().uri("/api/ads/events")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("eventId", eventId, "eventType", eventType,
                            "serveToken", serveToken, "mediaRef", mediaRef,
                            "occurredAt", occurredAt))
                    .retrieve().body(EventResult.class);
            return result == null ? EventResult.failed() : result;
        } catch (Exception ex) {
            return EventResult.failed();
        }
    }

    public String landingUrl(String serveToken) {
        try {
            Landing result = client.get().uri(uri -> uri.path("/api/ads/landing")
                            .queryParam("serveToken", serveToken).build())
                    .retrieve().body(Landing.class);
            return result == null ? null : result.landingUrl();
        } catch (Exception ex) {
            return null;
        }
    }

    public record IdentityResult(boolean found, String userUid, String virtualPhone, String displayName) {
        static IdentityResult failed(String reason) { return new IdentityResult(false, null, null, reason); }
    }

    public record Ad(long adId, long campaignId, String serveToken, String title,
                     String description, String sponsor, String creativeType,
                     String creativeValue, String landingUrl, String productName,
                     String matchedTag, String billingType, int bidCents) {
    }

    public record EventResult(boolean accepted, boolean duplicate, int costCents,
                              String message) {
        static EventResult failed() {
            return new EventResult(false, false, 0, "平台暂不可达");
        }
    }

    private record Landing(String landingUrl) {
    }
}
