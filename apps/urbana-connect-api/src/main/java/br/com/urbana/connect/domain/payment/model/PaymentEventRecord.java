package br.com.urbana.connect.domain.payment.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/** Durable provider event identifier used for at-least-once delivery deduplication. */
public record PaymentEventRecord(
        String eventId,
        String provider,
        String providerChargeId,
        String eventType,
        String providerStatus,
        BigDecimal value,
        String externalReference,
        String payloadHash,
        Instant receivedAt) {

    public PaymentEventRecord {
        eventId = require(eventId, "eventId");
        provider = require(provider, "provider");
        eventType = require(eventType, "eventType");
        receivedAt = Objects.requireNonNull(receivedAt, "receivedAt");
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
