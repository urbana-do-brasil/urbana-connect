package br.com.urbana.connect.domain.scheduling.model;

import java.time.Instant;

/**
 * Minimal read model of an approved briefing revision. Scheduling must not
 * reach into the briefing review aggregate's internal state; it only needs the
 * unit context and the exact approved revision.
 */
public record ApprovedBriefingCandidate(
        String briefingId,
        long briefingRevision,
        String chargeId,
        String contractingUnitId,
        String conversationId,
        String contactId,
        String architectId,
        String serviceType,
        String environmentName,
        Instant reviewedAt) {

    public ApprovedBriefingCandidate {
        briefingId = require(briefingId, "briefingId");
        if (briefingRevision < 0) {
            throw new IllegalArgumentException("briefingRevision must not be negative");
        }
        chargeId = require(chargeId, "chargeId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        architectId = require(architectId, "architectId");
        serviceType = require(serviceType, "serviceType");
        environmentName = environmentName == null || environmentName.isBlank()
                ? null : environmentName.trim();
        reviewedAt = reviewedAt == null ? Instant.EPOCH : reviewedAt;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
