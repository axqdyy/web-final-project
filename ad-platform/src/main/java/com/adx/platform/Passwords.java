package com.adx.platform;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

final class Passwords {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int ITERATIONS = 120_000;

    private Passwords() {
    }

    static String hash(String raw) {
        try {
            byte[] salt = new byte[16];
            RANDOM.nextBytes(salt);
            byte[] hash = derive(raw, salt);
            return ITERATIONS + ":" + Base64.getEncoder().encodeToString(salt)
                    + ":" + Base64.getEncoder().encodeToString(hash);
        } catch (Exception ex) {
            throw new IllegalStateException("密码初始化失败", ex);
        }
    }

    static boolean matches(String raw, String encoded) {
        try {
            String[] parts = encoded.split(":");
            byte[] actual = derive(raw, Base64.getDecoder().decode(parts[1]));
            return MessageDigest.isEqual(Base64.getDecoder().decode(parts[2]), actual);
        } catch (Exception ex) {
            return false;
        }
    }

    private static byte[] derive(String raw, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(raw.toCharArray(), salt, ITERATIONS, 256);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded();
    }
}
