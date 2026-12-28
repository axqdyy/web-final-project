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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;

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
    public String home(HttpSession session, Model model) {
        String userUid = (String) session.getAttribute("consumerUid");
        model.addAttribute("articles", articles());
        model.addAttribute("ad", userUid == null ? null : platform.request(slotCode, userUid));
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        model.addAttribute("consumerPhone", session.getAttribute("consumerPhone"));
        return "index";
    }

    @GetMapping("/article/{id}")
    public String article(@PathVariable int id, HttpSession session, Model model) {
        Article article = findArticle(id);
        String userUid = (String) session.getAttribute("consumerUid");
        Integer bookmarked = userUid == null ? 0 : jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookmarks WHERE user_uid=? AND article_key=?",
                Integer.class, userUid, String.valueOf(id));
        model.addAttribute("article", article);
        model.addAttribute("bookmarked", bookmarked != null && bookmarked > 0);
        model.addAttribute("comments", comments(id));
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        return "article";
    }

    @PostMapping("/article/{id}/bookmark")
    public String bookmark(@PathVariable int id, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        String key = String.valueOf(id);
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookmarks WHERE user_uid=? AND article_key=?",
                Integer.class, userUid, key);
        if (exists != null && exists > 0) {
            jdbc.update("DELETE FROM bookmarks WHERE user_uid=? AND article_key=?", userUid, key);
        } else {
            jdbc.update("INSERT INTO bookmarks(user_uid,article_key,created_at) VALUES(?,?,?)",
                    userUid, key, Instant.now().toString());
        }
        return "redirect:/article/" + id;
    }

    @PostMapping("/article/{id}/comments")
    public String comment(@PathVariable int id, @RequestParam String content, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        String text = content.trim();
        if (!text.isBlank()) {
            jdbc.update("""
                    INSERT INTO article_comments(article_key,user_uid,display_name,content,created_at)
                    VALUES(?,?,?,?,?)
                    """, String.valueOf(id), userUid,
                    String.valueOf(session.getAttribute("consumerName")), text.substring(0, Math.min(500, text.length())),
                    Instant.now().toString());
        }
        return "redirect:/article/" + id;
    }

    private List<Comment> comments(int articleId) {
        return jdbc.query("""
                SELECT display_name,content,created_at FROM article_comments
                WHERE article_key=? ORDER BY id DESC LIMIT 50
                """, (rs, i) -> new Comment(rs.getString("display_name"), rs.getString("content"),
                rs.getString("created_at")), String.valueOf(articleId));
    }

    private List<Article> articles() {
        return List.of(
                new Article(1, "城市更新", "一条旧街的第二次青春：从菜市场到社区客厅", "城市更新正在从大拆大建转向细微改造，居民开始成为街区真正的主人。", "06", "清晨的市场、午后的社区客厅和夜晚的小店，让旧街重新有了温度。\n\n改造不是把生活赶走，而是让熟悉的人继续留下来。"),
                new Article(2, "科技", "把计算装进口袋：移动影像的下一站", "从记录到创作，手机镜头正在重新定义每个人表达世界的方式。", "12", "更大的传感器、更聪明的算法和更自然的交互，让移动影像进入新的阶段。\n\n设备越来越小，但创作的空间正在变大。"),
                new Article(3, "生活方式", "慢下来之后，我们重新发现一杯咖啡", "效率之外，厨房里的两分钟也能成为一天的温柔开场。", "18", "一杯咖啡不需要复杂的仪式，关键是愿意为自己留一点时间。\n\n从磨豆到萃取，每个步骤都能让节奏慢下来。"),
                new Article(4, "旅行", "向北一千公里，看秋天如何铺满原野", "沿着铁路和河流出发，在光线变化里寻找季节的纹理。", "24", "旅行的意义有时并不在目的地，而在沿途逐渐打开的心境。\n\n当列车穿过金色原野，时间也仿佛慢了一拍。")
        );
    }

    private Article findArticle(int id) {
        return articles().stream().filter(a -> a.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/login")
    public String loginPage(HttpSession session) {
        return session.getAttribute("consumerUid") == null ? "login" : "redirect:/";
    }

    @PostMapping("/login")
    public String login(@RequestParam String phone, @RequestParam String password,
                        HttpSession session, Model model) {
        AdPlatformClient.IdentityResult identity = platform.loginIdentity(phone, password);
        if (!identity.found()) {
            model.addAttribute("error", identity.displayName());
            model.addAttribute("phone", phone);
            return "login";
        }
        session.setAttribute("consumerUid", identity.userUid());
        session.setAttribute("consumerPhone", identity.phone());
        session.setAttribute("consumerName", identity.displayName());
        rememberUser(identity);
        return "redirect:/";
    }

    @GetMapping("/register")
    public String registerPage(HttpSession session) {
        return session.getAttribute("consumerUid") == null ? "register" : "redirect:/";
    }

    @PostMapping("/register")
    public String register(@RequestParam String phone, @RequestParam String password,
                           @RequestParam String displayName, HttpSession session, Model model) {
        AdPlatformClient.IdentityResult identity = platform.registerIdentity(phone, password, displayName);
        if (!identity.found()) {
            model.addAttribute("error", identity.displayName());
            model.addAttribute("phone", phone);
            model.addAttribute("displayName", displayName);
            return "register";
        }
        session.setAttribute("consumerUid", identity.userUid());
        session.setAttribute("consumerPhone", identity.phone());
        session.setAttribute("consumerName", identity.displayName());
        rememberUser(identity);
        return "redirect:/";
    }

    private void rememberUser(AdPlatformClient.IdentityResult identity) {
        jdbc.update("""
                INSERT INTO site_users(user_uid,display_name,joined_at) VALUES(?,?,?)
                ON CONFLICT(user_uid) DO UPDATE SET display_name=excluded.display_name
                """, identity.userUid(), identity.displayName(), Instant.now().toString());
    }

    @PostMapping("/logout")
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
        headers.setLocation(URI.create(landing == null ? "http://106.14.205.253:8081" : landing));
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

    public record Article(int id, String section, String title, String summary, String readingMinutes, String body) {
    }

    public record Comment(String displayName, String content, String createdAt) {
    }

    public record EventRequest(String serveToken, long adId, long campaignId) {
    }

    public record EventRow(String eventId, String eventType, long adId, String slotCode,
                           int costCents, String createdAt, String platformMessage) {
    }
}
