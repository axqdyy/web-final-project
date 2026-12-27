package com.adx.ecommerce;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Component
public class DataInitializer implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;

    public DataInitializer(JdbcTemplate jdbc, DataSource dataSource) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
    }

    @Override
    public void run(ApplicationArguments args) {
        migrateLegacyViews();
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        if (count != null && count > 0) {
            return;
        }

        jdbc.update("INSERT INTO users(username,password_hash,display_name,role) VALUES(?,?,?,?)",
                "merchant", Passwords.hash("demo123"), "星河数码运营", "MERCHANT");
        jdbc.update("INSERT INTO users(username,password_hash,display_name,role) VALUES(?,?,?,?)",
                "beauty", Passwords.hash("demo123"), "柔光美妆运营", "MERCHANT");

        long merchantId = idByUsername("merchant");
        long beautyId = idByUsername("beauty");
        jdbc.update("INSERT INTO merchants(user_id,external_ref,company_name) VALUES(?,?,?)",
                merchantId, "EM-001", "星河数码");
        jdbc.update("INSERT INTO merchants(user_id,external_ref,company_name) VALUES(?,?,?)",
                beautyId, "EM-002", "柔光美妆");
        long starMerchant = jdbc.queryForObject(
                "SELECT id FROM merchants WHERE external_ref='EM-001'", Long.class);
        long softMerchant = jdbc.queryForObject(
                "SELECT id FROM merchants WHERE external_ref='EM-002'", Long.class);

        String now = Instant.now().toString();
        List<Object[]> products = List.of(
                new Object[]{starMerchant, "星光 X1 Pro", "把夜色拍成银幕",
                        "旗舰影像手机，搭载高感光主摄与全天候续航，适合旅行、人像和视频创作。",
                        "手机数码", "手机,旗舰,拍照,高性能", 499900, "violet", "◐", now},
                new Object[]{softMerchant, "云柔修护面霜", "敏感肌的轻润修护",
                        "轻盈不黏腻的夜间修护配方，帮助缓解干燥，让肌肤保持稳定水润。",
                        "美妆个护", "护肤,保湿,面霜,敏感肌", 26900, "rose", "✦", now},
                new Object[]{starMerchant, "城市轻跑鞋 2.0", "让每一步更轻一点",
                        "透气织物鞋面与回弹中底，通勤、慢跑都能保持轻快。",
                        "运动户外", "跑鞋,运动,轻量,透气", 45900, "lime", "↗", now},
                new Object[]{starMerchant, "晨光迷你咖啡机", "两分钟，唤醒清晨",
                        "紧凑型意式咖啡机，20Bar 萃取压力，适合小户型和办公室。",
                        "家居生活", "咖啡机,家居,早餐,小型", 89900, "amber", "●", now},
                new Object[]{starMerchant, "静界 Air 降噪耳机", "把通勤调成静音",
                        "自适应主动降噪与空间音频，单次续航 10 小时。",
                        "手机数码", "耳机,降噪,音乐,通勤", 129900, "blue", "◉", now},
                new Object[]{starMerchant, "拾光口袋相机", "轻装记录远方",
                        "一英寸传感器与翻转屏，支持 4K Vlog，把旅行灵感随身收藏。",
                        "手机数码", "相机,旅行,vlog,摄影", 369900, "cyan", "▣", now}
        );
        for (Object[] p : products) {
            jdbc.update("""
                    INSERT INTO products(merchant_id,name,subtitle,description,category,tags,
                        price_cents,accent,emoji,active,created_at)
                    VALUES(?,?,?,?,?,?,?,?,?,1,?)
                    """, p);
        }
    }

    private void migrateLegacyViews() {
        if (!tableExists("product_views")) return;
        boolean old = columnExists("product_views", "visitor_id");
        if (old && !columnExists("product_views", "user_uid")) {
            jdbc.execute("ALTER TABLE product_views RENAME COLUMN visitor_id TO user_uid");
        }
        if (old) {
            jdbc.update("DELETE FROM product_views");
        }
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

    private long idByUsername(String username) {
        return jdbc.queryForObject("SELECT id FROM users WHERE username=?", Long.class, username);
    }
}
