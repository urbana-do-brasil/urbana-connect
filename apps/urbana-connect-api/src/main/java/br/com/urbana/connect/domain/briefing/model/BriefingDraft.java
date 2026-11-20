package br.com.urbana.connect.domain.briefing.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Customer-authored draft for one contracting unit. T04 deliberately keeps it
 * in DRAFT; submission and review belong to T05.
 */
public record BriefingDraft(
        String id,
        String chargeId,
        String contractingUnitId,
        String conversationId,
        String contactId,
        String serviceType,
        String architectId,
        String environmentName,
        java.math.BigDecimal widthMeters,
        java.math.BigDecimal lengthMeters,
        java.math.BigDecimal ceilingMeters,
        String notes,
        String status,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    public static final String DRAFT = "DRAFT";

    public BriefingDraft {
        id = require(id, "id");
        chargeId = require(chargeId, "chargeId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        serviceType = require(serviceType, "serviceType");
        status = require(status, "status");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        if (version < 0) {
            throw new IllegalArgumentException("version must be non-negative");
        }
        if (!DRAFT.equals(status)) {
            throw new IllegalArgumentException("T04 only supports DRAFT briefings");
        }
    }

    public static BriefingDraft empty(String id, String chargeId, String contractingUnitId,
                                      String conversationId, String contactId, String serviceType,
                                      String architectId, String environmentName, Instant now) {
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                blankToNull(architectId), blankToNull(environmentName), null, null, null, null,
                DRAFT, now, now, 0);
    }

    public BriefingDraft withContent(String environmentName, java.math.BigDecimal widthMeters,
                                     java.math.BigDecimal lengthMeters, java.math.BigDecimal ceilingMeters,
                                     String notes, Instant now) {
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                architectId, blankToNull(environmentName), widthMeters, lengthMeters, ceilingMeters,
                blankToNull(notes), status, createdAt, now, version + 1);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
