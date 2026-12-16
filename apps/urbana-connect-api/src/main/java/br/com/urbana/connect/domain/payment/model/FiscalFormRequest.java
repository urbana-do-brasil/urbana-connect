package br.com.urbana.connect.domain.payment.model;

import java.time.Instant;
import java.util.Objects;

/** Private, expiring link used to collect fiscal data outside the conversation. */
public record FiscalFormRequest(
        String id,
        String tokenHash,
        String contactId,
        String conversationId,
        Instant expiresAt,
        Instant usedAt,
        Instant createdAt,
        Long orderRevision,
        String orderId,
        PaymentMethod paymentMethod) {

    public FiscalFormRequest(String id, String tokenHash, String contactId, String conversationId,
                             Instant expiresAt, Instant usedAt, Instant createdAt, Long orderRevision,
                             String orderId) {
        this(id, tokenHash, contactId, conversationId, expiresAt, usedAt, createdAt, orderRevision, orderId, null);
    }

    public FiscalFormRequest(String id, String tokenHash, String contactId, String conversationId,
                             Instant expiresAt, Instant usedAt, Instant createdAt) {
        this(id, tokenHash, contactId, conversationId, expiresAt, usedAt, createdAt, null, null);
    }

    public FiscalFormRequest(String id, String tokenHash, String contactId, String conversationId,
                             Instant expiresAt, Instant usedAt, Instant createdAt, Long orderRevision) {
        this(id, tokenHash, contactId, conversationId, expiresAt, usedAt, createdAt, orderRevision, null);
    }

    public FiscalFormRequest {
        id = require(id, "id");
        tokenHash = require(tokenHash, "tokenHash");
        contactId = require(contactId, "contactId");
        conversationId = require(conversationId, "conversationId");
        expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public boolean expired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    public boolean used() {
        return usedAt != null;
    }

    public boolean hasOrderScope() {
        return orderRevision != null || orderId != null;
    }

    public FiscalFormRequest markUsed(Instant now) {
        if (used()) {
            return this;
        }
        return new FiscalFormRequest(id, tokenHash, contactId, conversationId, expiresAt,
                Objects.requireNonNull(now, "now"), createdAt, orderRevision, orderId, paymentMethod);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
