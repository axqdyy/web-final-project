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

    public IdentityResult loginConsumer(String phone, String password) {
        return identityCall("/api/identity/login", Map.of(
                "phone", phone, "password", password));
    }

    public IdentityResult registerConsumer(String phone, String password, String displayName) {
        return identityCall("/api/identity/register", Map.of(
                "phone", phone, "password", password, "displayName", displayName));
    }

    /**
     * 向广告平台登记电商会员。
     *
     * 平台是会员身份的权威源，商家编号由平台生成后返回，
     * 电商站只保存这个外部标识。这里刻意不上传本站的商家账号和密码——
     * 平台不保存任何站点的登录凭据，跨系统只交换业务标识。
     */
    public MerchantResult registerMerchant(String companyName, String contact) {
        try {
            Map<String, Object> response = restClient.post()
                    .uri("/api/partner/merchants")
                    .header("X-Partner-Key", partnerKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "companyName", companyName,
                            "contact", contact == null ? "" : contact))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            if (response == null || response.get("merchantRef") == null) {
                return MerchantResult.failed("广告平台未返回商家编号");
            }
            return new MerchantResult(true, String.valueOf(response.get("merchantRef")),
                    String.valueOf(response.get("status")), "已登记，等待平台审核");
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 409) return MerchantResult.failed("该公司名称已在平台登记，请直接登录");
            if (status == 400) return MerchantResult.failed("公司信息不符合平台要求，请检查后重试");
            return MerchantResult.failed("商家登记失败（HTTP " + status + "），请稍后重试");
        } catch (Exception ex) {
            return MerchantResult.failed(concise(ex));
        }
    }

    /** 只读查询本站商家在平台的会员审核状态，查询失败返回 null，不阻断页面渲染。 */
    public MemberStatus merchantStatus(String merchantRef) {
        try {
            Map<String, Object> response = restClient.get()
                    .uri("/api/partner/merchants/{ref}", merchantRef)
                    .header("X-Partner-Key", partnerKey)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            if (response == null || response.get("status") == null) {
                return null;
            }
            return new MemberStatus(String.valueOf(response.get("merchantRef")),
                    String.valueOf(response.get("name")),
                    String.valueOf(response.get("status")));
        } catch (Exception ex) {
            return null;
        }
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
                    String.valueOf(response.get("phone")),
                    String.valueOf(response.get("displayName")), "成功");
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 409) return IdentityResult.failed("该手机号已经注册");
            if (status == 401) return IdentityResult.failed("手机号或密码不正确");
            if (status == 404) return IdentityResult.failed("没有找到该手机号账号");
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
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 403) {
                return new SubmitResult(false, null, "电商会员尚未通过平台审核，通过后才能提交广告");
            }
            if (status == 400) {
                return new SubmitResult(false, null, "广告信息不完整，请检查标题、素材和预算");
            }
            return new SubmitResult(false, null, "广告平台拒绝了本次提交（HTTP " + status + "）");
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

    public record IdentityResult(boolean success, String userUid, String phone, String displayName, String message) {
        static IdentityResult failed(String message) { return new IdentityResult(false, null, null, null, message); }
    }

    public record SyncResult(boolean success, String message) {
    }

    public record SubmitResult(boolean success, String adId, String message) {
    }

    public record ReviewStatus(String reviewStatus, String campaignStatus) {
    }

    public record MerchantResult(boolean success, String merchantRef, String status, String message) {
        static MerchantResult failed(String message) {
            return new MerchantResult(false, null, null, message);
        }
    }

    public record MemberStatus(String merchantRef, String name, String status) {
        public boolean approved() {
            return "APPROVED".equals(status);
        }
    }

    public record SubmitAd(String merchantRef, String merchantName, String productRef,
                           String productName, String category, List<String> tags,
                           String title, String description, String creativeType,
                           String creativeValue, String landingUrl, int budgetCents,
                           String submittedAt) {
    }
}
