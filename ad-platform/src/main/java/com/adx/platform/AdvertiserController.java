package com.adx.platform;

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
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Controller
public class AdvertiserController {
    private final JdbcTemplate jdbc;

    public AdvertiserController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/advertiser")
    public String dashboard(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute("platformUser");
        List<CampaignRow> campaigns = campaigns(user.memberRef());
        model.addAttribute("currentUser", user);
        model.addAttribute("campaigns", campaigns);
        model.addAttribute("totalImpressions", campaigns.stream().mapToLong(CampaignRow::impressions).sum());
        model.addAttribute("totalClicks", campaigns.stream().mapToLong(CampaignRow::clicks).sum());
        model.addAttribute("totalSpent", money((int) campaigns.stream().mapToLong(CampaignRow::spentCents).sum()));
        model.addAttribute("runningCount", campaigns.stream().filter(c -> "RUNNING".equals(c.status())).count());
        return "advertiser/dashboard";
    }

    @PostMapping("/advertiser/campaigns/{id}/launch")
    public String launch(@PathVariable long id, HttpSession session, RedirectAttributes redirect) {
        SessionUser user = (SessionUser) session.getAttribute("platformUser");
        CampaignState state = state(id, user.memberRef());
        if (!"APPROVED".equals(state.reviewStatus())) {
            redirect.addFlashAttribute("error", "广告尚未通过平台审核");
            return "redirect:/advertiser";
        }
        if (state.spentCents() >= state.totalBudgetCents()) {
            redirect.addFlashAttribute("error", "活动预算已耗尽，请先增加预算");
            return "redirect:/advertiser";
        }
        String now = Instant.now().toString();
        String start = state.startAt() == null ? now : state.startAt();
        String end = state.endAt() == null
                ? Instant.now().plus(30, ChronoUnit.DAYS).toString() : state.endAt();
        jdbc.update("""
                UPDATE campaigns SET status='RUNNING',start_at=?,end_at=?,updated_at=? WHERE id=?
                """, start, end, now, id);
        redirect.addFlashAttribute("success", "活动已启动，媒体可以实时请求广告");
        return "redirect:/advertiser";
    }

    @PostMapping("/advertiser/campaigns/{id}/pause")
    public String pause(@PathVariable long id, HttpSession session, RedirectAttributes redirect) {
        SessionUser user = (SessionUser) session.getAttribute("platformUser");
        state(id, user.memberRef());
        jdbc.update("UPDATE campaigns SET status='PAUSED',updated_at=? WHERE id=?",
                Instant.now().toString(), id);
        redirect.addFlashAttribute("success", "活动已暂停");
        return "redirect:/advertiser";
    }

    @PostMapping("/advertiser/campaigns/{id}/budget")
    public String updateBudget(@PathVariable long id, String bidYuan, String budgetYuan,
                               @RequestParam(defaultValue = "CPM") String billingType,
                               HttpSession session, RedirectAttributes redirect) {
        SessionUser user = (SessionUser) session.getAttribute("platformUser");
        CampaignState state = state(id, user.memberRef());
        String mode = billingType == null ? "" : billingType.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("CPM", "CPC").contains(mode)) {
            redirect.addFlashAttribute("error", "请选择 CPM 或 CPC 计费模式");
            return "redirect:/advertiser";
        }
        if (!mode.equals(state.billingType()) && state.serveCount() > 0) {
            redirect.addFlashAttribute("error", "活动已有投放数据，不能修改计费模式；可新建活动重新选择");
            return "redirect:/advertiser";
        }
        int bid = toCents(bidYuan);
        int budget = toCents(budgetYuan);
        if (bid < 1 || budget <= state.spentCents()) {
            redirect.addFlashAttribute("error", "预算必须高于已消耗金额，出价必须大于 0");
            return "redirect:/advertiser";
        }
        jdbc.update("""
                UPDATE campaigns SET billing_type=?,bid_cents=?,total_budget_cents=?,updated_at=? WHERE id=?
                """, mode, bid, budget, Instant.now().toString(), id);
        redirect.addFlashAttribute("success", "投放设置已更新：" + ("CPC".equals(mode)
                ? "CPC 按点击计费" : "CPM 按千次曝光计费"));
        return "redirect:/advertiser";
    }

    private CampaignState state(long id, String memberRef) {
        return jdbc.query("""
                SELECT c.*,a.review_status,
                       (SELECT COUNT(*) FROM ad_serves s WHERE s.campaign_id=c.id) serve_count
                FROM campaigns c JOIN ads a ON a.id=c.ad_id
                WHERE c.id=? AND c.advertiser_member_ref=?
                """, (rs, i) -> new CampaignState(rs.getString("review_status"),
                rs.getInt("spent_cents"), rs.getInt("total_budget_cents"),
                rs.getString("start_at"), rs.getString("end_at"),
                rs.getString("billing_type"), rs.getInt("serve_count")), id, memberRef)
                .stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "活动不存在"));
    }

    private List<CampaignRow> campaigns(String memberRef) {
        return jdbc.query("""
                SELECT c.*,a.title,a.description,a.product_name,a.category,a.tags,a.review_status,
                       COALESCE(SUM(CASE WHEN e.event_type='IMPRESSION' THEN 1 ELSE 0 END),0) impressions,
                       COALESCE(SUM(CASE WHEN e.event_type='CLICK' THEN 1 ELSE 0 END),0) clicks,
                       (SELECT COUNT(*) FROM ad_serves s WHERE s.campaign_id=c.id) serve_count
                FROM campaigns c JOIN ads a ON a.id=c.ad_id
                LEFT JOIN ad_events e ON e.campaign_id=c.id
                WHERE c.advertiser_member_ref=?
                GROUP BY c.id ORDER BY c.id DESC
                """, (rs, i) -> new CampaignRow(rs.getLong("id"), rs.getLong("ad_id"),
                rs.getString("title"), rs.getString("product_name"), rs.getString("category"),
                rs.getString("tags"), rs.getString("status"), rs.getString("review_status"),
                rs.getString("billing_type"), rs.getInt("bid_cents"),
                rs.getInt("total_budget_cents"), rs.getInt("spent_cents"),
                rs.getInt("daily_budget_cents"), rs.getString("media_codes"),
                rs.getString("start_at"), rs.getString("end_at"),
                rs.getLong("impressions"), rs.getLong("clicks"), rs.getLong("serve_count")), memberRef);
    }

    private int toCents(String raw) {
        try {
            return new BigDecimal(raw).movePointRight(2).intValueExact();
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "金额格式错误");
        }
    }

    private String money(int cents) {
        return "¥" + BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
    }

    public record CampaignRow(long id, long adId, String title, String productName,
                              String category, String tags, String status, String reviewStatus,
                              String billingType, int bidCents, int totalBudgetCents,
                              int spentCents, int dailyBudgetCents, String mediaCodes,
                              String startAt, String endAt, long impressions, long clicks,
                              long servedCount) {
        public String bid() {
            return "¥" + BigDecimal.valueOf(bidCents, 2).stripTrailingZeros().toPlainString();
        }
        public String budget() {
            return "¥" + BigDecimal.valueOf(totalBudgetCents, 2).stripTrailingZeros().toPlainString();
        }
        public String spent() {
            return "¥" + BigDecimal.valueOf(spentCents, 2).stripTrailingZeros().toPlainString();
        }
        public double progress() {
            return totalBudgetCents == 0 ? 0 : Math.min(100, spentCents * 100.0 / totalBudgetCents);
        }
        public String ctr() {
            return impressions == 0 ? "0.00%" : String.format("%.2f%%", clicks * 100.0 / impressions);
        }
    }

    private record CampaignState(String reviewStatus, int spentCents, int totalBudgetCents,
                                 String startAt, String endAt, String billingType, int serveCount) {
    }
}
