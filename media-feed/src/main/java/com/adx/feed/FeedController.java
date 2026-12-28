package com.adx.feed;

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
    public String home(HttpSession session, Model model) {
        String userUid = (String) session.getAttribute("consumerUid");
        model.addAttribute("posts", posts(userUid));
        model.addAttribute("ad", userUid == null ? null : platform.request(slotCode, userUid));
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        model.addAttribute("consumerPhone", session.getAttribute("consumerPhone"));
        return "index";
    }

    @PostMapping("/posts")
    public String publish(@RequestParam String content, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        String text = content.trim();
        if (!text.isBlank()) {
            jdbc.update("INSERT INTO feed_posts(user_uid,display_name,content,created_at) VALUES(?,?,?,?)",
                    userUid, String.valueOf(session.getAttribute("consumerName")),
                    text.substring(0, Math.min(500, text.length())), Instant.now().toString());
        }
        return "redirect:/#feed-list";
    }

    @PostMapping("/posts/{key}/like")
    public String like(@PathVariable String key, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_likes WHERE post_key=? AND user_uid=?",
                Integer.class, key, userUid);
        if (exists != null && exists > 0) {
            jdbc.update("DELETE FROM feed_likes WHERE post_key=? AND user_uid=?", key, userUid);
        } else {
            jdbc.update("INSERT INTO feed_likes(post_key,user_uid,created_at) VALUES(?,?,?)",
                    key, userUid, Instant.now().toString());
        }
        return "redirect:/#post-" + key;
    }

    @PostMapping("/posts/{key}/delete")
    public String deletePost(@PathVariable String key, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        if (key.matches("u\\d+")) {
            long id = Long.parseLong(key.substring(1));
            Integer allowed = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM feed_posts WHERE id=? AND user_uid=?", Integer.class, id, userUid);
            if (allowed != null && allowed > 0) {
                jdbc.update("DELETE FROM feed_likes WHERE post_key=?", key);
                jdbc.update("DELETE FROM feed_posts WHERE id=? AND user_uid=?", id, userUid);
            }
        }
        return "redirect:/#feed-list";
    }

    private List<Post> posts(String userUid) {
        List<Post> posts = new java.util.ArrayList<>(List.of(
                basePost("s1", "阿岚", "AL", "2 分钟前", "今天的云像一封没有写完的信。走到公司楼下，还是忍不住站了五分钟。", "城市日常", "1.2万", "328", "夕阳", false, 128, userUid),
                basePost("s2", "南窗", "NW", "18 分钟前", "把阳台改成了一个小小的工作角。阳光、咖啡和一本读了一半的书，周末就应该是这样的节奏。", "生活方式", "8,643", "194", "暖光", true, 91, userUid),
                basePost("s3", "小满", "XM", "43 分钟前", "周末城市骑行 32 公里完成。风有点大，但每个拐弯都值得。", "运动记录", "6,180", "87", "青绿", false, 73, userUid),
                basePost("s4", "鹿野", "LY", "1 小时前", "最近迷上用相机记录城市里的小小细节。招牌、脚步声、陌生人笑着挥手，都是故事。", "摄影", "4,920", "126", "街角", true, 56, userUid)
        ));
        List<Post> stored = jdbc.query("SELECT * FROM feed_posts ORDER BY id DESC LIMIT 20",
                (rs, i) -> new Post("u" + rs.getLong("id"), rs.getString("display_name"),
                        initials(rs.getString("display_name")), displayTime(rs.getString("created_at")),
                        rs.getString("content"), "用户发布", "1", "0", "原创", false, 0, false, true,
                        userUid != null && userUid.equals(rs.getString("user_uid"))));
        for (Post post : stored) {
            posts.add(0, new Post(post.key(), post.author(), post.initials(), post.time(), post.text(),
                    post.topic(), post.views(), post.comments(), post.visual(), post.large(),
                    likeCount(post.key()), liked(post.key(), userUid), true, post.owned()));
        }
        return posts;
    }

    private Post basePost(String key, String author, String initials, String time, String text,
                          String topic, String views, String comments, String visual,
                          boolean large, long baseLikes, String userUid) {
        return new Post(key, author, initials, time, text, topic, views, comments, visual,
                large, baseLikes + likeCount(key), liked(key, userUid), false, false);
    }

    private long likeCount(String key) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM feed_likes WHERE post_key=?", Long.class, key);
        return count == null ? 0 : count;
    }

    private boolean liked(String key, String userUid) {
        if (userUid == null) return false;
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_likes WHERE post_key=? AND user_uid=?", Integer.class, key, userUid);
        return count != null && count > 0;
    }

    private String initials(String name) {
        return name == null || name.isBlank() ? "U" : name.substring(0, Math.min(2, name.length()));
    }

    private String displayTime(String iso) {
        return iso.length() > 16 ? iso.substring(5, 16).replace('T', ' ') : iso;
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
        headers.setLocation(URI.create(landing == null ? "http://106.14.205.253:8081" : landing));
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

    public record Post(String key, String author, String initials, String time, String text,
                       String topic, String views, String comments, String visual,
                       boolean large, long likeCount, boolean liked, boolean userPost, boolean owned) {
    }

    public record EventRequest(String serveToken, long adId, long campaignId) {
    }

    public record EventRow(String eventType, long adId, int costCents,
                           String createdAt, String platformMessage) {
    }
}
