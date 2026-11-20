package br.com.urbana.connect.domain.briefing.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Durable retention disposition for one contracting unit's private briefing.
 *
 * <p>The customer's answers, measures, photos and video are deleted when the
 * support period ends, three calendar months after the architect records the
 * actual delivery date, or after an authorized definitive cancellation without
 * delivery. The tombstone never carries briefing content and never touches the
 * separate terms and payment history.</p>
 *
 * <p>{@code ACTIVE} may be due for disposal. {@code DISPOSING} is a durable
 * fail-closed state that still blocks every briefing read/write and allows a
 * retry after a partial physical deletion. {@code DISPOSED} keeps blocking
 * access if an old backup is restored and is the only state reached after all
 * exact objects have been removed.</p>
 */
public record BriefingRetention(
        String id,
        String briefingId,
        String chargeId,
        String contractingUnitId,
        String status,
        String retentionBasis,
        LocalDate deliveryDate,
        LocalDate supportEndsOn,
        String deliveryRegisteredBy,
        Instant deliveryRegisteredAt,
        Cancellation cancellation,
        Hold hold,
        Disposal disposal,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    public static final String ACTIVE = "ACTIVE";
    public static final String DISPOSING = "DISPOSING";
    public static final String DISPOSED = "DISPOSED";

    public static final String BASIS_NONE = "NONE";
    public static final String BASIS_DELIVERY = "DELIVERY";
    public static final String BASIS_CANCELLATION = "DEFINITIVE_CANCELLATION";

    public static final String CANCELLATION_NONE = "NONE";
    public static final String CANCELLATION_UNDER_REVIEW = "UNDER_REVIEW";
    public static final String CANCELLATION_DEFINITIVE = "DEFINITIVE";
    public static final String CANCELLATION_REJECTED = "REJECTED";

    public static final int SUPPORT_MONTHS = 3;
    public static final String BLOCK_ACTIVE_HOLD = "ACTIVE_HOLD";
    public static final String BLOCK_CANCELLATION_UNDER_REVIEW = "CANCELLATION_UNDER_REVIEW";
    public static final String BLOCK_SUPPORT_PERIOD_NOT_FINISHED = "SUPPORT_PERIOD_NOT_FINISHED";
    public static final String BLOCK_NO_DELIVERY_OR_DEFINITIVE_CANCELLATION =
            "NO_DELIVERY_OR_DEFINITIVE_CANCELLATION";
    public static final String BLOCK_ALREADY_DISPOSED = "ALREADY_DISPOSED";
    public static final String BLOCK_DISPOSAL_PENDING_RETRY = "DISPOSAL_PENDING_RETRY";

    private static final Set<String> STATUSES = Set.of(ACTIVE, DISPOSING, DISPOSED);
    private static final Set<String> BASES = Set.of(BASIS_NONE, BASIS_DELIVERY, BASIS_CANCELLATION);
    private static final Set<String> CANCELLATION_STATUSES = Set.of(CANCELLATION_NONE,
            CANCELLATION_UNDER_REVIEW, CANCELLATION_DEFINITIVE, CANCELLATION_REJECTED);

    public BriefingRetention {
        id = require(id, "id");
        briefingId = require(briefingId, "briefingId");
        chargeId = require(chargeId, "chargeId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        status = require(status, "status");
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("unsupported retention status");
        }
        retentionBasis = require(retentionBasis, "retentionBasis");
        if (!BASES.contains(retentionBasis)) {
            throw new IllegalArgumentException("unsupported retention basis");
        }
        cancellation = cancellation == null ? Cancellation.none() : cancellation;
        hold = hold == null ? Hold.none() : hold;
        disposal = disposal == null ? Disposal.none() : disposal;
        if (!CANCELLATION_STATUSES.contains(cancellation.status())) {
            throw new IllegalArgumentException("unsupported cancellation status");
        }
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (version < 0) {
            throw new IllegalArgumentException("version must be non-negative");
        }
        if (BASIS_DELIVERY.equals(retentionBasis)) {
            Objects.requireNonNull(deliveryDate, "deliveryDate");
            Objects.requireNonNull(supportEndsOn, "supportEndsOn");
            LocalDate expected = deliveryDate.plusMonths(SUPPORT_MONTHS);
            if (!expected.equals(supportEndsOn)) {
                throw new IllegalArgumentException("support must end exactly three calendar months after delivery");
            }
            deliveryRegisteredBy = require(deliveryRegisteredBy, "deliveryRegisteredBy");
            Objects.requireNonNull(deliveryRegisteredAt, "deliveryRegisteredAt");
            if (CANCELLATION_UNDER_REVIEW.equals(cancellation.status())
                    || CANCELLATION_DEFINITIVE.equals(cancellation.status())) {
                throw new IllegalArgumentException("a delivered briefing cannot carry an open cancellation");
            }
        } else {
            if (deliveryDate != null || supportEndsOn != null || deliveryRegisteredBy != null
                    || deliveryRegisteredAt != null) {
                throw new IllegalArgumentException("a non-delivery retention cannot carry delivery fields");
            }
            if (BASIS_CANCELLATION.equals(retentionBasis)
                    && !CANCELLATION_DEFINITIVE.equals(cancellation.status())) {
                throw new IllegalArgumentException(
                        "a cancellation retention requires a definitive cancellation");
            }
            if (CANCELLATION_DEFINITIVE.equals(cancellation.status())
                    && !BASIS_CANCELLATION.equals(retentionBasis)) {
                throw new IllegalArgumentException(
                        "a definitive cancellation requires the cancellation retention basis");
            }
        }
        if (CANCELLATION_UNDER_REVIEW.equals(cancellation.status())
                && BASIS_DELIVERY.equals(retentionBasis)) {
            throw new IllegalArgumentException("under-review cancellation cannot coexist with delivery");
        }
        switch (status) {
            case ACTIVE -> {
                if (disposal.startedAt() != null || disposal.disposedAt() != null) {
                    throw new IllegalArgumentException("an active retention cannot carry a disposal");
                }
            }
            case DISPOSING -> {
                if (disposal.startedAt() == null || disposal.startedBy() == null
                        || disposal.reason() == null || disposal.disposedAt() != null) {
                    throw new IllegalArgumentException(
                            "a disposing retention requires a start and no disposal time");
                }
                if (hold.active()) {
                    throw new IllegalArgumentException("a held retention cannot start disposal");
                }
                if (CANCELLATION_UNDER_REVIEW.equals(cancellation.status())) {
                    throw new IllegalArgumentException(
                            "an under-review cancellation cannot start disposal");
                }
            }
            case DISPOSED -> {
                if (disposal.startedAt() == null || disposal.startedBy() == null
                        || disposal.reason() == null || disposal.disposedAt() == null
                        || disposal.disposedBy() == null) {
                    throw new IllegalArgumentException("a disposed retention requires a complete disposal");
                }
            }
            default -> throw new IllegalArgumentException("unsupported retention status");
        }
    }

    public static BriefingRetention newFor(BriefingDraft draft, Instant now) {
        Objects.requireNonNull(draft, "draft");
        return new BriefingRetention("retention:" + draft.id(), draft.id(), draft.chargeId(),
                draft.contractingUnitId(), ACTIVE, BASIS_NONE, null, null, null, null,
                Cancellation.none(), Hold.none(), Disposal.none(), now, now, 0);
    }

    public BriefingRetention recordDelivery(LocalDate date, String architectId, Instant now,
                                            LocalDate today) {
        requireStatus(ACTIVE, "only an active retention can record delivery");
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(today, "today");
        if (date.isAfter(today)) {
            throw new IllegalArgumentException("delivery date cannot be in the future");
        }
        if (CANCELLATION_UNDER_REVIEW.equals(cancellation.status())
                || CANCELLATION_DEFINITIVE.equals(cancellation.status())) {
            throw new IllegalStateException("a cancellation prevents recording delivery");
        }
        if (deliveryDate != null) {
            if (deliveryDate.equals(date)) {
                return this;
            }
            throw new IllegalStateException("delivery date is already recorded");
        }
        return copy(BASIS_DELIVERY, date, date.plusMonths(SUPPORT_MONTHS),
                require(architectId, "architectId"), Objects.requireNonNull(now, "now"),
                cancellation, hold, disposal, createdAt, now, version + 1);
    }

    public BriefingRetention requestCancellation(String reason, String actor, Instant now) {
        requireStatus(ACTIVE, "only an active retention can request cancellation");
        if (deliveryDate != null) {
            throw new IllegalStateException("a delivered briefing cannot request cancellation");
        }
        String checkedReason = require(reason, "reason");
        String checkedActor = require(actor, "actor");
        Instant checkedNow = Objects.requireNonNull(now, "now");
        if (CANCELLATION_DEFINITIVE.equals(cancellation.status())) {
            throw new IllegalStateException("cancellation is already definitive");
        }
        if (CANCELLATION_UNDER_REVIEW.equals(cancellation.status())) {
            if (checkedReason.equals(cancellation.reason())) {
                return this;
            }
            throw new IllegalStateException("cancellation is already under review");
        }
        Cancellation next = Cancellation.underReview(checkedReason, checkedActor, checkedNow);
        return copy(retentionBasis, deliveryDate, supportEndsOn, deliveryRegisteredBy,
                deliveryRegisteredAt, next, hold, disposal, createdAt, checkedNow, version + 1);
    }

    public BriefingRetention decideCancellation(String decision, String reason, String actor,
                                                Instant now) {
        requireStatus(ACTIVE, "only an active retention can decide cancellation");
        if (!CANCELLATION_UNDER_REVIEW.equals(cancellation.status())) {
            throw new IllegalStateException("cancellation is not under review");
        }
        String normalized = require(decision, "decision").toUpperCase(java.util.Locale.ROOT);
        String checkedReason = require(reason, "reason");
        String checkedActor = require(actor, "actor");
        Instant checkedNow = Objects.requireNonNull(now, "now");
        if ("DEFINITIVE".equals(normalized)) {
            if (deliveryDate != null) {
                throw new IllegalStateException("a delivered briefing cannot be cancelled definitively");
            }
            Cancellation next = cancellation.decide(CANCELLATION_DEFINITIVE, checkedReason,
                    checkedActor, checkedNow);
            return copy(BASIS_CANCELLATION, null, null, null, null, next, hold, disposal,
                    createdAt, checkedNow, version + 1);
        }
        if ("REJECTED".equals(normalized)) {
            Cancellation next = cancellation.decide(CANCELLATION_REJECTED, checkedReason,
                    checkedActor, checkedNow);
            return copy(BASIS_NONE, null, null, null, null, next, hold, disposal,
                    createdAt, checkedNow, version + 1);
        }
        throw new IllegalArgumentException("unsupported cancellation decision");
    }

    public BriefingRetention placeHold(String reason, String actor, Instant now) {
        if (isDisposed()) {
            throw new IllegalStateException("a disposed briefing cannot be held");
        }
        String checkedReason = require(reason, "reason");
        String checkedActor = require(actor, "actor");
        Instant checkedNow = Objects.requireNonNull(now, "now");
        if (hold.active()) {
            if (checkedReason.equals(hold.reason())) {
                return this;
            }
            throw new IllegalStateException("a justified hold is already active");
        }
        return copy(retentionBasis, deliveryDate, supportEndsOn, deliveryRegisteredBy,
                deliveryRegisteredAt, cancellation, Hold.active(checkedReason, checkedActor, checkedNow),
                disposal, createdAt, checkedNow, version + 1);
    }

    public BriefingRetention releaseHold(String actor, Instant now) {
        if (!hold.active()) {
            return this;
        }
        return copy(retentionBasis, deliveryDate, supportEndsOn, deliveryRegisteredBy,
                deliveryRegisteredAt, cancellation, hold.released(require(actor, "actor"),
                        Objects.requireNonNull(now, "now")), disposal, createdAt, now, version + 1);
    }

    public BriefingRetention beginDisposal(String actor, String reason, Instant now, LocalDate today) {
        requireStatus(ACTIVE, "only an active retention can start disposal");
        List<String> blocked = blockingReasons(today);
        if (!blocked.isEmpty()) {
            throw new IllegalStateException("retention is not eligible: " + String.join(",", blocked));
        }
        Disposal started = Disposal.started(require(actor, "actor"), Objects.requireNonNull(now, "now"),
                require(reason, "reason"));
        return copy(DISPOSING, retentionBasis, deliveryDate, supportEndsOn, deliveryRegisteredBy,
                deliveryRegisteredAt, cancellation, hold, started, createdAt, now, version + 1);
    }

    public BriefingRetention disposed(String actor, Instant now, int purgedAttachments,
                                      int purgedFiles) {
        requireStatus(DISPOSING, "only a disposing retention can be marked disposed");
        if (purgedAttachments < 0 || purgedFiles < 0) {
            throw new IllegalArgumentException("purged counts must not be negative");
        }
        Disposal completed = disposal.disposed(require(actor, "actor"),
                Objects.requireNonNull(now, "now"), purgedAttachments, purgedFiles);
        return copy(DISPOSED, retentionBasis, deliveryDate, supportEndsOn, deliveryRegisteredBy,
                deliveryRegisteredAt, cancellation, hold, completed, createdAt, now, version + 1);
    }

    public BriefingRetention disposalFailed(String failure, Instant now) {
        if (!isDisposing()) {
            return this;
        }
        return copy(retentionBasis, deliveryDate, supportEndsOn, deliveryRegisteredBy,
                deliveryRegisteredAt, cancellation, hold, disposal.failed(
                        require(failure, "failure"), Objects.requireNonNull(now, "now")),
                createdAt, now, version + 1);
    }

    public boolean isActive() {
        return ACTIVE.equals(status);
    }

    public boolean isDisposing() {
        return DISPOSING.equals(status);
    }

    public boolean isDisposed() {
        return DISPOSED.equals(status);
    }

    /** Every read/write of the private briefing must fail closed in these states. */
    public boolean blocksContentAccess() {
        return isDisposing() || isDisposed();
    }

    public boolean eligibleForDisposal(LocalDate today) {
        return isActive() && blockingReasons(today).isEmpty();
    }

    public List<String> blockingReasons(LocalDate today) {
        if (isDisposed()) {
            return List.of(BLOCK_ALREADY_DISPOSED);
        }
        if (isDisposing()) {
            return List.of(BLOCK_DISPOSAL_PENDING_RETRY);
        }
        java.util.ArrayList<String> reasons = new java.util.ArrayList<>();
        if (hold.active()) {
            reasons.add(BLOCK_ACTIVE_HOLD);
        }
        if (CANCELLATION_UNDER_REVIEW.equals(cancellation.status())) {
            reasons.add(BLOCK_CANCELLATION_UNDER_REVIEW);
        }
        if (BASIS_DELIVERY.equals(retentionBasis)) {
            if (today == null || today.isBefore(supportEndsOn)) {
                reasons.add(BLOCK_SUPPORT_PERIOD_NOT_FINISHED);
            }
        } else if (BASIS_CANCELLATION.equals(retentionBasis)) {
            if (!CANCELLATION_DEFINITIVE.equals(cancellation.status())) {
                reasons.add(BLOCK_NO_DELIVERY_OR_DEFINITIVE_CANCELLATION);
            }
        } else {
            reasons.add(BLOCK_NO_DELIVERY_OR_DEFINITIVE_CANCELLATION);
        }
        return List.copyOf(reasons);
    }

    private BriefingRetention copy(String nextStatus, String nextBasis, LocalDate nextDelivery,
                                   LocalDate nextSupport, String nextRegisteredBy,
                                   Instant nextRegisteredAt, Cancellation nextCancellation,
                                   Hold nextHold, Disposal nextDisposal, Instant nextCreatedAt,
                                   Instant nextUpdatedAt, long nextVersion) {
        return new BriefingRetention(id, briefingId, chargeId, contractingUnitId, nextStatus,
                nextBasis, nextDelivery, nextSupport, nextRegisteredBy, nextRegisteredAt,
                nextCancellation, nextHold, nextDisposal, nextCreatedAt, nextUpdatedAt, nextVersion);
    }

    private BriefingRetention copy(String nextBasis, LocalDate nextDelivery, LocalDate nextSupport,
                                   String nextRegisteredBy, Instant nextRegisteredAt,
                                   Cancellation nextCancellation, Hold nextHold,
                                   Disposal nextDisposal, Instant nextCreatedAt,
                                   Instant nextUpdatedAt, long nextVersion) {
        return copy(status, nextBasis, nextDelivery, nextSupport, nextRegisteredBy,
                nextRegisteredAt, nextCancellation, nextHold, nextDisposal, nextCreatedAt,
                nextUpdatedAt, nextVersion);
    }

    private void requireStatus(String expected, String message) {
        if (!expected.equals(status)) {
            throw new IllegalStateException(message);
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }

    public record Cancellation(String status, String reason, String requestedBy,
                               Instant requestedAt, String decisionReason, String decidedBy,
                               Instant decidedAt) {

        public Cancellation {
            status = require(status, "cancellation status");
            switch (status) {
                case CANCELLATION_NONE -> {
                    if (reason != null || requestedBy != null || requestedAt != null
                            || decisionReason != null || decidedBy != null || decidedAt != null) {
                        throw new IllegalArgumentException("no cancellation evidence is allowed");
                    }
                }
                case CANCELLATION_UNDER_REVIEW -> {
                    reason = require(reason, "cancellation reason");
                    requestedBy = require(requestedBy, "cancellation requester");
                    Objects.requireNonNull(requestedAt, "cancellation requestedAt");
                    if (decisionReason != null || decidedBy != null || decidedAt != null) {
                        throw new IllegalArgumentException("an open cancellation cannot have a decision");
                    }
                }
                case CANCELLATION_DEFINITIVE, CANCELLATION_REJECTED -> {
                    reason = require(reason, "cancellation reason");
                    requestedBy = require(requestedBy, "cancellation requester");
                    Objects.requireNonNull(requestedAt, "cancellation requestedAt");
                    decisionReason = require(decisionReason, "cancellation decision reason");
                    decidedBy = require(decidedBy, "cancellation decider");
                    Objects.requireNonNull(decidedAt, "cancellation decidedAt");
                    if (decidedAt.isBefore(requestedAt)) {
                        throw new IllegalArgumentException(
                                "a cancellation decision cannot precede its request");
                    }
                }
                default -> throw new IllegalArgumentException("unsupported cancellation status");
            }
        }

        public static Cancellation none() {
            return new Cancellation(CANCELLATION_NONE, null, null, null, null, null, null);
        }

        public static Cancellation underReview(String reason, String actor, Instant now) {
            return new Cancellation(CANCELLATION_UNDER_REVIEW, reason, actor, now, null, null, null);
        }

        public Cancellation decide(String decision, String reason, String actor, Instant now) {
            return new Cancellation(decision, this.reason, this.requestedBy, this.requestedAt,
                    reason, actor, now);
        }
    }

    public record Hold(boolean active, String reason, String placedBy, Instant placedAt,
                       String releasedBy, Instant releasedAt) {

        public Hold {
            if (active) {
                reason = require(reason, "hold reason");
                placedBy = require(placedBy, "hold placer");
                Objects.requireNonNull(placedAt, "hold placedAt");
                releasedBy = null;
                releasedAt = null;
            } else if (releasedAt != null && releasedBy == null) {
                throw new IllegalArgumentException("a released hold requires its actor");
            }
        }

        public static Hold none() {
            return new Hold(false, null, null, null, null, null);
        }

        public static Hold active(String reason, String actor, Instant now) {
            return new Hold(true, reason, actor, now, null, null);
        }

        public Hold released(String actor, Instant now) {
            return new Hold(false, reason, placedBy, placedAt, actor, now);
        }
    }

    public record Disposal(String startedBy, Instant startedAt, String reason, String disposedBy,
                           Instant disposedAt, String lastFailure, int purgedAttachments,
                           int purgedFiles) {

        public Disposal {
            if (purgedAttachments < 0 || purgedFiles < 0) {
                throw new IllegalArgumentException("purged counts must not be negative");
            }
            if (startedAt == null) {
                if (startedBy != null || reason != null || disposedAt != null || disposedBy != null
                        || lastFailure != null) {
                    throw new IllegalArgumentException("an unstarted disposal cannot carry evidence");
                }
            } else {
                startedBy = require(startedBy, "disposal starter");
                reason = require(reason, "disposal reason");
                if (disposedAt != null) {
                    disposedBy = require(disposedBy, "disposal actor");
                } else if (disposedBy != null) {
                    throw new IllegalArgumentException("an unfinished disposal cannot have an actor time");
                }
            }
        }

        public static Disposal none() {
            return new Disposal(null, null, null, null, null, null, 0, 0);
        }

        public static Disposal started(String actor, Instant now, String reason) {
            return new Disposal(actor, now, reason, null, null, null, 0, 0);
        }

        public Disposal disposed(String actor, Instant now, int attachments, int files) {
            return new Disposal(startedBy, startedAt, reason, actor, now, null, attachments, files);
        }

        public Disposal failed(String failure, Instant now) {
            return new Disposal(startedBy, startedAt, reason, null, null, failure,
                    purgedAttachments, purgedFiles);
        }
    }
}
