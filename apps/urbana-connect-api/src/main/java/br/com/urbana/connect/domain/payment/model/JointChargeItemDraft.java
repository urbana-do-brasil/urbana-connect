package br.com.urbana.connect.domain.payment.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Immutable snapshot of one explicit contracting unit and the acceptance
 * evidence that authorized it. The charge never re-reads mutable conversation
 * state to decide what the client accepted.
 */
public record JointChargeItemDraft(
        String contractingUnitId,
        String conversationId,
        String serviceType,
        String serviceName,
        String environmentLabel,
        String environmentSourceMessageId,
        String termsPresentationId,
        String termsResource,
        String termsVersion,
        String acceptanceMessageId,
        String acceptanceEventId,
        String acceptanceTextExact,
        Instant acceptedAt,
        BigDecimal amount) {

    public JointChargeItemDraft {
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        conversationId = require(conversationId, "conversationId");
        serviceType = require(serviceType, "serviceType");
        serviceName = require(serviceName, "serviceName");
        environmentLabel = require(environmentLabel, "environmentLabel");
        environmentSourceMessageId = require(environmentSourceMessageId, "environmentSourceMessageId");
        termsPresentationId = require(termsPresentationId, "termsPresentationId");
        termsResource = require(termsResource, "termsResource");
        termsVersion = require(termsVersion, "termsVersion");
        acceptanceMessageId = require(acceptanceMessageId, "acceptanceMessageId");
        acceptanceEventId = require(acceptanceEventId, "acceptanceEventId");
        acceptanceTextExact = require(acceptanceTextExact, "acceptanceTextExact");
        acceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt");
        amount = Objects.requireNonNull(amount, "amount");
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
