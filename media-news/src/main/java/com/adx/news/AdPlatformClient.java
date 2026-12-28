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

    public IdentityResult loginIdentity(String phone, String password) {
        try {
            IdentityResult result = client.post().uri("/api/identity/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("phone", phone.trim(), "password", password))
                    .retrieve().body(IdentityResult.class);
            if (result == null || result.userUid() == null) return IdentityResult.failed("平台未返回账号");
            return new IdentityResult(true, result.userUid(), result.phone(), result.displayName());
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            return IdentityResult.failed(status == 401 ? "手机号或密码不正确"
                    : status == 403 ? "账号已停用" : "登录失败，请稍后重试");
        } catch (Exception ex) {
            return IdentityResult.failed("广告平台暂时不可达");
        }
    }

    public IdentityResult registerIdentity(String phone, String password, String displayName) {
        try {
            IdentityResult result = client.post().uri("/api/identity/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("phone", phone.trim(), "password", password,
                            "displayName", displayName.trim()))
                    .retrieve().body(IdentityResult.class);
            if (result == null || result.userUid() == null) return IdentityResult.failed("平台未返回账号");
            return new IdentityResult(true, result.userUid(), result.phone(), result.displayName());
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            return IdentityResult.failed(status == 409 ? "该手机号已经注册，请直接登录" : "注册失败，请检查输入");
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

    public record IdentityResult(boolean found, String userUid, String phone, String displayName) {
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
