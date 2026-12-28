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
    public String home(HttpSession session, Model model) {
        String userUid = (String) session.getAttribute("consumerUid");
        model.addAttribute("videos", videos(userUid));
        model.addAttribute("commentsByVideo", commentsByVideo());
        model.addAttribute("ad", userUid == null ? null : platform.request(slotCode, userUid));
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        model.addAttribute("consumerPhone", session.getAttribute("consumerPhone"));
        return "index";
    }

    @PostMapping("/videos/{key}/like")
    public String like(@PathVariable String key, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM video_likes WHERE video_key=? AND user_uid=?",
                Integer.class, key, userUid);
        if (exists != null && exists > 0) {
            jdbc.update("DELETE FROM video_likes WHERE video_key=? AND user_uid=?", key, userUid);
        } else {
            jdbc.update("INSERT INTO video_likes(video_key,user_uid,created_at) VALUES(?,?,?)",
                    key, userUid, Instant.now().toString());
        }
        return "redirect:/";
    }

    @PostMapping("/videos/{key}/comments")
    public String comment(@PathVariable String key, @RequestParam String content,
                          HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        String text = content.trim();
        if (!text.isBlank()) {
            jdbc.update("""
                    INSERT INTO video_comments(video_key,user_uid,display_name,content,created_at)
                    VALUES(?,?,?,?,?)
                    """, key, userUid, String.valueOf(session.getAttribute("consumerName")),
                    text.substring(0, Math.min(500, text.length())), Instant.now().toString());
        }
        return "redirect:/";
    }

    private List<VideoPost> videos(String userUid) {
        return List.of(
                video("v1", "山野放映室", "在风里等一场日落", "#旅行 #治愈系风景", "126.8万", "32.4万", "日落", "01", 268, userUid),
                video("v2", "阿树的城市漫游", "雨停以后，街角像一部老电影", "#城市记录 #街头摄影", "86.3万", "12.7万", "雨夜", "02", 187, userUid),
                video("v3", "一只早起的猫", "咖啡豆醒来以后的声音", "#咖啡 #慢生活", "42.1万", "8.9万", "咖啡", "03", 93, userUid),
                video("v4", "小满去运动", "沿着江边跑进秋天", "#跑步 #运动日常", "31.6万", "6.3万", "奔跑", "04", 71, userUid)
        );
    }

    private VideoPost video(String key, String author, String caption, String tags, String likes,
                            String comments, String visual, String number, long baseLikes,
                            String userUid) {
        long count = baseLikes + count("SELECT COUNT(*) FROM video_likes WHERE video_key=?", key);
        int commentCount = count("SELECT COUNT(*) FROM video_comments WHERE video_key=?", key);
        boolean liked = false;
        if (userUid != null) {
            liked = count("SELECT COUNT(*) FROM video_likes WHERE video_key=? AND user_uid=?", key, userUid) > 0;
        }
        return new VideoPost(key, author, caption, tags, likes, comments, visual, number,
                count, liked, commentCount);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private Map<String, List<Comment>> commentsByVideo() {
        Map<String, List<Comment>> result = new java.util.LinkedHashMap<>();
        jdbc.query("SELECT * FROM video_comments ORDER BY id DESC", rs -> {
            String key = rs.getString("video_key");
            result.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(new Comment(
                    rs.getString("display_name"), rs.getString("content"),
                    rs.getString("created_at").substring(0, Math.min(16, rs.getString("created_at").length()))));
        });
        return result;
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

    public record VideoPost(String key, String author, String caption, String tags, String likes,
                            String comments, String visual, String number, long likeCount,
                            boolean liked, int commentCount) {
    }

    public record Comment(String displayName, String content, String createdAt) {
    }
    public record EventRequest(String serveToken, long adId, long campaignId) {
    }
    public record EventRow(String eventType, long adId, int costCents,
                           String createdAt, String platformMessage) {
    }
}
