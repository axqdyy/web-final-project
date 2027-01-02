package com.adx.ecommerce;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 商家本地开户。
 *
 * 为什么单独抽成一个 Service，而不是在 Controller 里直接写两条 INSERT：
 * Spring 的 @Transactional 靠动态代理实现，同一个类内部的方法自调用不会经过代理，
 * 注解会静默失效。把需要事务的写库操作放到独立 Bean 里才能真正生效。
 *
 * 为什么调用平台的 HTTP 请求刻意放在事务之外：
 * SQLite 连接池上限为 1，如果在事务里发起网络调用，一旦平台响应缓慢，
 * 这条唯一的数据库连接会被长时间占用，整个电商站都会卡住。
 */
@Service
public class MerchantRegistrar {
    private final JdbcTemplate jdbc;

    public MerchantRegistrar(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 本地商家账号与商家档案要么同时写入，要么同时回滚。
     * 只写了 users 而没写 merchants，商家登录后会因为查不到档案被拦截器判 403。
     */
    @Transactional
    public long create(String username, String rawPassword, String displayName,
                       String merchantRef, String companyName) {
        jdbc.update("""
                INSERT INTO users(username,password_hash,display_name,role) VALUES(?,?,?,'MERCHANT')
                """, username, Passwords.hash(rawPassword), displayName);
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE username=?", Long.class, username);
        if (userId == null) {
            throw new IllegalStateException("商家账号写入失败");
        }
        jdbc.update("INSERT INTO merchants(user_id,external_ref,company_name) VALUES(?,?,?)",
                userId, merchantRef, companyName);
        return userId;
    }

    public boolean usernameTaken(String username) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE username=?", Integer.class, username);
        return count != null && count > 0;
    }

    /**
     * 平台生成的商家编号在本地应当是全新的。
     * 两个库各自独立，编号只在平台侧保证唯一，所以写库前必须再查一次，
     * 否则 merchants.external_ref 的 UNIQUE 约束会让整个事务回滚并抛出 500。
     */
    public boolean merchantRefTaken(String merchantRef) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM merchants WHERE external_ref=?", Integer.class, merchantRef);
        return count != null && count > 0;
    }
}
