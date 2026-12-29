package com.adx.video;

import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Controller
public class VideoController {
    private static final Set<String> VIDEO_EXTENSIONS = Set.of("mp4", "webm", "ogg");
    private static final DateTimeFormatter COMMENT_TIME = DateTimeFormatter.ofPattern("MM月dd日 HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private final AdPlatformClient platform;
    private final JdbcTemplate jdbc;
    private final SiteAccounts accounts;
    private final String slotCode;
    private final Path uploadDirectory = Paths.get("data", "video", "uploads").toAbsolutePath().normalize();

    public VideoController(AdPlatformClient platform, JdbcTemplate jdbc, SiteAccounts accounts,
                           @Value("${app.slot-code}") String slotCode) {
        this.platform = platform;
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.slotCode = slotCode;
    }

    @GetMapping("/")
    public String home(@RequestParam(required = false) String q,
                       @RequestParam(required = false) String comments,
                       @RequestParam(required = false) String published,
                       @RequestParam(required = false) String upload,
                       HttpSession session, Model model) {
        return renderHome(session, model, q, comments, published, upload != null, null, null);
    }

    private String renderHome(HttpSession session, Model model, String q, String comments,
                              String published, Boolean uploadOpen, String uploadError,
                              Map<String, String> draft) {
        String userUid = (String) session.getAttribute("consumerUid");
        String keyword = q == null ? "" : q.trim();
        List<VideoPost> allVideos = videos(userUid);
        List<VideoPost> visible = keyword.isBlank() ? allVideos : allVideos.stream()
                .filter(video -> matches(video, keyword)).toList();
        model.addAttribute("videos", visible);
        model.addAttribute("allCount", allVideos.size());
        model.addAttribute("commentsByVideo", commentsByVideo());
        String adProfileId = (String) session.getAttribute("adProfileId");
        if (userUid != null && (adProfileId == null || adProfileId.isBlank())) {
            adProfileId = accounts.ensureAdProfile(userUid);
            if (adProfileId != null) session.setAttribute("adProfileId", adProfileId);
        }
        model.addAttribute("ad", keyword.isBlank() && adProfileId != null
                ? platform.request(slotCode, adProfileId) : null);
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        model.addAttribute("consumerPhone", session.getAttribute("consumerPhone"));
        model.addAttribute("q", keyword);
        model.addAttribute("openComments", comments);
        model.addAttribute("published", published != null);
        model.addAttribute("uploadOpen", Boolean.TRUE.equals(uploadOpen) && userUid != null);
        model.addAttribute("uploadError", uploadError);
        model.addAttribute("draftCaption", draft == null ? "" : draft.getOrDefault("caption", ""));
        model.addAttribute("draftTags", draft == null ? "" : draft.getOrDefault("tags", ""));
        model.addAttribute("trendingTags", List.of(
                new TagLink("日落", "12.6万人在看"), new TagLink("雨夜", "8.4万人在看"),
                new TagLink("咖啡", "6.1万人在看"), new TagLink("奔跑", "4.8万人在看")));
        model.addAttribute("featuredCreators", List.of(
                new Creator("seed:shanye", "山野放映室", "山", "把四季拍成缓慢的诗", "dusk"),
                new Creator("seed:ashu", "阿树的城市漫游", "树", "收集城市里安静的光", "rain"),
                new Creator("seed:cat", "一只早起的猫", "猫", "咖啡、晨光与慢生活", "coffee")));
        return "index";
    }

    @PostMapping("/videos/upload")
    public String upload(@RequestParam String caption,
                         @RequestParam(required = false, defaultValue = "") String tags,
                         @RequestParam("file") MultipartFile file,
                         HttpSession session, Model model) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        String text = caption == null ? "" : caption.trim();
        String tagText = normalizeTags(tags);
        Map<String, String> draft = Map.of("caption", text, "tags", tagText);
        String error = validateUpload(text, tagText, file);
        if (error != null) {
            return renderHome(session, model, null, null, null, true, error, draft);
        }
        String extension = extensionOf(file.getOriginalFilename());
        String storedName = UUID.randomUUID() + "." + extension;
        Path target = uploadDirectory.resolve(storedName).normalize();
        try {
            Files.createDirectories(uploadDirectory);
            if (!target.startsWith(uploadDirectory)) throw new IOException("Invalid upload path");
            try (InputStream input = file.getInputStream()) {
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
            }
            jdbc.update("""
                    INSERT INTO video_uploads(user_uid,display_name,caption,tags,original_name,stored_name,
                        content_type,size_bytes,created_at) VALUES(?,?,?,?,?,?,?,?,?)
                    """, userUid, String.valueOf(session.getAttribute("consumerName")), text, tagText,
                    safeOriginalName(file.getOriginalFilename()), storedName, file.getContentType(),
                    file.getSize(), Instant.now().toString());
        } catch (Exception ex) {
            try { Files.deleteIfExists(target); } catch (IOException ignored) { }
            return renderHome(session, model, null, null, null, true, "保存作品时出了点问题，请稍后重试", draft);
        }
        return "redirect:/?published=1";
    }

    private String validateUpload(String caption, String tags, MultipartFile file) {
        if (caption.isBlank()) return "写一句标题，让大家知道这一刻的故事";
        if (caption.length() > 80) return "标题请控制在 80 个字以内";
        if (tags.length() > 80) return "标签请控制在 80 个字以内";
        if (file == null || file.isEmpty()) return "请选择要发布的视频文件";
        if (file.getSize() > 80L * 1024 * 1024) return "视频大小请控制在 80 MB 以内";
        String ext = extensionOf(file.getOriginalFilename());
        if (!VIDEO_EXTENSIONS.contains(ext)) return "暂时支持 MP4、WebM 和 OGG 视频";
        String contentType = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        if (!contentType.isEmpty() && !contentType.startsWith("video/") && !contentType.equals("application/octet-stream")) {
            return "请选择有效的视频文件";
        }
        return null;
    }

    @GetMapping("/media/{id}")
    public ResponseEntity<InputStreamResource> media(@PathVariable long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT stored_name,content_type,size_bytes FROM video_uploads WHERE id=?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Map<String, Object> row = rows.get(0);
        String storedName = String.valueOf(row.get("stored_name"));
        if (!storedName.matches("[a-f0-9-]+\\.(mp4|webm|ogg)")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Path path = uploadDirectory.resolve(storedName).normalize();
        if (!path.startsWith(uploadDirectory) || !Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        try {
            MediaType type = MediaType.parseMediaType(String.valueOf(row.get("content_type")));
            return ResponseEntity.ok().contentType(type)
                    .contentLength(Files.size(path))
                    .header(HttpHeaders.CACHE_CONTROL, "public, max-age=86400")
                    .body(new InputStreamResource(Files.newInputStream(path)));
        } catch (IOException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    @PostMapping("/videos/{key}/like")
    public String like(@PathVariable String key, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        if (!videoExists(key)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM video_likes WHERE video_key=? AND user_uid=?",
                Integer.class, key, userUid);
        if (exists != null && exists > 0) {
            jdbc.update("DELETE FROM video_likes WHERE video_key=? AND user_uid=?", key, userUid);
        } else {
            jdbc.update("INSERT INTO video_likes(video_key,user_uid,created_at) VALUES(?,?,?)",
                    key, userUid, Instant.now().toString());
        }
        return "redirect:/#video-" + key;
    }

    @PostMapping("/creators/follow")
    public String follow(@RequestParam String authorKey, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        if (!authorKey.matches("(seed|member):[A-Za-z0-9_-]+") || authorKey.equals("member:" + compactUid(userUid))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM video_follows WHERE user_uid=? AND author_key=?",
                Integer.class, userUid, authorKey);
        if (exists != null && exists > 0) {
            jdbc.update("DELETE FROM video_follows WHERE user_uid=? AND author_key=?", userUid, authorKey);
        } else {
            jdbc.update("INSERT INTO video_follows(user_uid,author_key,created_at) VALUES(?,?,?)",
                    userUid, authorKey, Instant.now().toString());
        }
        return "redirect:/#discover";
    }

    @PostMapping("/videos/{key}/comments")
    public String comment(@PathVariable String key, @RequestParam String content, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login";
        if (!videoExists(key)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String text = content == null ? "" : content.trim();
        if (!text.isBlank()) {
            jdbc.update("""
                    INSERT INTO video_comments(video_key,user_uid,display_name,content,created_at)
                    VALUES(?,?,?,?,?)
                    """, key, userUid, String.valueOf(session.getAttribute("consumerName")),
                    text.substring(0, Math.min(500, text.length())), Instant.now().toString());
        }
        return "redirect:/?comments=" + key + "#video-" + key;
    }

    private List<VideoPost> videos(String userUid) {
        List<VideoPost> result = new ArrayList<>();
        List<UploadRow> uploads = jdbc.query(
                "SELECT id,user_uid,display_name,caption,tags FROM video_uploads ORDER BY id DESC LIMIT 30",
                (rs, index) -> new UploadRow(rs.getLong("id"), rs.getString("user_uid"),
                        rs.getString("display_name"), rs.getString("caption"), rs.getString("tags")));
        for (UploadRow upload : uploads) {
            String key = "u" + upload.id();
            String uid = upload.userUid();
            String authorKey = "member:" + compactUid(uid);
            String author = upload.displayName();
            String rawTags = upload.tags() == null ? "" : upload.tags();
            boolean own = uid.equals(userUid);
            result.add(new VideoPost(key, author, authorKey, initials(author), upload.caption(),
                    rawTags, tagList(rawTags), "upload", "原创",
                    count("SELECT COUNT(*) FROM video_likes WHERE video_key=?", key),
                    userUid != null && count("SELECT COUNT(*) FROM video_likes WHERE video_key=? AND user_uid=?", key, userUid) > 0,
                    count("SELECT COUNT(*) FROM video_comments WHERE video_key=?", key), false, "", false,
                    own, true, "/media/" + upload.id(), "发布者：原创影像"));
        }
        addSeed(result, userUid, "v1", "山野放映室", "shanye", "在风里等一场日落", "#旅行 #治愈系风景", "日落", "dusk",
                128400, 246000, "日暮时分，把脚步交给山风。这一刻不需要旁白，光落在哪里，哪里就是今天的目的地。");
        addSeed(result, userUid, "v2", "阿树的城市漫游", "ashu", "雨停以后，街角像一部老电影", "#城市记录 #街头摄影", "雨夜", "rain",
                86300, 118000, "雨后的柏油路把霓虹拉得很长。撑伞的人走过，城市的倒影轻轻晃了一下。");
        addSeed(result, userUid, "v3", "一只早起的猫", "cat", "咖啡豆醒来以后的声音", "#咖啡 #慢生活", "咖啡", "coffee",
                42100, 63500, "第一缕香气从磨豆机里漫出来。先别急着赶路，让清晨在杯子里慢慢醒来。");
        addSeed(result, userUid, "v4", "小满去运动", "xiaoman", "沿着江边跑进秋天", "#跑步 #运动日常", "奔跑", "run",
                31600, 42800, "风从江面吹过来，脚步声和呼吸渐渐同频。不是为了抵达，只是想和自己多跑一段。");
        return result;
    }

    private void addSeed(List<VideoPost> result, String userUid, String key, String author, String authorId,
                         String caption, String tags, String visual, String scene, long baseLikes,
                         long baseFollowers, String description) {
        String authorKey = "seed:" + authorId;
        long likes = baseLikes + count("SELECT COUNT(*) FROM video_likes WHERE video_key=?", key);
        boolean liked = userUid != null && count("SELECT COUNT(*) FROM video_likes WHERE video_key=? AND user_uid=?", key, userUid) > 0;
        boolean followed = userUid != null && count("SELECT COUNT(*) FROM video_follows WHERE user_uid=? AND author_key=?", userUid, authorKey) > 0;
        long followers = baseFollowers + count("SELECT COUNT(*) FROM video_follows WHERE author_key=?", authorKey);
        result.add(new VideoPost(key, author, authorKey, initials(author), caption, tags, tagList(tags), visual,
                scene, likes, liked, count("SELECT COUNT(*) FROM video_comments WHERE video_key=?", key),
                followed, formatCount(followers), userUid != null, false, false, null, description));
    }

    private boolean matches(VideoPost video, String keyword) {
        String needle = keyword.toLowerCase(Locale.ROOT).replace("#", "");
        return (video.caption() + " " + video.tags() + " " + video.author() + " " + video.visual())
                .toLowerCase(Locale.ROOT).replace("#", "").contains(needle);
    }

    private boolean videoExists(String key) {
        if (key.matches("u\\d+")) {
            return count("SELECT COUNT(*) FROM video_uploads WHERE id=?", Long.parseLong(key.substring(1))) > 0;
        }
        return List.of("v1", "v2", "v3", "v4").contains(key);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private Map<String, List<Comment>> commentsByVideo() {
        Map<String, List<Comment>> result = new LinkedHashMap<>();
        jdbc.query("SELECT * FROM video_comments ORDER BY id DESC", rs -> {
            String key = rs.getString("video_key");
            String name = rs.getString("display_name");
            result.computeIfAbsent(key, k -> new ArrayList<>()).add(new Comment(name, initials(name),
                    rs.getString("content"), displayTime(rs.getString("created_at"))));
        });
        return result;
    }

    private String displayTime(String iso) {
        try {
            return COMMENT_TIME.format(Instant.parse(iso));
        } catch (Exception ex) {
            return iso == null ? "" : iso;
        }
    }

    private List<String> tagList(String tags) {
        if (tags == null || tags.isBlank()) return List.of();
        return Arrays.stream(tags.replace("#", " ").trim().split("\\s+"))
                .filter(tag -> !tag.isBlank()).distinct().limit(5).toList();
    }

    private String normalizeTags(String tags) {
        if (tags == null) return "";
        return String.join(" ", tagList(tags));
    }

    private String extensionOf(String filename) {
        if (filename == null) return "";
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String safeOriginalName(String filename) {
        if (filename == null) return "upload";
        String name = filename.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        return name.length() > 120 ? name.substring(name.length() - 120) : name;
    }

    private String initials(String name) {
        return name == null || name.isBlank() ? "映" : name.substring(0, Math.min(1, name.length()));
    }

    private String compactUid(String uid) {
        return uid == null ? "unknown" : uid.replaceAll("[^A-Za-z0-9_]", "");
    }

    private String formatCount(long value) {
        if (value >= 10000) {
            return BigDecimal.valueOf(value / 10000.0).setScale(1, java.math.RoundingMode.HALF_UP)
                    .stripTrailingZeros().toPlainString() + "万";
        }
        return String.valueOf(value);
    }

    @GetMapping("/login")
    public String loginPage(@RequestParam(required = false) String next, HttpSession session, Model model) {
        if (session.getAttribute("consumerUid") != null) return "redirect:" + safeNext(next);
        model.addAttribute("next", safeNext(next));
        return "login";
    }

    @PostMapping("/login")
    public String login(@RequestParam String phone, @RequestParam String password,
                        @RequestParam(required = false) String next,
                        HttpSession session, Model model) {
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

    public record VideoPost(String key, String author, String authorKey, String avatar, String caption,
                            String tags, List<String> tagList, String visual, String scene, long likeCount,
                            boolean liked, int commentCount, boolean followed, String followLabel, boolean canFollow,
                            boolean own, boolean uploaded, String mediaUrl, String description) {
        public String likeLabel() { return formatCountValue(likeCount); }
        private static String formatCountValue(long value) {
            if (value >= 10000) {
                return BigDecimal.valueOf(value / 10000.0).setScale(1, java.math.RoundingMode.HALF_UP)
                        .stripTrailingZeros().toPlainString() + "万";
            }
            return String.valueOf(value);
        }
    }

    public record Comment(String displayName, String initial, String content, String createdAt) { }
    private record UploadRow(long id, String userUid, String displayName, String caption, String tags) { }
    public record TagLink(String label, String heat) { }
    public record Creator(String authorKey, String name, String initial, String bio, String scene) { }
    public record EventRequest(String serveToken, long adId, long campaignId) { }
    public record EventRow(String eventType, long adId, int costCents, String createdAt, String platformMessage) { }
}
