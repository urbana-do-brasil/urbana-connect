package br.com.urbana.connect.domain.briefing.model;

import java.time.Instant;
import java.util.Objects;

/**
 * A one-time WhatsApp challenge bound to a browser cookie, a released charge,
 * and the contact's stored channel address. Only the secret is hashed at rest.
 */
public record BriefingAccessChallenge(
        String id,
        String chargeId,
        String contactId,
        String browserHash,
        String publicRef,
        String codeHash,
        int attempts,
        int maxAttempts,
        BriefingAccessChallengeStatus status,
        Instant createdAt,
        Instant expiresAt,
        Instant verifiedAt) {

    public BriefingAccessChallenge {
        id = require(id, "id");
        chargeId = require(chargeId, "chargeId");
        contactId = require(contactId, "contactId");
        browserHash = require(browserHash, "browserHash");
        publicRef = require(publicRef, "publicRef");
        codeHash = require(codeHash, "codeHash");
        if (attempts < 0 || maxAttempts <= 0) {
            throw new IllegalArgumentException("attempt counters are invalid");
        }
        status = Objects.requireNonNull(status, "status");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public static BriefingAccessChallenge create(String id, String chargeId, String contactId,
                                                 String browserHash, String publicRef, String codeHash,
                                                 int maxAttempts, Instant now, Instant expiresAt) {
        return new BriefingAccessChallenge(id, chargeId, contactId, browserHash, publicRef, codeHash,
                0, maxAttempts, BriefingAccessChallengeStatus.PENDING, now, expiresAt, null);
    }

    public boolean active(Instant now) {
        return status == BriefingAccessChallengeStatus.PENDING && now.isBefore(expiresAt);
    }

    public BriefingAccessChallenge recordAttempt(Instant now) {
        int next = attempts + 1;
        BriefingAccessChallengeStatus nextStatus = next >= maxAttempts
                ? BriefingAccessChallengeStatus.REVOKED
                : status;
        return new BriefingAccessChallenge(id, chargeId, contactId, browserHash, publicRef, codeHash,
                next, maxAttempts, nextStatus, createdAt, expiresAt, verifiedAt);
    }

    public BriefingAccessChallenge verify(Instant now) {
        return new BriefingAccessChallenge(id, chargeId, contactId, browserHash, publicRef, codeHash,
                attempts, maxAttempts, BriefingAccessChallengeStatus.VERIFIED, createdAt, expiresAt, now);
    }

    public BriefingAccessChallenge revoke(Instant now) {
        return new BriefingAccessChallenge(id, chargeId, contactId, browserHash, publicRef, codeHash,
                attempts, maxAttempts, BriefingAccessChallengeStatus.REVOKED, createdAt, expiresAt, verifiedAt);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
