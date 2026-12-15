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
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.util.List;

@Controller
public class PublisherController {
    private final JdbcTemplate jdbc;

    public PublisherController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/publisher")
    public String dashboard(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute("platformUser");
        List<SlotRow> slots = jdbc.query("""
                SELECT s.*,
                       (SELECT COUNT(*) FROM ad_events e WHERE e.slot_code=s.slot_code
                         AND e.event_type='IMPRESSION') impressions,
                       (SELECT COUNT(*) FROM ad_events e WHERE e.slot_code=s.slot_code
                         AND e.event_type='CLICK') clicks,
                       (SELECT COALESCE(SUM(e.cost_cents),0) FROM ad_events e
                         WHERE e.slot_code=s.slot_code) revenue_cents
                FROM ad_slots s WHERE s.media_ref=? ORDER BY s.id
                """, (rs, i) -> new SlotRow(rs.getLong("id"), rs.getString("slot_code"),
                rs.getString("slot_name"), rs.getString("format"), rs.getInt("enabled") == 1,
                rs.getInt("base_cpm_cents"), rs.getLong("impressions"),
                rs.getLong("clicks"), rs.getInt("revenue_cents")), user.memberRef());
        model.addAttribute("currentUser", user);
        model.addAttribute("slots", slots);
        model.addAttribute("impressions", slots.stream().mapToLong(SlotRow::impressions).sum());
        model.addAttribute("clicks", slots.stream().mapToLong(SlotRow::clicks).sum());
        model.addAttribute("revenue", money((int) slots.stream().mapToLong(SlotRow::revenueCents).sum()));
        model.addAttribute("recentEvents", jdbc.query("""
                SELECT e.*,a.title FROM ad_events e JOIN ads a ON a.id=e.ad_id
                WHERE e.media_ref=? ORDER BY e.id DESC LIMIT 20
                """, (rs, i) -> new EventRow(rs.getString("event_id"),
                rs.getString("event_type"), rs.getString("slot_code"), rs.getString("title"),
                rs.getInt("cost_cents"), rs.getString("received_at")), user.memberRef()));
        return "publisher/dashboard";
    }

    @PostMapping("/publisher/slots/{id}/toggle")
    public String toggle(@PathVariable long id, HttpSession session, RedirectAttributes redirect) {
        SessionUser user = (SessionUser) session.getAttribute("platformUser");
        int rows = jdbc.update("""
                UPDATE ad_slots SET enabled=CASE enabled WHEN 1 THEN 0 ELSE 1 END
                WHERE id=? AND media_ref=?
                """, id, user.memberRef());
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "广告位不存在");
        }
        redirect.addFlashAttribute("success", "广告位状态已切换");
        return "redirect:/publisher";
    }

    @PostMapping("/publisher/slots/{id}/price")
    public String price(@PathVariable long id, String baseCpmYuan, HttpSession session,
                        RedirectAttributes redirect) {
        SessionUser user = (SessionUser) session.getAttribute("platformUser");
        int cpm;
        try {
            cpm = new BigDecimal(baseCpmYuan).movePointRight(2).intValueExact();
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入正确的 CPM 价格");
        }
        jdbc.update("UPDATE ad_slots SET base_cpm_cents=? WHERE id=? AND media_ref=?",
                cpm, id, user.memberRef());
        redirect.addFlashAttribute("success", "广告位参考价格已更新");
        return "redirect:/publisher";
    }

    private String money(int cents) {
        return "¥" + BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
    }

    public record SlotRow(long id, String slotCode, String slotName, String format,
                          boolean enabled, int baseCpmCents, long impressions, long clicks,
                          int revenueCents) {
        public String revenue() {
            return "¥" + BigDecimal.valueOf(revenueCents, 2).stripTrailingZeros().toPlainString();
        }
    }

    public record EventRow(String eventId, String eventType, String slotCode, String title,
                           int costCents, String receivedAt) {
        public String cost() {
            return "¥" + BigDecimal.valueOf(costCents, 2).stripTrailingZeros().toPlainString();
        }
    }
}
