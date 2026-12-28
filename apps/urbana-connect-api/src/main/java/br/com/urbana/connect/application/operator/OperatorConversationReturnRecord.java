package br.com.urbana.connect.application.operator;

import java.time.Instant;
import java.util.Objects;

/**
 * Durable reservation and result of one operator return-to-Urba request.
 * The idempotency key itself is never stored; only its SHA-256 digest is the
 * document identity. The fingerprint binds the key to author, contact, action
 * and expected conversation version.
 */
public record OperatorConversationReturnRecord(
        String keyHash,
        String actorId,
        String contactId,
        String conversationId,
        String action,
        long expectedVersion,
        State state,
        Outcome outcome,
        String ownership,
        String resumeStatus,
        String resumeId,
        long resultingVersion,
        String proactiveStatus,
        boolean proactiveDelivered,
        Instant createdAt,
        Instant updatedAt) {

    public static final String ACTION_RETURN_TO_URBA = "return_to_urba";

    public enum State { RESERVED, COMPLETED }

    public enum Outcome {
        URBA_CONFIRMED,
        URBA_ALREADY_RETURNED,
        HUMAN_REFUSED,
        HUMAN_FAILED,
        VERSION_CONFLICT,
        UNCERTAIN
    }

    public OperatorConversationReturnRecord {
        require(keyHash, "keyHash");
        require(actorId, "actorId");
        require(contactId, "contactId");
        require(conversationId, "conversationId");
        require(action, "action");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("expectedVersion must be non-negative");
        }
        if (state == State.COMPLETED && outcome == null) {
            throw new IllegalArgumentException("completed return requires an outcome");
        }
    }

    public static OperatorConversationReturnRecord reserve(String keyHash, String actorId,
                                                           String contactId, String conversationId,
                                                           long expectedVersion, Instant now) {
        return new OperatorConversationReturnRecord(keyHash, actorId, contactId, conversationId,
                ACTION_RETURN_TO_URBA, expectedVersion, State.RESERVED, null, null, null, null,
                0, null, false, now, now);
    }

    public boolean matches(String actorId, String contactId, String action, long expectedVersion) {
        return this.actorId.equals(actorId)
                && this.contactId.equals(contactId)
                && this.action.equals(action)
                && this.expectedVersion == expectedVersion;
    }

    public OperatorConversationReturnRecord complete(Outcome outcome, String ownership,
                                                     String resumeStatus, String resumeId,
                                                     long resultingVersion, String proactiveStatus,
                                                     boolean proactiveDelivered, Instant now) {
        return new OperatorConversationReturnRecord(keyHash, actorId, contactId, conversationId,
                action, expectedVersion, State.COMPLETED, Objects.requireNonNull(outcome, "outcome"),
                ownership, resumeStatus, resumeId, resultingVersion, proactiveStatus,
                proactiveDelivered, createdAt, Objects.requireNonNull(now, "now"));
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
