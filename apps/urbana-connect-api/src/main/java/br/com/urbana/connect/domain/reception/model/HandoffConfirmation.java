package br.com.urbana.connect.domain.reception.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Durable outbound confirmation for a human handoff. The transcript record is
 * written as soon as the queue accepts the conversation; this record tracks
 * whether the customer actually received the deterministic message on the
 * channel, independently from internal notifications. Claiming before sending
 * and keeping the claim after a channel success guarantee at most one send per
 * confirmation even with concurrent webhooks or a persistence failure.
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
        Instant lastAttemptAt,
        Instant claimedAt) {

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
                now, now, null, 0, null, null);
    }

    public boolean delivered() {
        return sentAt != null;
    }

    public boolean claimed() {
        return claimedAt != null;
    }

    public HandoffConfirmation claim(Instant now) {
        Objects.requireNonNull(now, "now");
        if (delivered() || claimed()) {
            throw new IllegalStateException("handoff confirmation is not claimable");
        }
        return new HandoffConfirmation(id, handoffId, conversationId, contactId, text,
                createdAt, now, sentAt, attempts, lastAttemptAt, now);
    }

    public HandoffConfirmation sent(Instant now) {
        Objects.requireNonNull(now, "now");
        return new HandoffConfirmation(id, handoffId, conversationId, contactId, text,
                createdAt, now, now, attempts + 1, now, null);
    }

    public HandoffConfirmation attemptFailed(Instant now) {
        Objects.requireNonNull(now, "now");
        return new HandoffConfirmation(id, handoffId, conversationId, contactId, text,
                createdAt, now, sentAt, attempts + 1, now, null);
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
