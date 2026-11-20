package br.com.urbana.connect.domain.notice.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Durable intent to deliver one transactional notice. It never stores briefing
 * answers, measurements or attachments. Briefing URLs live in the encrypted
 * locator vault and are resolved only at send time; the calendar link is the
 * already-authorized unit link from the durable scheduling handoff.
 *
 * <p>{@code PENDING} is the only auto-retryable state. {@code CLAIMED} means a
 * worker owns the next attempt but has not handed anything to the provider.
 * {@code SENDING} is written immediately before the provider call. A crash in
 * {@code SENDING} becomes {@code UNKNOWN} and is never resent blindly.</p>
 */
public record OperationalNotice(
        String id,
        NoticeKind kind,
        String contactId,
        String conversationId,
        String contractingUnitId,
        String chargeId,
        String briefingId,
        long briefingRevision,
        String handoffId,
        String serviceType,
        String serviceName,
        String environmentName,
        String bookingUrl,
        NoticeStatus status,
        String blockedReason,
        String claimId,
        Instant claimedAt,
        Instant claimExpiresAt,
        String deliveryMode,
        String failureCode,
        String providerMessageId,
        int attemptCount,
        Instant lastAttemptAt,
        Instant sentAt,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    public OperationalNotice {
        id = require(id, "id");
        kind = Objects.requireNonNull(kind, "kind");
        contactId = require(contactId, "contactId");
        conversationId = require(conversationId, "conversationId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        chargeId = blankToNull(chargeId);
        briefingId = blankToNull(briefingId);
        handoffId = blankToNull(handoffId);
        serviceType = require(serviceType, "serviceType");
        serviceName = require(serviceName, "serviceName");
        environmentName = blankToNull(environmentName);
        bookingUrl = blankToNull(bookingUrl);
        status = Objects.requireNonNull(status, "status");
        blockedReason = blankToNull(blockedReason);
        deliveryMode = blankToNull(deliveryMode);
        failureCode = blankToNull(failureCode);
        providerMessageId = blankToNull(providerMessageId);
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        if (briefingRevision < 0 || attemptCount < 0 || version < 0) {
            throw new IllegalArgumentException("revision, attempts and version must be non-negative");
        }
        if (kind == NoticeKind.PAYMENT_APPROVED && chargeId == null) {
            throw new IllegalArgumentException("a payment notice requires a charge");
        }
        if (kind == NoticeKind.CORRECTION_REQUESTED && (briefingId == null || briefingRevision < 1)) {
            throw new IllegalArgumentException("a correction notice requires a briefing revision");
        }
        if (kind == NoticeKind.BRIEFING_APPROVED && (handoffId == null || bookingUrl == null)) {
            throw new IllegalArgumentException("an approved notice requires the unit handoff and link");
        }
        if (status == NoticeStatus.SENT && sentAt == null) {
            throw new IllegalArgumentException("a sent notice requires sentAt");
        }
    }

    public static OperationalNotice paymentApproved(String chargeId, String contractingUnitId,
                                                    String conversationId, String contactId,
                                                    String serviceType, String serviceName,
                                                    String environmentName, Instant now) {
        return created("notice:paid:" + require(chargeId, "chargeId") + ":"
                        + require(contractingUnitId, "contractingUnitId"), NoticeKind.PAYMENT_APPROVED,
                chargeId, contractingUnitId, conversationId, contactId, null, 0, null,
                serviceType, serviceName, environmentName, null, now);
    }

    public static OperationalNotice correctionRequested(String briefingId, long revision,
                                                        String chargeId, String contractingUnitId,
                                                        String conversationId, String contactId,
                                                        String serviceType, String serviceName,
                                                        String environmentName, Instant now) {
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be positive");
        }
        return created("notice:correction:" + require(briefingId, "briefingId") + ":" + revision,
                NoticeKind.CORRECTION_REQUESTED, chargeId, contractingUnitId, conversationId,
                contactId, briefingId, revision, null, serviceType, serviceName, environmentName,
                null, now);
    }

    public static OperationalNotice briefingApproved(String handoffId, String briefingId,
                                                     long revision, String chargeId,
                                                     String contractingUnitId, String conversationId,
                                                     String contactId, String serviceType,
                                                     String serviceName, String environmentName,
                                                     String bookingUrl, Instant now) {
        return created("notice:approved:" + require(handoffId, "handoffId"),
                NoticeKind.BRIEFING_APPROVED, chargeId, contractingUnitId, conversationId, contactId,
                briefingId, revision, handoffId, serviceType, serviceName, environmentName,
                require(bookingUrl, "bookingUrl"), now);
    }

    private static OperationalNotice created(String id, NoticeKind kind, String chargeId,
                                             String contractingUnitId, String conversationId,
                                             String contactId, String briefingId, long revision,
                                             String handoffId, String serviceType,
                                             String serviceName, String environmentName,
                                             String bookingUrl, Instant now) {
        Instant time = Objects.requireNonNull(now, "now");
        return new OperationalNotice(id, kind, contactId, conversationId, contractingUnitId,
                chargeId, briefingId, revision, handoffId, serviceType, serviceName,
                environmentName, bookingUrl, NoticeStatus.PENDING, null, null, null, null,
                null, null, null, 0, null, null, time, time, 0);
    }

    public boolean isTerminal() {
        return status == NoticeStatus.SENT || status == NoticeStatus.CANCELLED;
    }

    public boolean isPending() {
        return status == NoticeStatus.PENDING;
    }

    public boolean isSent() {
        return status == NoticeStatus.SENT;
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
