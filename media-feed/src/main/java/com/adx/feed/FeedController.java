package com.adx.feed;

import jakarta.servlet.http.HttpServletRequest;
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

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Controller
public class FeedController {
    private final AdPlatformClient platform;
    private final JdbcTemplate jdbc;
    private final String slotCode;

    public FeedController(AdPlatformClient platform, JdbcTemplate jdbc,
                          @Value("${app.slot-code}") String slotCode) {
        this.platform = platform;
        this.jdbc = jdbc;
        this.slotCode = slotCode;
    }

    @GetMapping("/")
    public String home(HttpServletRequest request, Model model) {
        String visitorId = (String) request.getAttribute(VisitorFilter.COOKIE_NAME);
        model.addAttribute("posts", List.of(
                new Post("阿岚", "AL", "2 分钟前", "今天的云像一封没有写完的信。走到公司楼下，还是忍不住站了五分钟。",
                        "城市日常", "1.2万", "328", "夕阳", false),
                new Post("南窗", "NW", "18 分钟前", "把阳台改成了一个小小的工作角。阳光、咖啡和一本读了一半的书，周末就应该是这样的节奏。",
                        "生活方式", "8,643", "194", "暖光", true),
                new Post("小满", "XM", "43 分钟前", "周末城市骑行 32 公里完成。风有点大，但每个拐弯都值得。",
                        "运动记录", "6,180", "87", "青绿", false),
                new Post("鹿野", "LY", "1 小时前", "最近迷上用相机记录城市里的小小细节。招牌、脚步声、陌生人笑着挥手，都是故事。",
                        "摄影", "4,920", "126", "街角", true)
        ));
        model.addAttribute("ad", platform.request(slotCode, visitorId));
        model.addAttribute("visitorId", visitorId);
        return "index";
    }

    @PostMapping("/api/impression")
    @ResponseBody
    public Map<String, Object> impression(@RequestBody EventRequest event,
                                          HttpServletRequest request) {
        String visitorId = (String) request.getAttribute(VisitorFilter.COOKIE_NAME);
        AdPlatformClient.EventResult result = record("IMPRESSION", event, visitorId);
        return Map.of("accepted", result.accepted(), "costCents", result.costCents(),
                "message", result.message());
    }

    @GetMapping("/ad/click")
    public ResponseEntity<Void> click(@RequestParam String token, @RequestParam long adId,
                                      @RequestParam long campaignId,
                                      HttpServletRequest request) {
        String visitorId = (String) request.getAttribute(VisitorFilter.COOKIE_NAME);
        record("CLICK", new EventRequest(token, adId, campaignId), visitorId);
        String landing = platform.landingUrl(token);
        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(URI.create(landing == null ? "http://localhost:8081" : landing));
        return new ResponseEntity<>(headers, HttpStatus.FOUND);
    }

    @GetMapping("/operator")
    public String operator(Model model) {
        model.addAttribute("events", jdbc.query("""
                SELECT * FROM media_events ORDER BY id DESC LIMIT 30
                """, (rs, i) -> new EventRow(rs.getString("event_type"),
                rs.getLong("ad_id"), rs.getInt("cost_cents"),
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
        return Map.of("site", "media-feed", "status", "UP");
    }

    private AdPlatformClient.EventResult record(String type, EventRequest event, String visitorId) {
        String eventId = UUID.randomUUID().toString();
        String occurredAt = Instant.now().toString();
        AdPlatformClient.EventResult result = platform.report(eventId, type, event.serveToken(), occurredAt);
        jdbc.update("""
                INSERT INTO media_events(event_id,ad_id,campaign_id,serve_token,slot_code,event_type,
                    cost_cents,platform_message,created_at) VALUES(?,?,?,?,?,?,?,?,?)
                """, eventId, event.adId(), event.campaignId(), event.serveToken(), slotCode,
                type, result.costCents(), result.message() + " / " + visitorId, occurredAt);
        return result;
    }

    private String money(int cents) {
        return "¥" + BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
    }

    public record Post(String author, String initials, String time, String text,
                       String topic, String views, String comments, String visual,
                       boolean large) {
    }

    public record EventRequest(String serveToken, long adId, long campaignId) {
    }

    public record EventRow(String eventType, long adId, int costCents,
                           String createdAt, String platformMessage) {
    }
}
