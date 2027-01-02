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

    @PostMapping("/identity/register")
    @Transactional
    public Map<String, Object> register(@RequestBody IdentityRegisterRequest request) {
        String phone = request.phone() == null ? "" : request.phone().trim();
        String password = request.password() == null ? "" : request.password();
        String displayName = safe(request.displayName());
        if (!phone.matches("1\\d{10}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 11 位手机号");
        }
        if (password.length() < 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码至少 6 位");
        }
        if (displayName.isBlank()) displayName = "新用户";
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM consumer_accounts WHERE phone=?", Integer.class, phone);
        if (exists != null && exists > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该手机号已经注册");
        }
        String uid;
        do {
            uid = "USR-" + UUID.randomUUID().toString().substring(0, 10).toUpperCase();
        } while (consumerCount(uid) > 0);
        jdbc.update("""
                INSERT INTO consumer_accounts(user_uid,phone,password_hash,display_name,status,created_at)
                VALUES(?,?,?,?,'ACTIVE',?)
                """, uid, phone, Passwords.hash(password), displayName, Instant.now().toString());
        return identityResponse(uid, phone, displayName);
    }

    @PostMapping("/identity/login")
    public Map<String, Object> login(@RequestBody IdentityLoginRequest request) {
        String phone = request.phone() == null ? "" : request.phone().trim();
        List<IdentityAccount> accounts = jdbc.query("""
                SELECT user_uid,phone,password_hash,display_name,status
                FROM consumer_accounts WHERE phone=?
                """, (rs, i) -> new IdentityAccount(rs.getString("user_uid"),
                rs.getString("phone"), rs.getString("password_hash"),
                rs.getString("display_name"), rs.getString("status")), phone);
        if (accounts.isEmpty() || !Passwords.matches(request.password() == null ? "" : request.password(),
                accounts.getFirst().passwordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "手机号或密码不正确");
        }
        IdentityAccount account = accounts.getFirst();
        if (!"ACTIVE".equals(account.status())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "账号已停用");
        }
        return identityResponse(account.userUid(), account.phone(), account.displayName());
    }

    @PostMapping("/profiles/resolve")
    public Map<String, Object> resolveProfile(@RequestBody ProfileResolveRequest request) {
        String phone = request.phone() == null ? "" : request.phone().trim();
        if (!phone.matches("1\\d{10}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 11 位手机号");
        }
        List<IdentityAccount> accounts = jdbc.query("""
                SELECT user_uid,phone,password_hash,display_name,status
                FROM consumer_accounts WHERE phone=?
                """, (rs, i) -> new IdentityAccount(rs.getString("user_uid"),
                rs.getString("phone"), rs.getString("password_hash"),
                rs.getString("display_name"), rs.getString("status")), phone);
        if (accounts.isEmpty() || !"ACTIVE".equals(accounts.getFirst().status())
                || !interests.hasEffectiveProfile(accounts.getFirst().userUid())) {
            return Map.of("found", false);
        }
        // Read-only lookup for media partners. Never create or modify a consumer account here.
        return Map.of("found", true, "profileUid", accounts.getFirst().userUid());
    }

    @PostMapping("/tracking/product-view")
    public Map<String, Object> track(@RequestBody ProductViewRequest request) {
        if (blank(request.eventId()) || blank(request.userUid()) || blank(request.productRef())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "行为事件参数不完整");
        }
        requireConsumer(request.userUid().trim());
        boolean accepted = interests.recordBrowse(request.eventId().trim(), request.userUid().trim(),
                request.productRef().trim(), safe(request.productName()), safe(request.category()),
                String.join(",", request.tags() == null ? List.of() : request.tags()),
                request.occurredAt() == null ? Instant.now().toString() : request.occurredAt());
        return Map.of("accepted", true, "duplicate", !accepted,
                "profileTags", interests.effectiveScores(request.userUid()).keySet());
    }

    /**
     * 电商会员入驻登记。
     *
     * 只登记"公司主体"，不接收电商站的后台账号和密码——
     * 平台不保存任何站点的登录凭据，这条边界与会员管理页的说明一致。
     * 新会员一律落 PENDING，必须由管理员人工审核通过后才能提交广告。
     */
    @PostMapping("/partner/merchants")
    @Transactional
    public Map<String, Object> registerMerchant(@RequestBody MerchantRegisterRequest request) {
        String companyName = safe(request.companyName());
        String contact = safe(request.contact());
        if (companyName.length() < 2 || companyName.length() > 40) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "公司名称应为 2 到 40 个字符");
        }
        if (contact.length() > 60) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "联系方式过长");
        }
        Integer duplicate = jdbc.queryForObject(
                "SELECT COUNT(*) FROM members WHERE member_type='ECOMMERCE' AND name=?",
                Integer.class, companyName);
        if (duplicate != null && duplicate > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该公司名称已在平台登记");
        }
        String merchantRef = nextMerchantRef();
        String now = Instant.now().toString();
        jdbc.update("""
                INSERT INTO members(external_ref,member_type,name,status,contact,created_at)
                VALUES(?,'ECOMMERCE',?,'PENDING',?,?)
                """, merchantRef, companyName, contact.isBlank() ? null : contact, now);
        return Map.of("merchantRef", merchantRef, "status", "PENDING", "registeredAt", now);
    }

    @GetMapping("/partner/merchants/{ref}")
    public Map<String, Object> merchantStatus(@PathVariable String ref) {
        Map<String, Object> row = jdbc.query("""
                SELECT external_ref,name,status FROM members
                WHERE external_ref=? AND member_type='ECOMMERCE'
                """, rs -> rs.next() ? Map.of(
                        "merchantRef", rs.getString("external_ref"),
                        "name", rs.getString("name"),
                        "status", rs.getString("status")) : null, ref);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "电商会员不存在");
        }
        return row;
    }

    /**
     * 分配下一个电商会员编号。
     * external_ref 有 UNIQUE 约束，且连接池上限为 1（写操作天然串行），
     * 这里仍保留查重循环，兜住极端并发下的编号碰撞。
     */
    private String nextMerchantRef() {
        for (int attempt = 0; attempt < 50; attempt++) {
            Integer max = jdbc.queryForObject("""
                    SELECT COALESCE(MAX(CAST(substr(external_ref,4) AS INTEGER)),0)
                    FROM members WHERE external_ref LIKE 'EM-%'
                    """, Integer.class);
            String ref = "EM-" + String.format("%03d", (max == null ? 0 : max) + 1);
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM members WHERE external_ref=?", Integer.class, ref);
            if (exists == null || exists == 0) {
                return ref;
            }
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "商家编号分配失败，请重试");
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
        if (blank(request.mediaRef()) || blank(request.slotCode()) || blank(request.userUid())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "广告请求参数不完整");
        }
        requireConsumer(request.userUid().trim());
        AdDeliveryService.DeliveryResult result = delivery.deliver(
                request.mediaRef().trim(), request.slotCode().trim(), request.userUid().trim());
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

    private void requireConsumer(String userUid) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM consumer_accounts WHERE user_uid=? AND status='ACTIVE'
                """, Integer.class, userUid);
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户账号不存在或已停用");
        }
    }

    private Integer consumerCount(String userUid) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM consumer_accounts WHERE user_uid=?", Integer.class, userUid);
    }

    private Map<String, Object> identityResponse(String userUid, String phone, String displayName) {
        return Map.of("userUid", userUid, "phone", phone, "displayName", displayName);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    public record IdentityRegisterRequest(String phone, String password, String displayName) {
    }

    public record IdentityLoginRequest(String phone, String password) {
    }

    public record ProfileResolveRequest(String phone) {
    }

    private record IdentityAccount(String userUid, String phone, String passwordHash,
                                   String displayName, String status) {
    }

    public record ProductViewRequest(String eventId, String userUid, String productRef,
                                     String productName, String category, List<String> tags,
                                     String occurredAt) {
    }

    public record MerchantRegisterRequest(String companyName, String contact) {
    }

    public record AdSubmitRequest(String merchantRef, String merchantName, String productRef,
                                  String productName, String category, List<String> tags,
                                  String title, String description, String creativeType,
                                  String creativeValue, String landingUrl, int budgetCents,
                                  String submittedAt) {
    }

    public record AdRequest(String mediaRef, String slotCode, String userUid) {
    }

    public record AdEventRequest(String eventId, String eventType, String serveToken,
                                 String mediaRef, String occurredAt) {
    }
}
