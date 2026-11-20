package br.com.urbana.connect.domain.scheduling.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * Durable handoff intent for one approved contracting unit. The booking link
 * and the unit context are recorded together so the queue stays reproducible
 * even when the external agenda changes.
 *
 * <p>{@link #QUEUED} means the link exists only inside Urbana Connect.
 * {@link #SENT} means the outbound transport accepted the message; it is not a
 * booking confirmation. {@link #HANDOFF_READY} means the unit context can be
 * transferred to the architect after the link was accepted. The Google
 * reservation itself remains the only booking evidence and is verified
 * manually on an authorized agenda.</p>
 */
public record UnitSchedulingHandoff(
        String id,
        String briefingId,
        long briefingRevision,
        String chargeId,
        String contractingUnitId,
        String conversationId,
        String contactId,
        String architectId,
        String serviceType,
        String serviceName,
        String environmentName,
        String bookingUrl,
        String status,
        Instant queuedAt,
        Instant sentAt,
        Instant handoffReadyAt,
        String deliveryBlockedReason,
        Instant lastAttemptAt,
        int deliveryAttempts,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    public static final String QUEUED = "QUEUED";
    public static final String SENT = "SENT";
    public static final String HANDOFF_READY = "HANDOFF_READY";

    private static final Set<String> STATUSES = Set.of(QUEUED, SENT, HANDOFF_READY);

    public UnitSchedulingHandoff {
        id = require(id, "id");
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
        serviceName = require(serviceName, "serviceName");
        environmentName = blankToNull(environmentName);
        bookingUrl = require(bookingUrl, "bookingUrl");
        status = require(status, "status");
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("unsupported scheduling handoff status");
        }
        queuedAt = Objects.requireNonNull(queuedAt, "queuedAt");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        deliveryBlockedReason = blankToNull(deliveryBlockedReason);
        if (deliveryAttempts < 0 || version < 0) {
            throw new IllegalArgumentException("deliveryAttempts and version must not be negative");
        }
        switch (status) {
            case QUEUED -> {
                if (sentAt != null || handoffReadyAt != null) {
                    throw new IllegalArgumentException("a queued handoff cannot be sent or ready");
                }
            }
            case SENT -> {
                if (sentAt == null || handoffReadyAt != null) {
                    throw new IllegalArgumentException("a sent handoff requires sentAt and no handoff time");
                }
                if (deliveryBlockedReason != null) {
                    throw new IllegalArgumentException("a sent handoff cannot carry a delivery block");
                }
            }
            case HANDOFF_READY -> {
                if (sentAt == null || handoffReadyAt == null) {
                    throw new IllegalArgumentException("a ready handoff requires sent and handoff times");
                }
                if (deliveryBlockedReason != null) {
                    throw new IllegalArgumentException("a ready handoff cannot carry a delivery block");
                }
            }
            default -> throw new IllegalArgumentException("unsupported scheduling handoff status");
        }
    }

    public static UnitSchedulingHandoff queued(String id, String briefingId, long briefingRevision,
                                               String chargeId, String contractingUnitId,
                                               String conversationId, String contactId, String architectId,
                                               String serviceType, String serviceName, String environmentName,
                                               String bookingUrl, Instant now) {
        return new UnitSchedulingHandoff(id, briefingId, briefingRevision, chargeId, contractingUnitId,
                conversationId, contactId, architectId, serviceType, serviceName, environmentName,
                bookingUrl, QUEUED, now, null, null, null, null, 0, now, now, 0);
    }

    /** Records that the outbound transport accepted the link; this is not a booking. */
    public UnitSchedulingHandoff sent(Instant now) {
        requireStatus(QUEUED, "only a queued handoff can be sent");
        return new UnitSchedulingHandoff(id, briefingId, briefingRevision, chargeId, contractingUnitId,
                conversationId, contactId, architectId, serviceType, serviceName, environmentName,
                bookingUrl, SENT, queuedAt, Objects.requireNonNull(now, "now"), null, null, now,
                deliveryAttempts + 1, createdAt, now, version + 1);
    }

    /** Marks the unit context available to the architect after the link was sent. */
    public UnitSchedulingHandoff handoffReady(Instant now) {
        requireStatus(SENT, "only a sent handoff can become ready");
        return new UnitSchedulingHandoff(id, briefingId, briefingRevision, chargeId, contractingUnitId,
                conversationId, contactId, architectId, serviceType, serviceName, environmentName,
                bookingUrl, HANDOFF_READY, queuedAt, sentAt, Objects.requireNonNull(now, "now"), null,
                lastAttemptAt, deliveryAttempts, createdAt, now, version + 1);
    }

    /**
     * Keeps the handoff queued and records why automatic delivery was not
     * attempted. The link is never presented as sent when this happens.
     */
    public UnitSchedulingHandoff blocked(String reason, Instant now) {
        requireStatus(QUEUED, "only a queued handoff can be blocked");
        String normalized = require(reason, "reason");
        return new UnitSchedulingHandoff(id, briefingId, briefingRevision, chargeId, contractingUnitId,
                conversationId, contactId, architectId, serviceType, serviceName, environmentName,
                bookingUrl, QUEUED, queuedAt, null, null, normalized, Objects.requireNonNull(now, "now"),
                deliveryAttempts + 1, createdAt, now, version + 1);
    }

    public boolean isQueued() {
        return QUEUED.equals(status);
    }

    public boolean isSent() {
        return SENT.equals(status);
    }

    public boolean isHandoffReady() {
        return HANDOFF_READY.equals(status);
    }

    public String briefingRevisionKey() {
        return briefingId + ":" + briefingRevision;
    }

    private void requireStatus(String expected, String message) {
        if (!expected.equals(status)) {
            throw new IllegalStateException(message);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
