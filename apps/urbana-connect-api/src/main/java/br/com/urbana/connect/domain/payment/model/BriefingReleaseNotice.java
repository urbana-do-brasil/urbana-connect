package br.com.urbana.connect.domain.payment.model;

import java.time.Instant;
import java.util.Objects;

/** Durable release notice intent. External delivery remains outside this slice. */
public record BriefingReleaseNotice(
        String id,
        String chargeId,
        String conversationId,
        String contactId,
        String status,
        Instant createdAt) {

    public static final String QUEUED = "QUEUED";

    public BriefingReleaseNotice {
        id = require(id, "id");
        chargeId = require(chargeId, "chargeId");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        status = require(status, "status");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public static BriefingReleaseNotice queued(PaymentCharge charge, Instant now) {
        return new BriefingReleaseNotice("release:" + charge.id(), charge.id(), charge.conversationId(),
                charge.contactId(), QUEUED, now);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
