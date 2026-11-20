package br.com.urbana.connect.domain.briefing.model;

import java.time.Instant;
import java.util.Objects;

/** Browser-bound session created only after a valid WhatsApp proof. */
public record BriefingAccessSession(
        String id,
        String chargeId,
        String contactId,
        String browserHash,
        Instant createdAt,
        Instant expiresAt,
        Instant revokedAt) {

    public BriefingAccessSession {
        id = require(id, "id");
        chargeId = require(chargeId, "chargeId");
        contactId = require(contactId, "contactId");
        browserHash = require(browserHash, "browserHash");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public boolean active(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
