package com.adx.platform;

import com.adx.platform.InterestService.InterestRow;
import com.adx.platform.PlatformAuthInterceptor.SessionUser;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Controller
public class AdminController {
    private final JdbcTemplate jdbc;
    private final InterestService interests;

    public AdminController(JdbcTemplate jdbc, InterestService interests) {
        this.jdbc = jdbc;
        this.interests = interests;
    }

    @GetMapping("/admin")
    public String dashboard(HttpSession session, Model model) {
        model.addAttribute("currentUser", session.getAttribute("platformUser"));
        model.addAttribute("memberTotal", count("SELECT COUNT(*) FROM members"));
        model.addAttribute("pendingMembers", members("PENDING"));
        model.addAttribute("pendingAds", ads("a.review_status='PENDING'", null));
        model.addAttribute("runningCampaigns", count("SELECT COUNT(*) FROM campaigns WHERE status='RUNNING'"));
        model.addAttribute("impressions", count("SELECT COUNT(*) FROM ad_events WHERE event_type='IMPRESSION'"));
        model.addAttribute("clicks", count("SELECT COUNT(*) FROM ad_events WHERE event_type='CLICK'"));
        model.addAttribute("spend", sum("SELECT COALESCE(SUM(spent_cents),0) FROM campaigns"));
        model.addAttribute("profiles", profileGroups());
        return "admin/dashboard";
    }

    @GetMapping("/admin/members")
    public String memberPage(HttpSession session, Model model) {
        model.addAttribute("currentUser", session.getAttribute("platformUser"));
        model.addAttribute("members", members(null));
        model.addAttribute("openableMembers", openableMembers());
        return "admin/members";
    }

    /**
     * 为已通过审核的电商会员开通平台投放账号。
     *
     * 投放账号能设置出价、预算并启动活动，属于资金操作，
     * 因此不做自助注册，一律由管理员在会员审核通过后人工开通。
     */
    @PostMapping("/admin/members/{id}/open-account")
    public String openAdvertiserAccount(@PathVariable long id,
                                        @RequestParam String username,
                                        @RequestParam String password,
                                        @RequestParam(required = false) String displayName,
                                        RedirectAttributes redirect) {
        String name = username.trim();
        if (!name.matches("[A-Za-z][A-Za-z0-9_]{2,19}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "账号需以字母开头，由 3 到 20 位字母、数字或下划线组成");
        }
        if (password.length() < 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "初始密码至少 6 位");
        }
        List<MemberRow> rows = jdbc.query(
                MEMBER_SELECT + " WHERE m.id=? AND m.member_type='ECOMMERCE' AND m.status='APPROVED'",
                (rs, i) -> mapMember(rs), id);
        if (rows.isEmpty()) {
            redirect.addFlashAttribute("error", "只能为已通过审核的电商会员开通投放账号");
            return "redirect:/admin/members";
        }
        MemberRow member = rows.getFirst();
        if (member.advertiserAccount() != null) {
            redirect.addFlashAttribute("error", "该会员已开通投放账号 " + member.advertiserAccount());
            return "redirect:/admin/members";
        }
        Integer taken = jdbc.queryForObject(
                "SELECT COUNT(*) FROM platform_users WHERE username=?", Integer.class, name);
        if (taken != null && taken > 0) {
            redirect.addFlashAttribute("error", "账号 " + name + " 已被占用，请换一个");
            return "redirect:/admin/members";
        }
        jdbc.update("""
                INSERT INTO platform_users(username,password_hash,display_name,role,member_id)
                VALUES(?,?,?,'ADVERTISER',?)
                """, name, Passwords.hash(password),
                displayName == null || displayName.isBlank()
                        ? member.name() + "投放员" : displayName.trim(),
                id);
        redirect.addFlashAttribute("success", "已为 " + member.name() + " 开通投放账号 " + name);
        return "redirect:/admin/members";
    }

    @PostMapping("/admin/members/{id}/status")
    public String changeMemberStatus(@PathVariable long id, @RequestParam String status,
                                     RedirectAttributes redirect) {
        if (!Set.of("APPROVED", "DISABLED", "PENDING").contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效状态");
        }
        jdbc.update("UPDATE members SET status=? WHERE id=?", status, id);
        redirect.addFlashAttribute("success", "会员状态已更新为 " + status);
        return "redirect:/admin/members";
    }

    @GetMapping("/admin/ads")
    public String adPage(HttpSession session, Model model) {
        model.addAttribute("currentUser", session.getAttribute("platformUser"));
        model.addAttribute("ads", ads("1=1", null));
        return "admin/ads";
    }

    @PostMapping("/admin/ads/{id}/review")
    public String review(@PathVariable long id, @RequestParam String decision,
                         @RequestParam(required = false) String note,
                         RedirectAttributes redirect) {
        if (!Set.of("APPROVED", "REJECTED").contains(decision)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效审核结果");
        }
        int rows = jdbc.update("""
                UPDATE ads SET review_status=?,review_note=?,reviewed_at=?
                WHERE id=? AND review_status='PENDING'
                """, decision, note == null || note.isBlank() ? null : note.trim(),
                Instant.now().toString(), id);
        if (rows == 0) {
            redirect.addFlashAttribute("error", "该广告不存在或已经审核");
        } else {
            if ("REJECTED".equals(decision)) {
                jdbc.update("UPDATE campaigns SET status='ENDED' WHERE ad_id=?", id);
            }
            redirect.addFlashAttribute("success",
                    "APPROVED".equals(decision) ? "广告已通过审核，等待投放商启动" : "广告已驳回");
        }
        return "redirect:/admin/ads";
    }

    @GetMapping("/admin/accounts")
    public String accountPage(HttpSession session, Model model) {
        model.addAttribute("currentUser", session.getAttribute("platformUser"));
        model.addAttribute("accounts", jdbc.query("""
                SELECT id,user_uid,phone,display_name,status,created_at
                FROM consumer_accounts ORDER BY id DESC
                """, (rs, i) -> new ConsumerAccount(rs.getLong("id"), rs.getString("user_uid"),
                rs.getString("phone"), rs.getString("display_name"),
                rs.getString("status"), rs.getString("created_at"))));
        return "admin/accounts";
    }

    @PostMapping("/admin/accounts/{id}/status")
    public String accountStatus(@PathVariable long id, @RequestParam String status,
                                RedirectAttributes redirect) {
        if (!Set.of("ACTIVE", "DISABLED").contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效账号状态");
        }
        jdbc.update("UPDATE consumer_accounts SET status=? WHERE id=?", status, id);
        redirect.addFlashAttribute("success", "购物用户状态已更新");
        return "redirect:/admin/accounts";
    }

    @GetMapping("/admin/profiles")
    public String profiles(HttpSession session, Model model) {
        model.addAttribute("currentUser", session.getAttribute("platformUser"));
        model.addAttribute("profileGroups", profileGroups());
        model.addAttribute("recentBrowse", jdbc.query("""
                SELECT * FROM browse_events ORDER BY id DESC LIMIT 30
                """, (rs, i) -> new BrowseRow(rs.getString("event_id"),
                rs.getString("user_uid"), rs.getString("product_name"),
                rs.getString("category"), rs.getString("tags"), rs.getString("occurred_at"))));
        return "admin/profiles";
    }

    @PostMapping("/admin/profiles/tag")
    public String updateInterest(@RequestParam String userUid, @RequestParam String tag,
                                 @RequestParam double score, RedirectAttributes redirect) {
        if (tag.isBlank() || score < 0 || score > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "兴趣值应在 0 到 100 之间");
        }
        interests.setScore(userUid, tag, score);
        redirect.addFlashAttribute("success", "兴趣标签已维护");
        return "redirect:/admin/profiles";
    }

    @PostMapping("/admin/profiles/tag/delete")
    public String deleteInterest(@RequestParam String userUid, @RequestParam String tag,
                                 RedirectAttributes redirect) {
        interests.delete(userUid, tag);
        redirect.addFlashAttribute("success", "兴趣标签已移除");
        return "redirect:/admin/profiles";
    }

    private Integer count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private String sum(String sql) {
        int cents = jdbc.queryForObject(sql, Integer.class);
        return "¥" + BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
    }

    /** 会员列表统一走这段 SELECT，顺带 LEFT JOIN 出已开通的投放账号名。 */
    private static final String MEMBER_SELECT = """
            SELECT m.id,m.external_ref,m.member_type,m.name,m.status,m.contact,m.created_at,
                   u.username AS advertiser_account
            FROM members m
            LEFT JOIN platform_users u ON u.member_id=m.id AND u.role='ADVERTISER'
            """;

    private List<MemberRow> members(String status) {
        if (status == null) {
            return jdbc.query(MEMBER_SELECT + " ORDER BY m.status,m.id", (rs, i) -> mapMember(rs));
        }
        return jdbc.query(MEMBER_SELECT + " WHERE m.status=? ORDER BY m.status,m.id",
                (rs, i) -> mapMember(rs), status);
    }

    /** 已通过审核、但还没有投放账号的电商会员，供管理员开通使用。 */
    private List<MemberRow> openableMembers() {
        return jdbc.query(MEMBER_SELECT
                + " WHERE m.member_type='ECOMMERCE' AND m.status='APPROVED' AND u.id IS NULL"
                + " ORDER BY m.id", (rs, i) -> mapMember(rs));
    }

    private MemberRow mapMember(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new MemberRow(rs.getLong("id"), rs.getString("external_ref"),
                rs.getString("member_type"), rs.getString("name"), rs.getString("status"),
                rs.getString("contact"), rs.getString("created_at"),
                rs.getString("advertiser_account"));
    }

    private List<AdRow> ads(String where, Object arg) {
        String sql = """
                SELECT a.*,c.id campaign_id,c.status campaign_status,c.billing_type,c.bid_cents,
                       c.total_budget_cents,c.spent_cents
                FROM ads a LEFT JOIN campaigns c ON c.ad_id=a.id
                WHERE %s ORDER BY a.id DESC
                """.formatted(where);
        if (arg == null) {
            return jdbc.query(sql, (rs, i) -> mapAd(rs));
        }
        return jdbc.query(sql, (rs, i) -> mapAd(rs), arg);
    }

    private AdRow mapAd(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new AdRow(rs.getLong("id"), rs.getString("source_ad_id"),
                rs.getString("merchant_name"), rs.getString("product_name"),
                rs.getString("title"), rs.getString("category"), rs.getString("tags"),
                rs.getString("creative_type"), rs.getString("creative_value"),
                rs.getInt("requested_budget_cents"),
                rs.getString("review_status"), rs.getString("review_note"),
                rs.getString("submitted_at"), rs.getObject("campaign_id") == null ? null
                : rs.getLong("campaign_id"), rs.getString("campaign_status"),
                rs.getString("billing_type"), rs.getInt("bid_cents"),
                rs.getInt("total_budget_cents"), rs.getInt("spent_cents"));
    }

    private Map<String, List<InterestRow>> profileGroups() {
        Map<String, List<InterestRow>> groups = new LinkedHashMap<>();
        for (InterestRow row : interests.profiles()) {
            groups.computeIfAbsent(row.userUid(), key -> new java.util.ArrayList<>()).add(row);
        }
        return groups;
    }

    public record ConsumerAccount(long id, String userUid, String phone,
                                  String displayName, String status, String createdAt) {
    }

    public record MemberRow(long id, String externalRef, String memberType, String name,
                            String status, String contact, String createdAt,
                            String advertiserAccount) {
    }

    public record AdRow(long id, String sourceAdId, String merchantName, String productName,
                        String title, String category, String tags, String creativeType,
                        String creativeValue, int budgetCents, String reviewStatus, String reviewNote,
                        String submittedAt, Long campaignId, String campaignStatus,
                        String billingType, int bidCents, int totalBudgetCents, int spentCents) {
        public String budget() {
            return "¥" + BigDecimal.valueOf(budgetCents, 2).stripTrailingZeros().toPlainString();
        }
    }

    public record BrowseRow(String eventId, String userUid, String productName,
                            String category, String tags, String occurredAt) {
    }
}
