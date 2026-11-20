package br.com.urbana.connect.infrastructure.notice;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-GCM protection for the durable briefing locator. A locator is only a
 * pointer that must still pass the separate WhatsApp challenge; encrypting it
 * keeps the durable store from becoming a plaintext token database.
 */
public final class LocatorCipher {
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    public LocatorCipher(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException("urbana.notices.locator-key is required when notices are enabled");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("urbana.notices.locator-key must be base64", invalid);
        }
        if (decoded.length != 32) {
            throw new IllegalStateException(
                    "urbana.notices.locator-key must decode to a 32-byte AES-256 key");
        }
        this.key = new SecretKeySpec(decoded, "AES");
    }

    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            throw new IllegalArgumentException("locator must not be blank");
        }
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("unable to encrypt briefing locator", failure);
        }
    }

    public String decrypt(String protectedValue) {
        if (protectedValue == null || protectedValue.isBlank()) {
            throw new IllegalArgumentException("protected locator must not be blank");
        }
        byte[] combined;
        try {
            combined = Base64.getDecoder().decode(protectedValue);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("stored briefing locator is not valid base64", invalid);
        }
        if (combined.length <= IV_BYTES) {
            throw new IllegalStateException("stored briefing locator is incomplete");
        }
        byte[] iv = new byte[IV_BYTES];
        System.arraycopy(combined, 0, iv, 0, IV_BYTES);
        byte[] ciphertext = new byte[combined.length - IV_BYTES];
        System.arraycopy(combined, IV_BYTES, ciphertext, 0, ciphertext.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("stored briefing locator failed authentication", failure);
        }
    }
}
