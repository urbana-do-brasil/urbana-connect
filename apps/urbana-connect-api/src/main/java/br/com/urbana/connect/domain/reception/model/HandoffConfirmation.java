package br.com.urbana.connect.domain.reception.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Durable outbound confirmation for a human handoff. The transcript record is
 * written as soon as the queue accepts the conversation; this record tracks
 * whether the customer actually received the deterministic message on the
 * channel, independently from internal notifications.
 */
public record HandoffConfirmation(
        String id,
        String handoffId,
        String conversationId,
        String contactId,
        String text,
        Instant createdAt,
        Instant updatedAt,
        Instant sentAt,
        int attempts,
        Instant lastAttemptAt) {

    public HandoffConfirmation {
        require(id, "id");
        require(handoffId, "handoffId");
        require(conversationId, "conversationId");
        require(contactId, "contactId");
        require(text, "text");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must not be negative");
        }
    }

    public static HandoffConfirmation pending(String id, String handoffId, String conversationId,
                                               String contactId, String text, Instant now) {
        Objects.requireNonNull(now, "now");
        return new HandoffConfirmation(id, handoffId, conversationId, contactId, text,
                now, now, null, 0, null);
    }

    public boolean delivered() {
        return sentAt != null;
    }

    public HandoffConfirmation sent(Instant now) {
        Objects.requireNonNull(now, "now");
        return new HandoffConfirmation(id, handoffId, conversationId, contactId, text,
                createdAt, now, now, attempts + 1, now);
    }

    public HandoffConfirmation attemptFailed(Instant now) {
        Objects.requireNonNull(now, "now");
        return new HandoffConfirmation(id, handoffId, conversationId, contactId, text,
                createdAt, now, sentAt, attempts + 1, now);
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
