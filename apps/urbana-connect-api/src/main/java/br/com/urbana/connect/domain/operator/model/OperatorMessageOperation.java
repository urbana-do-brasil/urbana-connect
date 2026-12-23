package br.com.urbana.connect.domain.operator.model;

import java.time.Instant;

/**
 * Durable idempotency reservation for one operator message. The key is bound
 * to the authenticated author, contact, operation and exact content digest
 * before the channel is called. Resending the same key is never allowed to
 * invoke the channel again.
 */
public record OperatorMessageOperation(
        String idempotencyKey,
        String actorId,
        String contactId,
        String conversationId,
        String action,
        String contentDigest,
        String text,
        String eventId,
        OperatorMessageOperationState state,
        String failureCode,
        Instant createdAt,
        Instant updatedAt,
        Instant attemptedAt,
        Instant completedAt,
        Instant reconciledAt) {

    public OperatorMessageOperation {
        idempotencyKey = require(idempotencyKey, "idempotencyKey");
        actorId = require(actorId, "actorId");
        contactId = require(contactId, "contactId");
        conversationId = require(conversationId, "conversationId");
        action = require(action, "action");
        contentDigest = require(contentDigest, "contentDigest");
        if (text == null) {
            throw new IllegalArgumentException("text is required");
        }
        eventId = require(eventId, "eventId");
        if (state == null) {
            throw new IllegalArgumentException("state is required");
        }
        createdAt = require(createdAt, "createdAt");
        updatedAt = require(updatedAt, "updatedAt");
    }

    public static OperatorMessageOperation reserved(String idempotencyKey, String actorId,
                                                     String contactId, String conversationId,
                                                     String action, String contentDigest, String text,
                                                     String eventId, Instant now) {
        return new OperatorMessageOperation(idempotencyKey, actorId, contactId, conversationId,
                action, contentDigest, text, eventId, OperatorMessageOperationState.RESERVED,
                null, now, now, null, null, null);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static Instant require(Instant value, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }
}
