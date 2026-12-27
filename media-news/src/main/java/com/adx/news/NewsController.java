package com.adx.news;

import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Controller
public class NewsController {
    private final AdPlatformClient platform;
    private final JdbcTemplate jdbc;
    private final String slotCode;

    public NewsController(AdPlatformClient platform, JdbcTemplate jdbc,
                          @Value("${app.slot-code}") String slotCode) {
        this.platform = platform;
        this.jdbc = jdbc;
        this.slotCode = slotCode;
    }

    @GetMapping("/")
    public String home(@RequestParam(required = false) String phone, HttpSession session, Model model) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null && phone != null && !phone.isBlank()) {
            AdPlatformClient.IdentityResult identity = platform.resolveIdentity(phone);
            if (identity.found()) {
                session.setAttribute("consumerUid", identity.userUid());
                session.setAttribute("consumerPhone", identity.virtualPhone());
                session.setAttribute("consumerName", identity.displayName());
                return "redirect:/";
            }
            model.addAttribute("identityError", identity.displayName());
            model.addAttribute("phone", phone);
        }
        model.addAttribute("articles", List.of(
                new Article("城市更新", "一条旧街的第二次青春：从菜市场到社区客厅",
                        "当城市开始把改造的画笔交给居民，烟火气便有了新的表达方式。", "06"),
                new Article("科技", "把计算装进口袋：移动影像的下一站",
                        "从记录到创作，手机镜头正在重新定义每个人表达世界的方式。", "12"),
                new Article("生活方式", "慢下来之后，我们重新发现一杯咖啡",
                        "效率之外，厨房里的两分钟也能成为一天的温柔开场。", "18"),
                new Article("旅行", "向北一千公里，看秋天如何铺满原野",
                        "沿着铁路和河流出发，在光线变化里寻找季节的纹理。", "24")
        ));
        model.addAttribute("ad", userUid == null ? null : platform.request(slotCode, userUid));
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        model.addAttribute("consumerPhone", session.getAttribute("consumerPhone"));
        return "index";
    }

    @PostMapping("/identity")
    public String identify(@RequestParam String phone, HttpSession session, RedirectAttributes redirect) {
        AdPlatformClient.IdentityResult identity = platform.resolveIdentity(phone);
        if (!identity.found()) {
            redirect.addFlashAttribute("identityError", identity.displayName());
            redirect.addFlashAttribute("phone", phone);
            return "redirect:/";
        }
        session.setAttribute("consumerUid", identity.userUid());
        session.setAttribute("consumerPhone", identity.virtualPhone());
        session.setAttribute("consumerName", identity.displayName());
        return "redirect:/";
    }

    @PostMapping("/identity/logout")
    public String logout(HttpSession session) {
        session.removeAttribute("consumerUid");
        session.removeAttribute("consumerPhone");
        session.removeAttribute("consumerName");
        return "redirect:/";
    }

    @PostMapping("/api/impression")
    @ResponseBody
    public Map<String, Object> impression(@RequestBody EventRequest event, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) {
            return Map.of("accepted", false, "costCents", 0, "message", "用户未登录");
        }
        AdPlatformClient.EventResult result = record("IMPRESSION", event, userUid);
        return Map.of("accepted", result.accepted(), "costCents", result.costCents(),
                "message", result.message());
    }

    @GetMapping("/ad/click")
    public ResponseEntity<Void> click(@RequestParam String token, @RequestParam long adId,
                                      @RequestParam long campaignId, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid != null) record("CLICK", new EventRequest(token, adId, campaignId), userUid);
        String landing = platform.landingUrl(token);
        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(URI.create(landing == null ? "http://localhost:8081" : landing));
        return new ResponseEntity<>(headers, HttpStatus.FOUND);
    }

    @GetMapping("/operator")
    public String operator(Model model) {
        model.addAttribute("events", jdbc.query("""
                SELECT * FROM media_events ORDER BY id DESC LIMIT 30
                """, (rs, i) -> new EventRow(rs.getString("event_id"),
                rs.getString("event_type"), rs.getLong("ad_id"),
                rs.getString("slot_code"), rs.getInt("cost_cents"),
                rs.getString("created_at"), rs.getString("platform_message"))));
        Integer revenue = jdbc.queryForObject(
                "SELECT COALESCE(SUM(cost_cents),0) FROM media_events", Integer.class);
        model.addAttribute("revenue", money(revenue == null ? 0 : revenue));
        model.addAttribute("impressions", jdbc.queryForObject(
                "SELECT COUNT(*) FROM media_events WHERE event_type='IMPRESSION'", Integer.class));
        model.addAttribute("clicks", jdbc.queryForObject(
                "SELECT COUNT(*) FROM media_events WHERE event_type='CLICK'", Integer.class));
        return "operator";
    }

    @GetMapping("/api/health")
    @ResponseBody
    public Map<String, Object> health() {
        return Map.of("site", "media-news", "status", "UP");
    }

    private AdPlatformClient.EventResult record(String type, EventRequest event, String userUid) {
        String eventId = UUID.randomUUID().toString();
        String occurredAt = Instant.now().toString();
        AdPlatformClient.EventResult result = platform.report(
                eventId, type, event.serveToken(), occurredAt);
        jdbc.update("""
                INSERT INTO media_events(event_id,ad_id,campaign_id,serve_token,slot_code,
                    event_type,cost_cents,platform_message,created_at)
                VALUES(?,?,?,?,?,?,?,?,?)
                """, eventId, event.adId(), event.campaignId(), event.serveToken(),
                slotCode, type, result.costCents(), result.message() + " / " + userUid,
                occurredAt);
        return result;
    }

    private String money(int cents) {
        return "¥" + BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
    }

    public record Article(String section, String title, String summary, String readingMinutes) {
    }

    public record EventRequest(String serveToken, long adId, long campaignId) {
    }

    public record EventRow(String eventId, String eventType, long adId, String slotCode,
                           int costCents, String createdAt, String platformMessage) {
    }
}
