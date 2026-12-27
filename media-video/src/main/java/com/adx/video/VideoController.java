package com.adx.video;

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
public class VideoController {
    private final AdPlatformClient platform;
    private final JdbcTemplate jdbc;
    private final String slotCode;

    public VideoController(AdPlatformClient platform, JdbcTemplate jdbc,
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
        model.addAttribute("videos", List.of(
                new VideoPost("山野放映室", "在风里等一场日落", "#旅行 #治愈系风景", "126.8万",
                        "32.4万", "日落", "01"),
                new VideoPost("阿树的城市漫游", "雨停以后，街角像一部老电影", "#城市记录 #街头摄影", "86.3万",
                        "12.7万", "雨夜", "02"),
                new VideoPost("一只早起的猫", "咖啡豆醒来以后的声音", "#咖啡 #慢生活", "42.1万",
                        "8.9万", "咖啡", "03"),
                new VideoPost("小满去运动", "沿着江边跑进秋天", "#跑步 #运动日常", "31.6万",
                        "6.3万", "奔跑", "04")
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
        if (userUid == null) return Map.of("accepted", false, "costCents", 0, "message", "用户未登录");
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
                """, (rs, i) -> new EventRow(rs.getString("event_type"), rs.getLong("ad_id"),
                rs.getInt("cost_cents"), rs.getString("created_at"),
                rs.getString("platform_message"))));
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
        return Map.of("site", "media-video", "status", "UP");
    }

    private AdPlatformClient.EventResult record(String type, EventRequest event, String userUid) {
        String eventId = UUID.randomUUID().toString();
        String occurredAt = Instant.now().toString();
        AdPlatformClient.EventResult result = platform.report(eventId, type, event.serveToken(), occurredAt);
        jdbc.update("""
                INSERT INTO media_events(event_id,ad_id,campaign_id,serve_token,slot_code,event_type,
                    cost_cents,platform_message,created_at) VALUES(?,?,?,?,?,?,?,?,?)
                """, eventId, event.adId(), event.campaignId(), event.serveToken(), slotCode,
                type, result.costCents(), result.message() + " / " + userUid, occurredAt);
        return result;
    }

    private String money(int cents) {
        return "¥" + BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
    }

    public record VideoPost(String author, String caption, String tags, String likes,
                            String comments, String visual, String number) {
    }
    public record EventRequest(String serveToken, long adId, long campaignId) {
    }
    public record EventRow(String eventType, long adId, int costCents,
                           String createdAt, String platformMessage) {
    }
}
