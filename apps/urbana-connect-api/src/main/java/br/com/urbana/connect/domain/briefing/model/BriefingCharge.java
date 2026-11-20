package br.com.urbana.connect.domain.briefing.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Released-payment projection used by the briefing. This is the narrow seam
 * that future independent-unit charges (#71) must implement: one briefing
 * subject is identified by a stable contracting unit, while the token only
 * locates the server-side charge that is currently released.
 */
public record BriefingCharge(
        String chargeId,
        String contractingUnitId,
        String conversationId,
        String contactId,
        String serviceType,
        BriefingReleaseStatus releaseStatus) {

    public BriefingCharge {
        chargeId = require(chargeId, "chargeId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        serviceType = require(serviceType, "serviceType");
        releaseStatus = Objects.requireNonNull(releaseStatus, "releaseStatus");
    }

    public boolean released() {
        return releaseStatus == BriefingReleaseStatus.RELEASED;
    }

    public boolean reviewPending() {
        return releaseStatus == BriefingReleaseStatus.REVIEW_REQUIRED;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
