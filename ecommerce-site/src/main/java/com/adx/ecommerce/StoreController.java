package com.adx.ecommerce;

import com.adx.ecommerce.MerchantAuthInterceptor.SessionUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Controller
public class StoreController {
    /** 平台侧保留字，避免商家注册出与系统角色混淆的账号名。 */
    private static final Set<String> RESERVED_USERNAMES =
            Set.of("admin", "root", "system", "platform", "api", "null");

    private final JdbcTemplate jdbc;
    private final PlatformClient platform;
    private final MerchantRegistrar registrar;

    public StoreController(JdbcTemplate jdbc, PlatformClient platform, MerchantRegistrar registrar) {
        this.jdbc = jdbc;
        this.platform = platform;
        this.registrar = registrar;
    }

    @GetMapping("/")
    public String home(@RequestParam(required = false) String q,
                       @RequestParam(required = false) String category,
                       HttpServletRequest request, Model model) {
        String sql = "SELECT * FROM products WHERE active=1";
        List<Object> args = new java.util.ArrayList<>();
        if (q != null && !q.isBlank()) {
            sql += " AND (name LIKE ? OR description LIKE ? OR tags LIKE ?)";
            String like = "%" + q.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (category != null && !category.isBlank()) {
            sql += " AND category=?";
            args.add(category);
        }
        sql += " ORDER BY id";
        model.addAttribute("products", jdbc.query(sql, productMapper(), args.toArray()));
        model.addAttribute("categories", jdbc.queryForList(
                "SELECT DISTINCT category FROM products WHERE active=1 ORDER BY category", String.class));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("selectedCategory", category == null ? "" : category);
        addCommon(model, request);
        return "index";
    }

    @GetMapping("/products/{id}")
    public String product(@PathVariable long id, HttpServletRequest request, HttpSession session, Model model) {
        Product product = jdbc.query("SELECT * FROM products WHERE id=? AND active=1",
                productMapper(), id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));

        SessionUser sessionUser = (SessionUser) session.getAttribute("ecoUser");
        if (sessionUser == null || sessionUser.userUid() == null) {
            return "redirect:/login?next=/products/" + id;
        }
        String userUid = sessionUser.userUid();
        String eventId = UUID.randomUUID().toString();
        String occurredAt = Instant.now().toString();
        jdbc.update("""
                INSERT INTO product_views(event_id,user_uid,product_id,sync_status,sync_message,viewed_at)
                VALUES(?,?,?,'PENDING','正在同步',?)
                """, eventId, userUid, product.id(), occurredAt);
        PlatformClient.SyncResult result = syncView(eventId, userUid, product, occurredAt);

        model.addAttribute("product", product);
        model.addAttribute("tagList", splitTags(product.tags()));
        model.addAttribute("syncStatus", result.success() ? "已同步至广告平台" : "本地已记录，将自动重试");
        model.addAttribute("syncMessage", result.message());
        model.addAttribute("userUid", userUid);
        addCommon(model, request);
        return "product";
    }

    @GetMapping("/login")
    public String loginPage(@RequestParam(required = false) String next,
                            HttpServletRequest request, Model model) {
        model.addAttribute("next", next == null ? "" : next);
        addCommon(model, request);
        return "login";
    }

    @PostMapping("/login")
    public String login(@RequestParam String phone, @RequestParam String password,
                        @RequestParam(required = false) String next,
                        HttpSession session, Model model, HttpServletRequest request) {
        PlatformClient.IdentityResult result = platform.loginConsumer(phone.trim(), password);
        if (!result.success()) {
            model.addAttribute("error", result.message());
            model.addAttribute("phone", phone);
            model.addAttribute("next", next == null ? "" : next);
            addCommon(model, request);
            return "login";
        }
        session.setAttribute("ecoUser", new SessionUser(0L, result.phone(),
                result.displayName(), "CUSTOMER", result.userUid()));
        return next != null && next.startsWith("/") ? "redirect:" + next : "redirect:/";
    }

    @GetMapping("/register")
    public String registerPage(@RequestParam(required = false) String next,
                               HttpServletRequest request, Model model) {
        model.addAttribute("next", next == null ? "" : next);
        addCommon(model, request);
        return "register";
    }

    @PostMapping("/register")
    public String register(@RequestParam String phone, @RequestParam String password,
                           @RequestParam String displayName,
                           @RequestParam(required = false) String next,
                           HttpSession session, Model model, HttpServletRequest request) {
        PlatformClient.IdentityResult result = platform.registerConsumer(
                phone.trim(), password, displayName.trim());
        if (!result.success()) {
            model.addAttribute("error", result.message());
            model.addAttribute("phone", phone);
            model.addAttribute("displayName", displayName);
            model.addAttribute("next", next == null ? "" : next);
            addCommon(model, request);
            return "register";
        }
        session.setAttribute("ecoUser", new SessionUser(0L, result.phone(),
                result.displayName(), "CUSTOMER", result.userUid()));
        return "redirect:/";
    }

    @GetMapping("/merchant/login")
    public String merchantLoginPage(Model model) {
        return "merchant-login";
    }

    @PostMapping("/merchant/login")
    public String merchantLogin(@RequestParam String username, @RequestParam String password,
                                HttpSession session, Model model) {
        List<AuthRow> rows = jdbc.query("SELECT id,username,password_hash,display_name,role FROM users WHERE username=?",
                (rs, i) -> new AuthRow(rs.getLong("id"), rs.getString("username"),
                        rs.getString("password_hash"), rs.getString("display_name"),
                        rs.getString("role")), username.trim());
        if (rows.isEmpty() || !Passwords.matches(password, rows.getFirst().passwordHash())
                || !"MERCHANT".equals(rows.getFirst().role())) {
            model.addAttribute("error", "商家账号或密码不正确");
            return "merchant-login";
        }
        AuthRow row = rows.getFirst();
        session.setAttribute("ecoUser",
                new SessionUser(row.id(), row.username(), row.displayName(), row.role(), null));
        return "redirect:/merchant";
    }

    @GetMapping("/merchant/register")
    public String merchantRegisterPage(Model model) {
        return merchantRegisterForm(null, "", "", "", model);
    }

    /**
     * 商家自助入驻。
     *
     * 顺序刻意是"先平台、后本地"：平台是会员身份的权威源。
     * 如果先写本地再调平台，一旦平台调用失败，就会留下一个
     * "本地有账号、平台不认"的孤儿商家——它提交广告永远 403，且无法自愈。
     * 反过来，平台登记成功但本地写库失败，最坏只是平台多一条待审核会员，
     * 管理员看得见、可以驳回，危害小得多。
     */
    @PostMapping("/merchant/register")
    public String merchantRegister(@RequestParam String companyName,
                                   @RequestParam String username,
                                   @RequestParam String password,
                                   @RequestParam(required = false) String contact,
                                   HttpSession session, Model model, RedirectAttributes redirect) {
        String company = companyName == null ? "" : companyName.trim();
        String name = username == null ? "" : username.trim();
        String contactValue = contact == null ? "" : contact.trim();
        String secret = password == null ? "" : password;

        String error = validateMerchantSignup(company, name, secret, contactValue);
        if (error == null && registrar.usernameTaken(name)) {
            error = "该商家账号已被占用，请换一个";
        }
        if (error != null) {
            return merchantRegisterForm(error, company, name, contactValue, model);
        }

        PlatformClient.MerchantResult result = platform.registerMerchant(company, contactValue);
        if (!result.success()) {
            return merchantRegisterForm(result.message(), company, name, contactValue, model);
        }
        if (registrar.merchantRefTaken(result.merchantRef())) {
            return merchantRegisterForm("商家编号 " + result.merchantRef()
                    + " 与本站历史数据冲突，请联系平台管理员", company, name, contactValue, model);
        }

        String displayName = company + "运营";
        long userId;
        try {
            userId = registrar.create(name, secret, displayName, result.merchantRef(), company);
        } catch (RuntimeException ex) {
            return merchantRegisterForm("本地开户失败，平台已登记编号 " + result.merchantRef()
                    + "，请联系管理员处理", company, name, contactValue, model);
        }

        session.setAttribute("ecoUser", new SessionUser(userId, name, displayName, "MERCHANT", null));
        redirect.addFlashAttribute("success", "商家账号已创建，平台会员编号 "
                + result.merchantRef() + " 正在等待审核，审核通过后即可提交广告");
        return "redirect:/merchant";
    }

    private String validateMerchantSignup(String company, String name, String password, String contact) {
        if (company.length() < 2 || company.length() > 40) {
            return "公司名称应为 2 到 40 个字符";
        }
        if (!name.matches("[A-Za-z][A-Za-z0-9_]{2,19}")) {
            return "商家账号需以字母开头，由 3 到 20 位字母、数字或下划线组成";
        }
        if (RESERVED_USERNAMES.contains(name.toLowerCase())) {
            return "该账号名为系统保留，请换一个";
        }
        if (password.length() < 6) {
            return "密码至少 6 位";
        }
        if (contact.length() > 60) {
            return "联系方式过长";
        }
        return null;
    }

    private String merchantRegisterForm(String error, String company, String name,
                                        String contact, Model model) {
        model.addAttribute("error", error);
        model.addAttribute("companyName", company);
        model.addAttribute("username", name);
        model.addAttribute("contact", contact);
        return "merchant-register";
    }

    @PostMapping("/logout")
    public String logout(HttpSession session) {
        session.removeAttribute("ecoUser");
        return "redirect:/";
    }

    @GetMapping("/merchant")
    public String merchantDashboard(HttpSession session, HttpServletRequest request, Model model) {
        SessionUser user = (SessionUser) session.getAttribute("ecoUser");
        Merchant merchant = merchantFor(user.id());
        syncSubmissionStatuses(merchant.id());
        model.addAttribute("merchant", merchant);
        model.addAttribute("memberStatus", platform.merchantStatus(merchant.externalRef()));
        model.addAttribute("products", jdbc.query(
                "SELECT * FROM products WHERE merchant_id=? ORDER BY id DESC",
                productMapper(), merchant.id()));
        model.addAttribute("submissions", jdbc.query("""
                SELECT s.*, p.name AS product_name FROM ad_submissions s
                JOIN products p ON p.id=s.product_id
                WHERE s.merchant_id=? ORDER BY s.id DESC
                """, (rs, i) -> new Submission(
                rs.getLong("id"), rs.getString("product_name"), rs.getString("title"),
                rs.getString("description"), rs.getString("creative_type"),
                rs.getInt("budget_cents"), rs.getString("status"),
                rs.getString("platform_ad_id"), rs.getString("review_note"),
                rs.getString("submitted_at")), merchant.id()));
        model.addAttribute("viewCount", jdbc.queryForObject("""
                SELECT COUNT(*) FROM product_views v JOIN products p ON p.id=v.product_id
                WHERE p.merchant_id=?
                """, Integer.class, merchant.id()));
        addCommon(model, request);
        return "merchant";
    }

    @PostMapping("/merchant/products")
    public String createProduct(@RequestParam String name,
                                @RequestParam String subtitle,
                                @RequestParam String description,
                                @RequestParam String category,
                                @RequestParam String tags,
                                @RequestParam String priceYuan,
                                @RequestParam(defaultValue = "violet") String accent,
                                @RequestParam(defaultValue = "◆") String emoji,
                                HttpSession session, RedirectAttributes redirect) {
        SessionUser user = (SessionUser) session.getAttribute("ecoUser");
        Merchant merchant = merchantFor(user.id());
        jdbc.update("""
                INSERT INTO products(merchant_id,name,subtitle,description,category,tags,
                    price_cents,accent,emoji,active,created_at)
                VALUES(?,?,?,?,?,?,?,?,?,1,?)
                """, merchant.id(), name.trim(), subtitle.trim(), description.trim(),
                category.trim(), tags.trim(), yuanToCents(priceYuan), accent, emoji,
                Instant.now().toString());
        redirect.addFlashAttribute("success", "商品已上架");
        return "redirect:/merchant";
    }

    @PostMapping("/merchant/ads")
    public String submitAd(@RequestParam long productId,
                           @RequestParam String title,
                           @RequestParam String description,
                           @RequestParam(defaultValue = "IMAGE") String creativeType,
                           @RequestParam String creativeValue,
                           @RequestParam String budgetYuan,
                           HttpSession session, RedirectAttributes redirect,
                           @org.springframework.beans.factory.annotation.Value("${app.self.base-url}")
                           String selfBaseUrl) {
        SessionUser user = (SessionUser) session.getAttribute("ecoUser");
        Merchant merchant = merchantFor(user.id());
        Product product = jdbc.query("SELECT * FROM products WHERE id=? AND merchant_id=?",
                        productMapper(), productId, merchant.id()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品不属于当前商家"));
        int budget = yuanToCents(budgetYuan);
        String landingUrl = selfBaseUrl + "/products/" + productId + "?source=ad";
        String submittedAt = Instant.now().toString();
        PlatformClient.SubmitResult result = platform.submitAd(new PlatformClient.SubmitAd(
                merchant.externalRef(), merchant.companyName(), "ECP-" + product.id(),
                product.name(), product.category(), splitTags(product.tags()), title.trim(),
                description.trim(), creativeType, creativeValue.trim(), landingUrl,
                budget, submittedAt));
        jdbc.update("""
                INSERT INTO ad_submissions(merchant_id,product_id,title,description,creative_type,
                    creative_value,budget_cents,status,platform_ad_id,review_note,submitted_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """, merchant.id(), productId, title.trim(), description.trim(), creativeType,
                creativeValue.trim(), budget, result.success() ? "PENDING" : "SUBMIT_FAILED",
                result.adId(), result.message(), submittedAt);
        redirect.addFlashAttribute(result.success() ? "success" : "error", result.message());
        return "redirect:/merchant";
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 20_000)
    public void retryFailedViews() {
        jdbc.query("""
                SELECT v.event_id,v.user_uid,v.viewed_at,p.* FROM product_views v
                JOIN products p ON p.id=v.product_id WHERE v.sync_status='FAILED'
                ORDER BY v.id LIMIT 20
                """, (rs, i) -> new RetryView(rs.getString("event_id"),
                rs.getString("user_uid"), rs.getString("viewed_at"), mapProduct(rs)))
                .forEach(view -> syncView(view.eventId(), view.userUid(),
                        view.product(), view.viewedAt()));
    }

    @GetMapping("/api/health")
    @ResponseBody
    public Map<String, Object> health() {
        return Map.of("site", "ecommerce", "status", "UP",
                "products", jdbc.queryForObject("SELECT COUNT(*) FROM products", Integer.class));
    }

    private PlatformClient.SyncResult syncView(String eventId, String userUid,
                                                Product product, String occurredAt) {
        PlatformClient.SyncResult result = platform.trackProductView(eventId, userUid, product.id(),
                "ECP-" + product.id(), product.name(), product.category(),
                splitTags(product.tags()), occurredAt);
        jdbc.update("UPDATE product_views SET sync_status=?,sync_message=? WHERE event_id=?",
                result.success() ? "SUCCESS" : "FAILED", result.message(), eventId);
        return result;
    }

    private void syncSubmissionStatuses(long merchantId) {
        jdbc.query("""
                SELECT id,platform_ad_id FROM ad_submissions
                WHERE merchant_id=? AND platform_ad_id IS NOT NULL
                  AND status IN ('PENDING','SUBMITTED')
                """, (rs, i) -> new StatusTarget(rs.getLong("id"), rs.getString("platform_ad_id")),
                merchantId).forEach(target -> {
            PlatformClient.ReviewStatus status = platform.reviewStatus(target.platformAdId());
            if (status != null && status.reviewStatus() != null) {
                jdbc.update("UPDATE ad_submissions SET status=?,review_note=? WHERE id=?",
                        status.reviewStatus(), "活动状态：" + status.campaignStatus(), target.id());
            }
        });
    }

    private void addCommon(Model model, HttpServletRequest request) {
        Object user = request.getSession().getAttribute("ecoUser");
        model.addAttribute("currentUser", user);
        if (user instanceof SessionUser sessionUser && sessionUser.userUid() != null) {
            model.addAttribute("consumerUid", sessionUser.userUid());
            model.addAttribute("consumerPhone", sessionUser.username());
            model.addAttribute("consumerName", sessionUser.displayName());
        }
    }

    private Merchant merchantFor(long userId) {
        return jdbc.query("SELECT * FROM merchants WHERE user_id=?", (rs, i) ->
                        new Merchant(rs.getLong("id"), rs.getLong("user_id"),
                                rs.getString("external_ref"), rs.getString("company_name")), userId)
                .stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "商家档案不存在"));
    }

    private int yuanToCents(String raw) {
        try {
            int cents = new BigDecimal(raw.trim()).movePointRight(2)
                    .setScale(0, RoundingMode.HALF_UP).intValueExact();
            if (cents < 1) {
                throw new IllegalArgumentException("金额必须大于 0");
            }
            return cents;
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入正确金额");
        }
    }

    private static List<String> splitTags(String tags) {
        return Arrays.stream(tags.split(",")).map(String::trim)
                .filter(s -> !s.isBlank()).toList();
    }

    private static org.springframework.jdbc.core.RowMapper<Product> productMapper() {
        return (rs, i) -> mapProduct(rs);
    }

    private static Product mapProduct(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Product(rs.getLong("id"), rs.getLong("merchant_id"),
                rs.getString("name"), rs.getString("subtitle"), rs.getString("description"),
                rs.getString("category"), rs.getString("tags"), rs.getInt("price_cents"),
                rs.getString("accent"), rs.getString("emoji"), rs.getInt("active") == 1,
                rs.getString("created_at"));
    }

    public record Product(long id, long merchantId, String name, String subtitle,
                          String description, String category, String tags, int priceCents,
                          String accent, String emoji, boolean active, String createdAt) {
        public String price() {
            return "¥" + BigDecimal.valueOf(priceCents, 2).stripTrailingZeros().toPlainString();
        }
    }

    public record Merchant(long id, long userId, String externalRef, String companyName) {
    }

    public record Submission(long id, String productName, String title, String description,
                             String creativeType, int budgetCents, String status,
                             String platformAdId, String reviewNote, String submittedAt) {
        public String budget() {
            return "¥" + BigDecimal.valueOf(budgetCents, 2).stripTrailingZeros().toPlainString();
        }
    }

    private record AuthRow(long id, String username, String passwordHash,
                           String displayName, String role) {
    }

    private record RetryView(String eventId, String userUid, String viewedAt, Product product) {
    }

    private record StatusTarget(long id, String platformAdId) {
    }
}
