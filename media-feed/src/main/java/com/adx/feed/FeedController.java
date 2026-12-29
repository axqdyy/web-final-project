package com.adx.feed;

import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Controller
public class FeedController {
    private static final List<String> TOPICS = List.of("城市日常", "生活方式", "运动记录", "摄影", "阅读", "灵感随笔");
    private static final Set<String> IMAGE_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp", "gif");
    private static final DateTimeFormatter COMMENT_TIME = DateTimeFormatter.ofPattern("MM月dd日 HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private final AdPlatformClient platform;
    private final JdbcTemplate jdbc;
    private final SiteAccounts accounts;
    private final String slotCode;
    private final Path uploadDirectory = Paths.get("data", "feed", "uploads").toAbsolutePath().normalize();

    public FeedController(AdPlatformClient platform, JdbcTemplate jdbc, SiteAccounts accounts,
                          @Value("${app.slot-code}") String slotCode) {
        this.platform = platform;
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.slotCode = slotCode;
    }

    @GetMapping("/")
    public String home(@RequestParam(required = false) String q,
                       @RequestParam(required = false) String topic,
                       @RequestParam(required = false) String sort,
                       @RequestParam(required = false) String view,
                       @RequestParam(required = false) String comments,
                       @RequestParam(required = false) String published,
                       @RequestParam(required = false) String deleted,
                       HttpSession session, Model model) {
        String userUid = (String) session.getAttribute("consumerUid");
        boolean mineView = "mine".equals(view);
        if (mineView && userUid == null) return "redirect:/login?next=/?view=mine";
        String keyword = q == null ? "" : q.trim();
        String activeTopic = topic != null && TOPICS.contains(topic) ? topic : "";
        String activeSort = "hot".equals(sort) ? "hot" : "latest";
        List<Post> allPosts = posts(userUid);
        List<Post> visible = new ArrayList<>(allPosts);
        if (mineView) visible.removeIf(post -> !post.owned());
        if (!activeTopic.isBlank()) visible.removeIf(post -> !post.topic().equals(activeTopic));
        if (!keyword.isBlank()) visible.removeIf(post -> !matches(post, keyword));
        if ("hot".equals(activeSort)) {
            visible.sort(Comparator.comparingLong(Post::likeCount).reversed()
                    .thenComparing(Comparator.comparingInt(Post::commentCount).reversed())
                    .thenComparing(post -> post.key().startsWith("u") ? 0 : 1));
        }
        boolean browseMode = mineView || !activeTopic.isBlank() || !keyword.isBlank() || "hot".equals(activeSort);
        boolean defaultStream = !browseMode;
        model.addAttribute("posts", visible);
        model.addAttribute("commentsByPost", commentsByPost());
        String adProfileId = (String) session.getAttribute("adProfileId");
        if (userUid != null && (adProfileId == null || adProfileId.isBlank())) {
            adProfileId = accounts.ensureAdProfile(userUid);
            if (adProfileId != null) session.setAttribute("adProfileId", adProfileId);
        }
        model.addAttribute("ad", defaultStream && adProfileId != null
                ? platform.request(slotCode, adProfileId) : null);
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        model.addAttribute("consumerPhone", session.getAttribute("consumerPhone"));
        model.addAttribute("q", keyword);
        model.addAttribute("activeTopic", activeTopic);
        model.addAttribute("activeSort", activeSort);
        model.addAttribute("mineView", mineView);
        model.addAttribute("browseMode", browseMode);
        model.addAttribute("resultCount", visible.size());
        model.addAttribute("topics", TOPICS);
        model.addAttribute("topicStats", topicStats());
        model.addAttribute("communityPosts", allPosts.size());
        model.addAttribute("hotSearches", List.of(
                new HotSearch("云", "看见今天的云"), new HotSearch("周末", "把周末还给自己"),
                new HotSearch("咖啡", "一杯咖啡的时间"), new HotSearch("城市", "城市里的微小细节")));
        model.addAttribute("todayLabel", DateTimeFormatter.ofPattern("M月d日 · EEEE", Locale.CHINA)
                .format(LocalDate.now(ZoneId.of("Asia/Shanghai"))));
        model.addAttribute("openComments", comments);
        model.addAttribute("published", published != null);
        model.addAttribute("deleted", deleted != null);
        if (userUid != null) {
            model.addAttribute("myPostCount", count("SELECT COUNT(*) FROM feed_posts WHERE user_uid=?", userUid));
            model.addAttribute("receivedLikes", count("""
                    SELECT COUNT(*) FROM feed_likes l JOIN feed_posts p ON p.id=CAST(SUBSTR(l.post_key,2) AS INTEGER)
                    WHERE p.user_uid=? AND l.post_key LIKE 'u%'
                    """, userUid));
            model.addAttribute("myLikeCount", count("SELECT COUNT(*) FROM feed_likes WHERE user_uid=?", userUid));
            model.addAttribute("myCommentCount", count("SELECT COUNT(*) FROM feed_comments WHERE user_uid=?", userUid));
        }
        return "index";
    }

    @PostMapping("/posts")
    @Transactional
    public String publish(@RequestParam String content,
                          @RequestParam(required = false, defaultValue = "灵感随笔") String topic,
                          @RequestParam(required = false) MultipartFile image,
                          HttpSession session, RedirectAttributes redirect) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login?next=/?compose=1";
        String text = content == null ? "" : content.trim();
        redirect.addFlashAttribute("draftContent", text);
        String error = null;
        if (text.isBlank()) error = "写点什么再发布吧";
        else if (text.length() > 500) error = "动态内容请控制在 500 字以内";
        boolean hasImage = image != null && !image.isEmpty();
        if (error == null && hasImage) error = validateImage(image);
        if (error != null) {
            redirect.addFlashAttribute("publishError", error);
            redirect.addFlashAttribute("draftTopic", topic);
            return "redirect:/?compose=1#composer";
        }
        String selectedTopic = TOPICS.contains(topic) ? topic : "灵感随笔";
        String storedName = null;
        Path target = null;
        try {
            if (hasImage) {
                String ext = extensionOf(image.getOriginalFilename());
                storedName = UUID.randomUUID() + "." + ext;
                target = uploadDirectory.resolve(storedName).normalize();
                Files.createDirectories(uploadDirectory);
                if (!target.startsWith(uploadDirectory)) throw new IOException("Invalid upload path");
                try (InputStream input = image.getInputStream()) {
                    Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            jdbc.update("INSERT INTO feed_posts(user_uid,display_name,content,created_at) VALUES(?,?,?,?)",
                    userUid, String.valueOf(session.getAttribute("consumerName")), text, Instant.now().toString());
            Long postId = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
            jdbc.update("""
                    INSERT INTO feed_post_meta(post_id,topic,stored_name,content_type,size_bytes) VALUES(?,?,?,?,?)
                    """, postId, selectedTopic, storedName, hasImage ? image.getContentType() : null,
                    hasImage ? image.getSize() : 0);
            return "redirect:/?published=1#post-u" + postId;
        } catch (Exception ex) {
            if (target != null) { try { Files.deleteIfExists(target); } catch (IOException ignored) { } }
            redirect.addFlashAttribute("publishError", "发布时出了点问题，请稍后再试");
            redirect.addFlashAttribute("draftTopic", selectedTopic);
            return "redirect:/?compose=1#composer";
        }
    }

    private String validateImage(MultipartFile image) {
        if (image.getSize() > 8L * 1024 * 1024) return "图片请控制在 8 MB 以内";
        String ext = extensionOf(image.getOriginalFilename());
        if (!IMAGE_EXTENSIONS.contains(ext)) return "支持 JPG、PNG、WebP 和 GIF 图片";
        String type = image.getContentType() == null ? "" : image.getContentType().toLowerCase(Locale.ROOT);
        if (!type.startsWith("image/") || type.contains("svg")) return "请选择有效的图片文件";
        return null;
    }

    @GetMapping("/media/{postId}")
    public ResponseEntity<InputStreamResource> media(@PathVariable long postId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT stored_name,content_type,size_bytes FROM feed_post_meta WHERE post_id=?", postId);
        if (rows.isEmpty() || rows.get(0).get("stored_name") == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Map<String, Object> row = rows.get(0);
        String storedName = String.valueOf(row.get("stored_name"));
        if (!storedName.matches("[a-f0-9-]+\\.(jpg|jpeg|png|webp|gif)")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Path path = uploadDirectory.resolve(storedName).normalize();
        if (!path.startsWith(uploadDirectory) || !Files.isRegularFile(path)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        try {
            MediaType type = MediaType.parseMediaType(String.valueOf(row.get("content_type")));
            return ResponseEntity.ok().contentType(type).contentLength(Files.size(path))
                    .header(HttpHeaders.CACHE_CONTROL, "public, max-age=86400")
                    .body(new InputStreamResource(Files.newInputStream(path)));
        } catch (IOException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    @PostMapping("/posts/{key}/like")
    public String like(@PathVariable String key, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        if (!postExists(key)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_likes WHERE post_key=? AND user_uid=?", Integer.class, key, userUid);
        if (exists != null && exists > 0) {
            jdbc.update("DELETE FROM feed_likes WHERE post_key=? AND user_uid=?", key, userUid);
        } else {
            jdbc.update("INSERT INTO feed_likes(post_key,user_uid,created_at) VALUES(?,?,?)",
                    key, userUid, Instant.now().toString());
        }
        return "redirect:/#post-" + key;
    }

    @PostMapping("/posts/{key}/comments")
    public String comment(@PathVariable String key, @RequestParam String content, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        if (!postExists(key)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String text = content == null ? "" : content.trim();
        if (!text.isBlank()) {
            jdbc.update("""
                    INSERT INTO feed_comments(post_key,user_uid,display_name,content,created_at) VALUES(?,?,?,?,?)
                    """, key, userUid, String.valueOf(session.getAttribute("consumerName")),
                    text.substring(0, Math.min(500, text.length())), Instant.now().toString());
        }
        return "redirect:/?comments=" + key + "#post-" + key;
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
                List<String> stored = jdbc.queryForList(
                        "SELECT stored_name FROM feed_post_meta WHERE post_id=? AND stored_name IS NOT NULL", String.class, id);
                jdbc.update("DELETE FROM feed_comments WHERE post_key=?", key);
                jdbc.update("DELETE FROM feed_likes WHERE post_key=?", key);
                jdbc.update("DELETE FROM feed_post_meta WHERE post_id=?", id);
                jdbc.update("DELETE FROM feed_posts WHERE id=? AND user_uid=?", id, userUid);
                for (String name : stored) {
                    if (name.matches("[a-f0-9-]+\\.(jpg|jpeg|png|webp|gif)")) {
                        try { Files.deleteIfExists(uploadDirectory.resolve(name).normalize()); } catch (IOException ignored) { }
                    }
                }
            }
        }
        return "redirect:/?deleted=1";
    }

    private List<Post> posts(String userUid) {
        List<Post> posts = new ArrayList<>();
        List<StoredPostRow> storedPosts = jdbc.query("""
                SELECT p.*,m.topic,m.stored_name FROM feed_posts p
                LEFT JOIN feed_post_meta m ON m.post_id=p.id ORDER BY p.id DESC LIMIT 50
                """, (rs, index) -> new StoredPostRow(rs.getLong("id"), rs.getString("user_uid"),
                rs.getString("display_name"), rs.getString("content"), rs.getString("created_at"),
                rs.getString("topic"), rs.getString("stored_name")));
        for (StoredPostRow row : storedPosts) {
            String key = "u" + row.id();
            String uid = row.userUid();
            String author = row.displayName();
            String stored = row.storedName();
            String topic = row.topic();
            posts.add(new Post(key, author, initials(author), "tone-user", relativeTime(row.createdAt()),
                    row.content(), topic == null ? "灵感随笔" : topic,
                    count("SELECT COUNT(*) FROM feed_likes WHERE post_key=?", key),
                    userUid != null && count("SELECT COUNT(*) FROM feed_likes WHERE post_key=? AND user_uid=?", key, userUid) > 0,
                    uid.equals(userUid), true, false,
                    count("SELECT COUNT(*) FROM feed_comments WHERE post_key=?", key),
                    stored == null ? null : "/media/" + row.id()));
        }
        posts.add(basePost("s1", "阿岚", "AL", "tone-sun", "2 分钟前", "今天的云像一封没有写完的信。走到公司楼下，还是忍不住站了五分钟。", "城市日常", "sunset", 128, false, userUid));
        posts.add(basePost("s2", "南窗", "NW", "tone-wood", "18 分钟前", "把阳台改成了一个小小的工作角。阳光、咖啡和一本读了一半的书，周末就应该是这样的节奏。", "生活方式", "desk", 91, true, userUid));
        posts.add(basePost("s3", "小满", "XM", "tone-run", "43 分钟前", "周末城市骑行 32 公里完成。风有点大，但每个拐弯都值得。", "运动记录", "ride", 73, false, userUid));
        posts.add(basePost("s4", "鹿野", "LY", "tone-camera", "1 小时前", "最近迷上用相机记录城市里的小小细节。招牌、脚步声、陌生人笑着挥手，都是故事。", "摄影", "street", 56, true, userUid));
        return posts;
    }

    private Post basePost(String key, String author, String initials, String tone, String time, String text,
                          String topic, String visual, long baseLikes, boolean large, String userUid) {
        return new Post(key, author, initials, tone, time, text, topic,
                baseLikes + count("SELECT COUNT(*) FROM feed_likes WHERE post_key=?", key),
                userUid != null && count("SELECT COUNT(*) FROM feed_likes WHERE post_key=? AND user_uid=?", key, userUid) > 0,
                false, false, large, count("SELECT COUNT(*) FROM feed_comments WHERE post_key=?", key),
                "/images/feed-" + visual + ".svg");
    }

    private List<TopicStat> topicStats() {
        List<TopicStat> stats = new ArrayList<>();
        for (String topic : TOPICS) {
            int total = topicTotal(topic);
            if (total > 0) stats.add(new TopicStat(topic, total));
        }
        stats.sort(Comparator.comparingInt(TopicStat::count).reversed());
        return stats;
    }

    private int topicTotal(String topic) {
        int base = switch (topic) {
            case "城市日常", "生活方式", "运动记录", "摄影" -> 1;
            default -> 0;
        };
        return base + count("SELECT COUNT(*) FROM feed_post_meta WHERE topic=?", topic);
    }

    private boolean matches(Post post, String keyword) {
        String needle = keyword.toLowerCase(Locale.ROOT);
        return (post.text() + " " + post.author() + " " + post.topic()).toLowerCase(Locale.ROOT).contains(needle);
    }

    private boolean postExists(String key) {
        if (key.matches("u\\d+")) return count("SELECT COUNT(*) FROM feed_posts WHERE id=?", Long.parseLong(key.substring(1))) > 0;
        return List.of("s1", "s2", "s3", "s4").contains(key);
    }

    private Map<String, List<FeedComment>> commentsByPost() {
        Map<String, List<FeedComment>> result = new LinkedHashMap<>();
        jdbc.query("SELECT * FROM feed_comments ORDER BY id DESC", rs -> {
            String key = rs.getString("post_key");
            String name = rs.getString("display_name");
            result.computeIfAbsent(key, k -> new ArrayList<>()).add(new FeedComment(initials(name), name,
                    rs.getString("content"), displayTime(rs.getString("created_at"))));
        });
        return result;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private String initials(String name) {
        return name == null || name.isBlank() ? "风" : name.substring(0, Math.min(2, name.length()));
    }

    private String relativeTime(String iso) {
        try {
            Duration elapsed = Duration.between(Instant.parse(iso), Instant.now());
            if (elapsed.isNegative() || elapsed.toMinutes() < 1) return "刚刚";
            if (elapsed.toHours() < 1) return elapsed.toMinutes() + " 分钟前";
            if (elapsed.toHours() < 24) return elapsed.toHours() + " 小时前";
            return DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai")).format(Instant.parse(iso));
        } catch (Exception ex) { return iso == null ? "" : iso; }
    }

    private String displayTime(String iso) {
        try { return COMMENT_TIME.format(Instant.parse(iso)); }
        catch (Exception ex) { return iso == null ? "" : iso; }
    }

    private String extensionOf(String filename) {
        if (filename == null) return "";
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    @GetMapping("/login")
    public String loginPage(@RequestParam(required = false) String next, HttpSession session, Model model) {
        if (session.getAttribute("consumerUid") != null) return "redirect:" + safeNext(next);
        model.addAttribute("next", safeNext(next));
        return "login";
    }

    @PostMapping("/login")
    public String login(@RequestParam String phone, @RequestParam String password,
                        @RequestParam(required = false) String next, HttpSession session, Model model) {
        SiteAccounts.AuthResult result = accounts.login(phone, password);
        if (!result.success()) {
            model.addAttribute("error", result.message());
            model.addAttribute("phone", phone);
            model.addAttribute("next", safeNext(next));
            return "login";
        }
        establishSession(session, result);
        return "redirect:" + (next == null || next.isBlank() ? "/" : safeNext(next));
    }

    @GetMapping("/register")
    public String registerPage(@RequestParam(required = false) String next, HttpSession session, Model model) {
        if (session.getAttribute("consumerUid") != null) return "redirect:/";
        model.addAttribute("next", safeNext(next));
        return "register";
    }

    @PostMapping("/register")
    public String register(@RequestParam String phone, @RequestParam String password,
                           @RequestParam String displayName, @RequestParam(required = false) String next,
                           HttpSession session, Model model) {
        SiteAccounts.AuthResult result = accounts.register(phone, password, displayName);
        if (!result.success()) {
            model.addAttribute("error", result.message());
            model.addAttribute("phone", phone);
            model.addAttribute("displayName", displayName);
            model.addAttribute("next", safeNext(next));
            return "register";
        }
        establishSession(session, result);
        return "redirect:" + (next == null || next.isBlank() ? "/" : safeNext(next));
    }

    private void establishSession(HttpSession session, SiteAccounts.AuthResult account) {
        session.setAttribute("consumerUid", account.userUid());
        session.setAttribute("consumerPhone", account.phone());
        session.setAttribute("consumerName", account.displayName());
        if (account.adProfileId() == null) session.removeAttribute("adProfileId");
        else session.setAttribute("adProfileId", account.adProfileId());
    }

    private String safeNext(String next) {
        if (next == null || next.isBlank() || !next.startsWith("/") || next.startsWith("//") || next.contains("\\")) return "/";
        return next;
    }

    @PostMapping("/logout")
    public String logout(HttpSession session) {
        session.removeAttribute("consumerUid");
        session.removeAttribute("consumerPhone");
        session.removeAttribute("consumerName");
        session.removeAttribute("adProfileId");
        return "redirect:/";
    }

    @PostMapping("/api/impression")
    @ResponseBody
    public Map<String, Object> impression(@RequestBody EventRequest event, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return Map.of("accepted", false, "costCents", 0, "message", "用户未登录");
        AdPlatformClient.EventResult result = record("IMPRESSION", event, userUid);
        return Map.of("accepted", result.accepted(), "costCents", result.costCents(), "message", result.message());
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
        model.addAttribute("events", jdbc.query("SELECT * FROM media_events ORDER BY id DESC LIMIT 30",
                (rs, i) -> new EventRow(rs.getString("event_type"), rs.getLong("ad_id"), rs.getInt("cost_cents"),
                        rs.getString("created_at"), rs.getString("platform_message"))));
        Integer revenue = jdbc.queryForObject("SELECT COALESCE(SUM(cost_cents),0) FROM media_events", Integer.class);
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

    public record Post(String key, String author, String initials, String tone, String time, String text,
                       String topic, long likeCount, boolean liked, boolean owned, boolean userPost, boolean large,
                       int commentCount, String imageUrl) {
        public String likeLabel() { return NumberFormat.getIntegerInstance(Locale.US).format(likeCount); }
    }
    public record FeedComment(String initial, String displayName, String content, String createdAt) { }
    private record StoredPostRow(long id, String userUid, String displayName, String content, String createdAt,
                                 String topic, String storedName) { }
    public record TopicStat(String name, int count) { }
    public record HotSearch(String keyword, String label) { }
    public record EventRequest(String serveToken, long adId, long campaignId) { }
    public record EventRow(String eventType, long adId, int costCents, String createdAt, String platformMessage) { }
}
