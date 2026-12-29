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
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Controller
public class NewsController {
    private static final List<String> SECTIONS = List.of("城市", "科技", "生活", "文化", "旅行");
    private static final DateTimeFormatter COMMENT_TIME = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private final AdPlatformClient platform;
    private final JdbcTemplate jdbc;
    private final SiteAccounts accounts;
    private final String slotCode;

    public NewsController(AdPlatformClient platform, JdbcTemplate jdbc, SiteAccounts accounts,
                          @Value("${app.slot-code}") String slotCode) {
        this.platform = platform;
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.slotCode = slotCode;
    }

    @GetMapping("/")
    public String home(@RequestParam(required = false) String section,
                       @RequestParam(required = false) String q,
                       @RequestParam(required = false) String view,
                       @RequestParam(required = false) String subscribed,
                       @RequestParam(required = false) String newsletterError,
                       HttpSession session, Model model) {
        String userUid = (String) session.getAttribute("consumerUid");
        boolean savedView = "saved".equals(view);
        if (savedView && userUid == null) return "redirect:/login?next=/?view=saved";
        Set<Integer> savedIds = bookmarkedIds(userUid);
        String activeSection = section != null && SECTIONS.contains(section) ? section : "";
        String keyword = q == null ? "" : q.trim();
        List<Article> pool = new ArrayList<>(articles());
        if (savedView) pool.removeIf(article -> !savedIds.contains(article.id()));
        if (!activeSection.isBlank()) {
            String selected = activeSection;
            pool.removeIf(article -> !article.section().equals(selected));
        }
        if (!keyword.isBlank()) pool.removeIf(article -> !matches(article, keyword));
        boolean browseMode = savedView || !activeSection.isBlank() || !keyword.isBlank();
        Article lead = browseMode || pool.isEmpty() ? null : pool.get(0);
        if (lead != null) pool.remove(0);
        model.addAttribute("articles", pool);
        model.addAttribute("lead", lead);
        model.addAttribute("browseMode", browseMode);
        model.addAttribute("savedView", savedView);
        model.addAttribute("activeSection", activeSection);
        model.addAttribute("sections", SECTIONS);
        model.addAttribute("q", keyword);
        model.addAttribute("resultCount", pool.size() + (lead == null ? 0 : 1));
        model.addAttribute("trending", List.of(articles().get(6), articles().get(4), articles().get(1), articles().get(8)));
        model.addAttribute("issueDate", DateTimeFormatter.ofPattern("yyyy.MM.dd")
                .withZone(ZoneId.of("Asia/Shanghai")).format(Instant.now()));
        model.addAttribute("savedIds", savedIds);
        model.addAttribute("savedCount", savedIds.size());
        model.addAttribute("subscribed", subscribed != null);
        model.addAttribute("newsletterError", newsletterError != null);
        String adProfileId = (String) session.getAttribute("adProfileId");
        if (userUid != null && (adProfileId == null || adProfileId.isBlank())) {
            adProfileId = accounts.ensureAdProfile(userUid);
            if (adProfileId != null) session.setAttribute("adProfileId", adProfileId);
        }
        model.addAttribute("ad", !browseMode && adProfileId != null
                ? platform.request(slotCode, adProfileId) : null);
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        model.addAttribute("consumerPhone", session.getAttribute("consumerPhone"));
        return "index";
    }

    @GetMapping("/article/{id}")
    public String article(@PathVariable int id, HttpSession session, Model model) {
        Article article = findArticle(id);
        String userUid = (String) session.getAttribute("consumerUid");
        List<Comment> comments = comments(id);
        model.addAttribute("article", article);
        model.addAttribute("bookmarked", bookmarkedIds(userUid).contains(id));
        model.addAttribute("comments", comments);
        model.addAttribute("related", articles().stream()
                .filter(item -> item.section().equals(article.section()) && item.id() != article.id())
                .limit(2).toList());
        model.addAttribute("consumerUid", userUid);
        model.addAttribute("consumerName", session.getAttribute("consumerName"));
        model.addAttribute("consumerPhone", session.getAttribute("consumerPhone"));
        model.addAttribute("savedCount", bookmarkedIds(userUid).size());
        model.addAttribute("issueDate", DateTimeFormatter.ofPattern("yyyy.MM.dd")
                .withZone(ZoneId.of("Asia/Shanghai")).format(Instant.now()));
        return "article";
    }

    @PostMapping("/article/{id}/bookmark")
    public String bookmark(@PathVariable int id, HttpSession session) {
        String userUid = (String) session.getAttribute("consumerUid");
        if (userUid == null) return "redirect:/login?next=/article/" + id;
        findArticle(id);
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
        if (userUid == null) return "redirect:/login?next=/article/" + id;
        findArticle(id);
        String text = content == null ? "" : content.trim();
        if (!text.isBlank()) {
            jdbc.update("""
                    INSERT INTO article_comments(article_key,user_uid,display_name,content,created_at)
                    VALUES(?,?,?,?,?)
                    """, String.valueOf(id), userUid, String.valueOf(session.getAttribute("consumerName")),
                    text.substring(0, Math.min(500, text.length())), Instant.now().toString());
        }
        return "redirect:/article/" + id + "#discussion";
    }

    @PostMapping("/newsletter")
    public String newsletter(@RequestParam String email) {
        String address = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (address.length() > 120 || !address.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}")) {
            return "redirect:/?newsletterError=1#letter";
        }
        jdbc.update("INSERT OR IGNORE INTO newsletter_subscribers(email,created_at) VALUES(?,?)",
                address, Instant.now().toString());
        return "redirect:/?subscribed=1#letter";
    }

    private boolean matches(Article article, String keyword) {
        String needle = keyword.toLowerCase(Locale.ROOT);
        return (article.title() + " " + article.summary() + " " + article.section() + " "
                + article.author() + " " + article.body()).toLowerCase(Locale.ROOT).contains(needle);
    }

    private Set<Integer> bookmarkedIds(String userUid) {
        if (userUid == null) return Set.of();
        Set<Integer> ids = new HashSet<>();
        jdbc.query("SELECT article_key FROM bookmarks WHERE user_uid=?", rs -> {
            try { ids.add(Integer.parseInt(rs.getString("article_key"))); } catch (NumberFormatException ignored) { }
        }, userUid);
        return ids;
    }

    private List<Comment> comments(int articleId) {
        return jdbc.query("""
                SELECT display_name,content,created_at FROM article_comments
                WHERE article_key=? ORDER BY id DESC LIMIT 50
                """, (rs, i) -> new Comment(rs.getString("display_name"), rs.getString("content"),
                displayTime(rs.getString("created_at"))), String.valueOf(articleId));
    }

    private String displayTime(String iso) {
        try { return COMMENT_TIME.format(Instant.parse(iso)); }
        catch (Exception ex) { return iso == null ? "" : iso; }
    }

    private List<Article> articles() {
        return List.of(
            new Article(1, "城市", "城市醒来之前，他们在做什么？",
                "清晨四点半，面包房的第一炉香气、环卫车驶过湿润街道的声音，以及地铁检修工最后一遍确认——城市的一天，从这些不被看见的时刻开始。",
                "08", "dawn", "林深度", """
                清晨四点半，街灯还亮着。面包房的师傅推开后门，第一炉可颂刚好在烤箱里鼓起金黄的边。他说，一座城市真正醒来之前，先要有人替它点一盏灯。

                四十七岁的环卫工周师傅已经扫完整整两条街。他熟悉每一棵梧桐落叶的脾气，也记得哪家早餐铺会准时在五点十分升起蒸汽。“路上没人说话，但声音其实很多。”他停下来，让我们听扫帚擦过地面的沙沙声。

                六点整，第一班地铁驶出车库。检修工小林沿着轨道走完最后一圈，在记录本上写下“正常”。这份工作很少被人看见，却关系着接下来十几个小时里，数百万人的抵达。

                太阳从楼群之间升起来，早餐铺前排起队，公交车载着睡眼惺忪的人穿过路口。城市看起来像是一瞬间热闹起来的，其实，它被无数双手慢慢叫醒。
                """),
            new Article(2, "科技", "把计算装进口袋：移动影像的下一站",
                "从记录到创作，手机镜头正在重新定义每个人表达世界的方式。更大的传感器与更自然的交互，让专业影像走出摄影棚。",
                "06", "lens", "周行", """
                十年前，我们用手机拍下一张“能看清”的照片；今天，口袋里的设备已经能完成从取景、计算到剪辑的全部流程。移动影像的竞争，正在从参数表转向真实的使用感受。

                更大的传感器、更聪明的光影算法，让夜晚不再只有噪点。但真正变化的是人的角色：过去需要团队协作的短片，如今一个人也能在通勤路上完成。

                技术并没有让摄影变得简单，它只是把门槛往后挪了一点。镜头该对准哪里、故事从哪里开始，仍然取决于拿起设备的人。

                当工具越来越安静地退到身后，创作才真正走到前面。移动影像的下一站，也许不是更复杂的计算，而是让表达变得更自然。
                """),
            new Article(3, "生活", "慢下来之后，我们重新发现一杯咖啡",
                "效率之外，厨房里的两分钟也能成为一天的温柔开场。从磨豆到萃取，每个步骤都能让节奏慢下来。",
                "05", "coffee", "沈一禾", """
                一杯咖啡并不需要复杂的仪式。可当我们愿意在水烧开的两分钟里什么都不做，时间似乎就有了形状。

                磨豆机转动的声音、热水接触咖啡粉时升起的香气，都在提醒我们：此刻可以只做一件事。许多受访者说，手冲带来的松弛感，来自它不能被加速。

                咖啡馆主理人阿南把这种状态称为“可预期的慢”。水会一滴一滴落下，香气会按时抵达，而在结果揭晓之前，你只需要等待。

                效率让生活走得更快，偶尔的慢却让我们记得为什么出发。明天早晨，不妨给自己留出一杯咖啡的时间。
                """),
            new Article(4, "旅行", "向北一千公里，看秋天如何铺满原野",
                "沿着铁路和河流出发，在光线变化里寻找季节的纹理。当列车穿过金色原野，时间也仿佛慢了一拍。",
                "07", "autumn", "陆遥", """
                列车一路向北，窗外的颜色在某个清晨忽然改变。先是杨树梢头的一抹浅金，接着是大片大片的赭黄，从山脚一直铺到天际。

                在地图上，这不过是一条向北延伸的线；坐在车窗前，秋天却有了具体的速度。稻田向后倒退，河流在阳光下转弯，放羊的人抬头看了一眼列车，又低下头去。

                我们在一个小站下车。空气里有秸秆和泥土被阳光晒暖的味道。旅店老板说，这里的秋天很短，只有二十多天，“所以每天都要认真看”。

                旅行的意义有时并不在目的地，而在沿途逐渐打开的心境。当列车穿过金色原野，那些被日常磨钝的感受，也一点点重新变得清晰。
                """),
            new Article(5, "城市", "一条旧街的第二次青春：从菜市场到社区客厅",
                "城市更新正在从大拆大建转向细微改造。修旧如旧的街巷里，居民重新成为街区生活的主人。",
                "06", "market", "林深度", """
                上午九点，修鞋铺的老陈把摊子支到骑楼下。隔壁新开的面包店端来一杯咖啡，他摆摆手，还是喝自己搪瓷缸里的茶。这样的画面，如今每天都在这条老街上发生。

                两年前，这里曾差点被整体拆除。规划师入户走访了三个多月，最后决定保留原有街巷肌理，只对房屋结构、管线和公共空间做细致修补。

                空置的粮站被改造成社区客厅，周末有读书会，工作日则有老人来这里量血压、下棋。菜市场也重新设计了摊位和排水，烟火气还在，环境却清爽了许多。

                城市更新不是把生活赶走，而是让熟悉的人继续留下来。老街的第二次青春，并没有变成另一个陌生地方，它只是更从容地接住了新的日子。
                """),
            new Article(6, "科技", "当机器开始理解一句玩笑",
                "语言模型越来越擅长对答，但幽默、隐喻与弦外之音，正在成为检验理解能力的新标尺。",
                "05", "voice", "周行", """
                “你吃饭了吗？”在大多数语境里，这是一句问候；在某些时刻，它又可能是逐客令。人类听懂的从来不只是字面，而是语气、关系与当时的情境。

                研究团队给模型设置了一个新的测试：不是续写一句笑话，而是判断一句反讽究竟在夸人还是调侃。结果比预期更难，模型能识别字面矛盾，却时常错过说话人的真实意图。

                研究者认为，幽默像一面镜子，照出机器是否真正理解世界的常识。会讲笑话不代表理解了笑话，能接住话里的分寸感才是关键。

                让机器理解一句玩笑，并不是要它学会逗乐，而是希望它在回答问题之前，先听懂语言背后那个具体的人。
                """),
            new Article(7, "文化", "年轻人重新走进线下书店",
                "在算法推荐之外，一间可以慢慢翻书的屋子，正在成为都市人的精神落脚点。",
                "05", "books", "苏间", """
                周五晚上七点，独立书店“纸上”的灯亮起来。十几张折叠椅很快坐满，有人读书，有人只是听邻座聊最近看到的小说。

                过去几年，线下书店一度被认为会被屏幕取代。但越来越多的年轻人重新推门进来，他们寻找的不只是书，还有偶然遇见一本书的惊喜，以及和陌生人共享一段安静时间的可能。

                店长把选书叫作“无法被搜索的推荐”。书架尽头一张手写便签，可能就是某位读者与一本书相遇的全部理由。

                算法擅长猜你喜欢，书店却常常给你没想到的答案。在一排排书脊之间慢慢走，我们重新拥有了选择，也重新拥有了停留。
                """),
            new Article(8, "生活", "把周末还给自己：三个人的“离线”练习",
                "关掉提醒、走进公园、约朋友吃一顿不看手机的饭。他们试着在忙碌的缝隙里，划出一块不被安排的时间。",
                "05", "weekend", "沈一禾", """
                应禾把手机调成了灰色屏幕，并关掉除电话外的所有通知。第一个周六，她在一个小时内下意识地点开又退出同一个应用七次。

                “后来我去楼下走了两圈，发现桂花已经开了。”她说，那种不被消息推着走的感觉，像给周末重新装回了边框。

                另外两位受访者选择了更具体的方式：有人和家人约定吃饭时手机放进玄关的小篮子，有人每周日下午固定去公园写生。规则很小，却让时间重新变得可感。

                离线不是拒绝连接，而是主动决定把注意力放在哪里。把周末还给自己，也许只需要从一件不被打断的小事开始。
                """),
            new Article(9, "旅行", "在海边小镇，时间按潮汐计算",
                "退潮时去礁石边散步，涨潮时回窗边读书。旅人不看手表，只看海水今天走到了哪里。",
                "06", "tide", "陆遥", """
                到海边小镇的第一个早晨，房东没有给行程表，只在冰箱上贴了一张潮汐时刻：上午九点退潮，下午三点涨潮。在这里，时间不是数字，而是海水离岸的远近。

                退潮后，礁石间露出许多小小的水洼，里面有寄居蟹、海葵和被浪磨圆的玻璃。赶海的老人熟门熟路，我们跟着他走，第一次注意到脚下潮水的纹理。

                涨潮前，我们回到住处。窗户朝西，书读累了就抬头看远处返港的船。没有人催促下一站去哪儿，整座小镇都按着海的节奏呼吸。

                离开时，房东说：“下次来，记得先看月亮。”我们这才明白，潮汐不只是海的日程，也在悄悄教人如何安排自己的生活。
                """)
        );
    }

    private Article findArticle(int id) {
        return articles().stream().filter(article -> article.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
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
                (rs, i) -> new EventRow(rs.getString("event_id"), rs.getString("event_type"), rs.getLong("ad_id"),
                        rs.getString("slot_code"), rs.getInt("cost_cents"), rs.getString("created_at"),
                        rs.getString("platform_message"))));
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
        return Map.of("site", "media-news", "status", "UP");
    }

    private AdPlatformClient.EventResult record(String type, EventRequest event, String userUid) {
        String eventId = UUID.randomUUID().toString();
        String occurredAt = Instant.now().toString();
        AdPlatformClient.EventResult result = platform.report(eventId, type, event.serveToken(), occurredAt);
        jdbc.update("""
                INSERT INTO media_events(event_id,ad_id,campaign_id,serve_token,slot_code,
                    event_type,cost_cents,platform_message,created_at)
                VALUES(?,?,?,?,?,?,?,?,?)
                """, eventId, event.adId(), event.campaignId(), event.serveToken(), slotCode,
                type, result.costCents(), result.message() + " / " + userUid, occurredAt);
        return result;
    }

    private String money(int cents) {
        return "¥" + BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString();
    }

    public record Article(int id, String section, String title, String summary, String readingMinutes,
                          String cover, String author, String body) {
        public List<String> paragraphs() {
            return java.util.Arrays.stream(body.split("\\n\\s*\\n"))
                    .map(String::trim).filter(part -> !part.isBlank()).toList();
        }
    }
    public record Comment(String displayName, String content, String createdAt) { }
    public record EventRequest(String serveToken, long adId, long campaignId) { }
    public record EventRow(String eventId, String eventType, long adId, String slotCode,
                           int costCents, String createdAt, String platformMessage) { }
}
