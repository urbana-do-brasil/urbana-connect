package br.com.urbana.connect.application.security;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Deterministic six-digit proof delivered through the conversation, not in the link. */
public final class PrivateLinkCode {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String EPHEMERAL_LOCAL_SECRET = generateLocalSecret();

    private PrivateLinkCode() {
    }

    public static String configuredSecret(String secret, Environment environment) {
        if (secret != null && !secret.isBlank() && !"local-mvp-only".equals(secret.trim())) {
            return secret.trim();
        }
        if (environment.acceptsProfiles(Profiles.of("poc & !hml & !prod"))) {
            return EPHEMERAL_LOCAL_SECRET;
        }
        throw new IllegalStateException("PRIVATE_LINK_CODE_SECRET must be configured for private links");
    }

    private static String generateLocalSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    public static String issue(String secret, String linkToken) {
        if (secret == null || secret.isBlank() || linkToken == null || linkToken.isBlank()) {
            throw new IllegalStateException("private link code is not configured");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(linkToken.getBytes(StandardCharsets.UTF_8));
            int value = ((digest[0] & 0xff) << 24 | (digest[1] & 0xff) << 16
                    | (digest[2] & 0xff) << 8 | (digest[3] & 0xff)) & 0x7fffffff;
            return String.format("%06d", value % 1_000_000);
        } catch (Exception failure) {
            throw new IllegalStateException("unable to derive private link code", failure);
        }
    }

    public static boolean verify(String secret, String linkToken, String presented) {
        if (presented == null || !presented.matches("[0-9]{6}")) {
            return false;
        }
        return MessageDigest.isEqual(issue(secret, linkToken).getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}
