package br.com.urbana.connect.domain.minorsconsent.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Immutable text of the minors consent term. The SHA-256 hash is computed over
 * the exact UTF-8 text that the guardian reads, so a later edit can never keep
 * the old acceptance valid by accident.
 */
public record MinorConsentTerms(String version, String text, String hash) {
    public static final String OFFICIAL_EMAIL = "juridico@urbanadobrasil.com";
    public static final String OFFICIAL_PHONE = "(83) 98213-9699";

    public MinorConsentTerms {
        version = require(version, "version");
        text = require(text, "text");
        hash = require(hash, "hash");
        if (!hash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("terms hash must be a lowercase SHA-256 hex value");
        }
        if (!hash.equals(sha256(text))) {
            throw new IllegalArgumentException("terms hash does not match the stored text");
        }
    }

    public static MinorConsentTerms of(String version, String text) {
        String checkedText = require(text, "text");
        return new MinorConsentTerms(version, checkedText, sha256(checkedText));
    }

    public static String sha256(String value) {
        Objects.requireNonNull(value, "value");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("unable to hash the consent term", failure);
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
