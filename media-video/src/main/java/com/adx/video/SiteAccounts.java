package com.adx.video;

import jakarta.annotation.PostConstruct;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Local membership for this media site. Credentials never leave this database.
 * Only the shopping platform writes consumer registrations and interest profiles.
 */
@Component
public class SiteAccounts {
    private static final String SITE_PREFIX = "VIDEO";
    private static final int ITERATIONS = 120_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final AdPlatformClient platform;

    public SiteAccounts(JdbcTemplate jdbc, AdPlatformClient platform) {
        this.jdbc = jdbc;
        this.platform = platform;
    }

    @PostConstruct
    void seedDemoAccounts() {
        seedDemo("USR-DEMO-001", "13800000001", "星辰");
        seedDemo("USR-DEMO-002", "13800000002", "柔光");
    }

    public AuthResult register(String rawPhone, String rawPassword, String rawDisplayName) {
        String phone = rawPhone == null ? "" : rawPhone.trim();
        String password = rawPassword == null ? "" : rawPassword;
        String displayName = rawDisplayName == null ? "" : rawDisplayName.trim();
        if (!phone.matches("1\\d{10}")) return AuthResult.failed("请输入 11 位手机号");
        if (password.length() < 6) return AuthResult.failed("密码至少 6 位");
        if (displayName.isBlank()) displayName = "新用户";
        if (displayName.length() > 20) displayName = displayName.substring(0, 20);
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM site_accounts WHERE phone=?", Integer.class, phone);
        if (exists != null && exists > 0) return AuthResult.failed("该手机号已在本站注册，请直接登录");
        String uid = newLocalUid();
        try {
            jdbc.update("""
                    INSERT INTO site_accounts(user_uid,phone,password_hash,display_name,ad_profile_id,status,created_at)
                    VALUES(?,?,?,?,NULL,'ACTIVE',?)
                    """, uid, phone, hash(password), displayName, Instant.now().toString());
        } catch (DataIntegrityViolationException ex) {
            return AuthResult.failed("该手机号已在本站注册，请直接登录");
        }
        String adProfileId = resolveAndLink(new LocalAccount(uid, phone, displayName, null, "ACTIVE"));
        return new AuthResult(true, uid, phone, displayName, adProfileId, "成功");
    }

    public AuthResult login(String rawPhone, String password) {
        String phone = rawPhone == null ? "" : rawPhone.trim();
        List<LocalAccount> rows = jdbc.query("""
                SELECT user_uid,phone,password_hash,display_name,ad_profile_id,status
                FROM site_accounts WHERE phone=?
                """, (rs, i) -> new LocalAccount(rs.getString("user_uid"), rs.getString("phone"),
                rs.getString("display_name"), rs.getString("ad_profile_id"), rs.getString("status"),
                rs.getString("password_hash")), phone);
        if (rows.isEmpty() || !matches(password == null ? "" : password, rows.getFirst().passwordHash())) {
            return AuthResult.failed("手机号或密码不正确");
        }
        LocalAccount account = rows.getFirst();
        if (!"ACTIVE".equals(account.status())) return AuthResult.failed("账号已停用");
        String adProfileId = account.adProfileId();
        if (adProfileId == null || adProfileId.isBlank()) {
            adProfileId = resolveAndLink(account);
        }
        return new AuthResult(true, account.userUid(), account.phone(), account.displayName(),
                adProfileId, "成功");
    }

    /** Retry a read-only profile lookup for an already signed-in local account. */
    public String ensureAdProfile(String userUid) {
        if (userUid == null) return null;
        List<LocalAccount> rows = jdbc.query("""
                SELECT user_uid,phone,password_hash,display_name,ad_profile_id,status
                FROM site_accounts WHERE user_uid=?
                """, (rs, i) -> new LocalAccount(rs.getString("user_uid"), rs.getString("phone"),
                rs.getString("display_name"), rs.getString("ad_profile_id"), rs.getString("status"),
                rs.getString("password_hash")), userUid);
        if (rows.isEmpty() || !"ACTIVE".equals(rows.getFirst().status())) return null;
        LocalAccount account = rows.getFirst();
        if (account.adProfileId() != null && !account.adProfileId().isBlank()) return account.adProfileId();
        return resolveAndLink(account);
    }

    private String resolveAndLink(LocalAccount account) {
        String profileUid = platform.resolveProfile(account.phone());
        if (profileUid == null || profileUid.isBlank()) return null;
        jdbc.update("UPDATE site_accounts SET ad_profile_id=? WHERE user_uid=? AND ad_profile_id IS NULL",
                profileUid, account.userUid());
        return profileUid;
    }

    private void seedDemo(String uid, String phone, String name) {
        jdbc.update("""
                INSERT OR IGNORE INTO site_accounts
                    (user_uid,phone,password_hash,display_name,ad_profile_id,status,created_at)
                VALUES(?,?,?,?,?,'ACTIVE',?)
                """, uid, phone, hash("demo123"), name, uid, Instant.now().toString());
    }

    private String newLocalUid() {
        String uid;
        do {
            uid = SITE_PREFIX + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        } while (jdbc.queryForObject("SELECT COUNT(*) FROM site_accounts WHERE user_uid=?", Integer.class, uid) > 0);
        return uid;
    }

    private static String hash(String raw) {
        try {
            byte[] salt = new byte[16];
            RANDOM.nextBytes(salt);
            byte[] value = derive(raw, salt);
            return ITERATIONS + ":" + Base64.getEncoder().encodeToString(salt)
                    + ":" + Base64.getEncoder().encodeToString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("密码初始化失败", ex);
        }
    }

    private static boolean matches(String raw, String encoded) {
        try {
            String[] parts = encoded.split(":");
            byte[] salt = Base64.getDecoder().decode(parts[1]);
            byte[] expected = Base64.getDecoder().decode(parts[2]);
            return MessageDigest.isEqual(expected, derive(raw, salt));
        } catch (Exception ex) {
            return false;
        }
    }

    private static byte[] derive(String raw, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(raw.toCharArray(), salt, ITERATIONS, 256);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    }

    public record AuthResult(boolean success, String userUid, String phone, String displayName,
                             String adProfileId, String message) {
        static AuthResult failed(String message) {
            return new AuthResult(false, null, null, null, null, message);
        }
    }

    private record LocalAccount(String userUid, String phone, String displayName,
                                String adProfileId, String status, String passwordHash) {
        LocalAccount(String userUid, String phone, String displayName, String adProfileId, String status) {
            this(userUid, phone, displayName, adProfileId, status, "");
        }
    }
}
