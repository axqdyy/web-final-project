package com.adx.platform;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Component
public class DataInitializer implements ApplicationRunner {
    private static final String SHOP_BASE_URL = "http://106.14.205.253:8081";
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;

    public DataInitializer(JdbcTemplate jdbc, DataSource dataSource) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
    }

    @Override
    public void run(ApplicationArguments args) {
        migrateLegacyIdentityColumns();
        cleanupUnusedSlots();
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
        migratePublicLandingUrls();
        removeLegacySeedMerchant();
        consumer("USR-DEMO-001", "13800000001", "星辰", "demo123", now());
        consumer("USR-DEMO-002", "13800000002", "柔光", "demo123", now());
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM members", Integer.class);
        if (count != null && count > 0) {
            return;
        }
        String now = Instant.now().toString();
        member("EM-001", "ECOMMERCE", "星河数码", "APPROVED", "merchant@stellar.demo", now);
        member("EM-002", "ECOMMERCE", "柔光美妆", "APPROVED", "beauty@softlight.demo", now);
        member("MEDIA-NEWS", "MEDIA", "今日透镜", "APPROVED", "ops@jinrilens.demo", now);
        member("MEDIA-FEED", "MEDIA", "微风广场", "APPROVED", "ops@breeze.demo", now);
        member("MEDIA-VIDEO", "MEDIA", "片刻映像", "APPROVED", "ops@moment.demo", now);

        user("admin", "平台系统管理员", "ADMIN", null);
        user("advertiser", "星河数码投放员", "ADVERTISER", "EM-001");
        user("beautyad", "柔光美妆投放员", "ADVERTISER", "EM-002");
        user("publisher", "今日透镜运营", "PUBLISHER", "MEDIA-NEWS");
        user("feedpub", "微风广场运营", "PUBLISHER", "MEDIA-FEED");
        user("videopub", "片刻映像运营", "PUBLISHER", "MEDIA-VIDEO");

        slot("MEDIA-NEWS", "NEWS-INLINE", "正文信息流", "INLINE_IMAGE", 1600);
        slot("MEDIA-FEED", "FEED-CARD", "动态信息流", "FEED_CARD", 1800);
        slot("MEDIA-VIDEO", "VIDEO-OVERLAY", "沉浸视频浮层", "VIDEO_OVERLAY", 2400);

        String start = Instant.now().minus(1, ChronoUnit.DAYS).toString();
        String end = Instant.now().plus(60, ChronoUnit.DAYS).toString();
        long phoneAd = ad("SEED-AD-001", "EM-001", "星河数码", "ECP-1",
                "星光 X1 Pro", "手机数码", "手机,旗舰,拍照,高性能",
                "夜色，也能成为作品", "星光 X1 Pro 旗舰影像手机，高感光夜拍与全天续航，把每个瞬间拍成银幕。",
                "IMAGE", "星空紫 · 夜拍手机主视觉", SHOP_BASE_URL + "/products/1?source=ad",
                200000, "APPROVED", now);
        long beautyAd = ad("SEED-AD-002", "EM-002", "柔光美妆", "ECP-2",
                "云柔修护面霜", "美妆个护", "护肤,保湿,面霜,敏感肌",
                "今夜，让肌肤轻一点", "云柔修护面霜，轻盈补水、舒缓干燥，敏感肌也能拥有稳定水润的晨与夜。",
                "IMAGE", "柔雾粉 · 面霜质感主视觉", SHOP_BASE_URL + "/products/2?source=ad",
                160000, "APPROVED", now);
        long headphoneAd = ad("SEED-AD-003", "EM-001", "星河数码", "ECP-5",
                "静界 Air 降噪耳机", "手机数码", "耳机,降噪,音乐,通勤",
                "把通勤，调成静音", "静界 Air 自适应降噪耳机，让音乐回到该有的纯净，专注从戴上开始。",
                "IMAGE", "深海蓝 · 通勤降噪主视觉", SHOP_BASE_URL + "/products/5?source=ad",
                100000, "APPROVED", now);
        ad("SEED-AD-004", "EM-001", "星河数码", "ECP-3",
                "城市轻跑鞋 2.0", "运动户外", "跑鞋,运动,轻量,透气",
                "城市很远，脚步很近", "轻量回弹，透气不闷，下一次出发从第一步开始。",
                "VIDEO", "青柠绿 · 城市奔跑视频封面", SHOP_BASE_URL + "/products/3?source=ad",
                120000, "PENDING", now);
        long cameraAd = ad("SEED-AD-005", "EM-001", "星河数码", "ECP-6",
                "拾光口袋相机", "手机数码", "相机,旅行,vlog,摄影",
                "轻装记录远方", "拾光口袋相机，一英寸大底与 4K Vlog，让旅途灵光随时被收藏。",
                "VIDEO", "冰川青 · 旅行 Vlog 封面", SHOP_BASE_URL + "/products/6?source=ad",
                180000, "APPROVED", now);

        campaign(phoneAd, "EM-001", "RUNNING", "CPM", 2200, 200000, 30000,
                start, end, "MEDIA-NEWS,MEDIA-FEED,MEDIA-VIDEO", "手机,旗舰,拍照,高性能", "手机数码", now);
        campaign(beautyAd, "EM-002", "RUNNING", "CPM", 1800, 160000, 24000,
                start, end, "MEDIA-NEWS,MEDIA-FEED,MEDIA-VIDEO", "护肤,保湿,面霜,敏感肌", "美妆个护", now);
        campaign(headphoneAd, "EM-001", "RUNNING", "CPC", 85, 100000, 15000,
                start, end, "MEDIA-NEWS,MEDIA-FEED,MEDIA-VIDEO", "耳机,降噪,音乐,通勤", "手机数码", now);
        campaign(cameraAd, "EM-001", "DRAFT", "CPM", 2600, 180000, 30000,
                null, null, "MEDIA-NEWS,MEDIA-FEED,MEDIA-VIDEO", "相机,旅行,vlog,摄影", "手机数码", now);
    }

    private void migrateLegacyIdentityColumns() {
        renameColumn("consumer_accounts", "virtual_phone", "phone");
        boolean migrated = false;
        migrated |= renameColumn("browse_events", "visitor_id", "user_uid");
        migrated |= renameColumn("interest_scores", "visitor_id", "user_uid");
        migrated |= renameColumn("ad_serves", "visitor_id", "user_uid");
        migrated |= renameColumn("ad_events", "visitor_id", "user_uid");
        if (migrated) {
            jdbc.update("DELETE FROM ad_events");
            jdbc.update("DELETE FROM ad_serves");
            jdbc.update("DELETE FROM interest_scores");
            jdbc.update("DELETE FROM browse_events");
        }
    }

    private void cleanupUnusedSlots() {
        if (!tableExists("ad_slots")) return;
        jdbc.update("""
                DELETE FROM ad_slots
                WHERE slot_code IN ('NEWS-SIDEBAR', 'FEED-BANNER', 'VIDEO-NATIVE')
                """);
    }

    private void migratePublicLandingUrls() {
        for (String legacyBase : new String[]{
                "http://localhost:8081",
                "http://127.0.0.1:8081",
                "https://shop.axqdyy.tech"
        }) {
            jdbc.update("""
                    UPDATE ads
                    SET landing_url = ? || substr(landing_url, ?)
                    WHERE landing_url LIKE ?
                    """, SHOP_BASE_URL, legacyBase.length() + 1, legacyBase + "%");
        }
    }

    /**
     * 早期版本用种子数据伪造了一条待审核会员"山海户外 EM-003"，
     * 它没有任何入驻申请来源，只是为了让待审核列表不为空。
     * 商家自助注册上线后，待审核会员由真实流程产生，这里把这条种子清理掉。
     * 只有在它没有关联任何广告、活动或平台账号时才删除，避免破坏已有业务数据。
     */
    private void removeLegacySeedMerchant() {
        Integer seeded = jdbc.queryForObject(
                "SELECT COUNT(*) FROM members WHERE external_ref='EM-003' AND name='山海户外'",
                Integer.class);
        if (seeded == null || seeded == 0) {
            return;
        }
        Integer referenced = jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM ads WHERE merchant_ref='EM-003')
                     + (SELECT COUNT(*) FROM campaigns WHERE advertiser_member_ref='EM-003')
                     + (SELECT COUNT(*) FROM platform_users u
                        JOIN members m ON m.id=u.member_id WHERE m.external_ref='EM-003')
                """, Integer.class);
        if (referenced != null && referenced > 0) {
            return;
        }
        jdbc.update("DELETE FROM members WHERE external_ref='EM-003' AND name='山海户外'");
    }

    private boolean renameColumn(String table, String from, String to) {
        if (tableExists(table) && columnExists(table, from) && !columnExists(table, to)) {
            jdbc.execute("ALTER TABLE " + table + " RENAME COLUMN " + from + " TO " + to);
            return true;
        }
        return false;
    }

    private boolean tableExists(String table) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name=?", Integer.class, table);
        return count != null && count > 0;
    }

    private boolean columnExists(String table, String column) {
        final boolean[] found = {false};
        jdbc.query("PRAGMA table_info(" + table + ")", rs -> {
            if (column.equals(rs.getString("name"))) found[0] = true;
        });
        return found[0];
    }

    private void consumer(String uid, String phone, String name, String password, String now) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM consumer_accounts WHERE phone=?", Integer.class, phone);
        if (exists != null && exists == 0) {
            jdbc.update("""
                    INSERT INTO consumer_accounts(user_uid,phone,password_hash,display_name,status,created_at)
                    VALUES(?,?,?,?,'ACTIVE',?)
                    """, uid, phone, Passwords.hash(password), name, now);
        }
    }

    private String now() {
        return Instant.now().toString();
    }

    private void member(String ref, String type, String name, String status, String contact, String now) {
        jdbc.update("INSERT INTO members(external_ref,member_type,name,status,contact,created_at) VALUES(?,?,?,?,?,?)",
                ref, type, name, status, contact, now);
    }

    private void user(String username, String displayName, String role, String memberRef) {
        Long memberId = memberRef == null ? null : jdbc.queryForObject(
                "SELECT id FROM members WHERE external_ref=?", Long.class, memberRef);
        jdbc.update("""
                INSERT INTO platform_users(username,password_hash,display_name,role,member_id)
                VALUES(?,?,?,?,?)
                """, username, Passwords.hash("demo123"), displayName, role, memberId);
    }

    private void slot(String mediaRef, String code, String name, String format, int baseCpm) {
        jdbc.update("""
                INSERT INTO ad_slots(media_ref,slot_code,slot_name,format,enabled,base_cpm_cents)
                VALUES(?,?,?,?,1,?)
                """, mediaRef, code, name, format, baseCpm);
    }

    private long ad(String sourceId, String merchantRef, String merchantName, String productRef,
                    String productName, String category, String tags, String title, String description,
                    String creativeType, String creativeValue, String landingUrl, int budget,
                    String reviewStatus, String now) {
        jdbc.update("""
                INSERT INTO ads(source_ad_id,merchant_ref,merchant_name,product_ref,product_name,
                    category,tags,title,description,creative_type,creative_value,landing_url,
                    requested_budget_cents,review_status,submitted_at,reviewed_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, sourceId, merchantRef, merchantName, productRef, productName, category, tags,
                title, description, creativeType, creativeValue, landingUrl, budget,
                reviewStatus, now, "APPROVED".equals(reviewStatus) ? now : null);
        return jdbc.queryForObject("SELECT id FROM ads WHERE source_ad_id=?", Long.class, sourceId);
    }

    private void campaign(long adId, String memberRef, String status, String billingType,
                          int bid, int budget, int dailyBudget, String start, String end,
                          String mediaCodes, String tags, String category, String now) {
        jdbc.update("""
                INSERT INTO campaigns(ad_id,advertiser_member_ref,status,billing_type,bid_cents,
                    total_budget_cents,daily_budget_cents,start_at,end_at,media_codes,target_tags,
                    category,spent_cents,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,0,?,?)
                """, adId, memberRef, status, billingType, bid, budget, dailyBudget,
                start, end, mediaCodes, tags, category, now, now);
    }
}
