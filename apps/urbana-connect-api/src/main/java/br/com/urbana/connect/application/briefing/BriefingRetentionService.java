package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentDisposalGateway;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingContentDisposalListener;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingFileStorage;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Delivery registration, support expiry, authorized cancellation, justified
 * holds and the exact physical expunge of one contracting unit's briefing.
 *
 * <p>The tombstone is written before any content deletion. While it is
 * {@code DISPOSING} or {@code DISPOSED}, every briefing read/write fails
 * closed. Physical deletion only addresses the exact draft, attachment rows and
 * private object keys attributed to that briefing; terms and payments are in a
 * separate aggregate and are never touched here.</p>
 */
public final class BriefingRetentionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(BriefingRetentionService.class);
    private static final int MAX_REASON_LENGTH = 1000;
    private static final int MAX_UPDATE_ATTEMPTS = 3;
    private static final int MAX_PURGE_PASSES = 4;
    private static final String SCHEDULER_ACTOR = "retention-scheduler";

    private final BriefingDraftGateway drafts;
    private final BriefingAttachmentGateway attachments;
    private final BriefingRetentionGateway retentions;
    private final BriefingFileStorage storage;
    private final BriefingProperties properties;
    private final Clock clock;
    private BriefingContentDisposalListener disposalListener;
    private MinorConsentDisposalGateway minorConsentDisposal;

    public BriefingRetentionService(BriefingDraftGateway drafts,
                                    BriefingAttachmentGateway attachments,
                                    BriefingRetentionGateway retentions,
                                    BriefingFileStorage storage,
                                    BriefingProperties properties,
                                    Clock clock) {
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.retentions = Objects.requireNonNull(retentions, "retentions");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Optional cross-slice hook for content that is not owned by the briefing
     * aggregate, such as the encrypted notice locator. It runs after the
     * durable DISPOSING tombstone wins and before object deletion.
     */
    public void setDisposalListener(BriefingContentDisposalListener disposalListener) {
        this.disposalListener = disposalListener;
    }

    public void setMinorConsentDisposal(MinorConsentDisposalGateway minorConsentDisposal) {
        this.minorConsentDisposal = Objects.requireNonNull(minorConsentDisposal, "minorConsentDisposal");
    }

    public DeliveryResult recordDelivery(BriefingArchitectPrincipal principal, String briefingId,
                                         String deliveryDate) {
        Objects.requireNonNull(principal, "principal");
        LocalDate requested = parseDate(deliveryDate);
        Instant now = clock.instant();
        LocalDate today = LocalDate.now(clock);
        if (requested.isAfter(today)) {
            throw BriefingException.retentionInvalid("delivery date cannot be in the future");
        }
        BriefingDraft draft = drafts.findById(requireText(briefingId, "briefingId"))
                .orElseThrow(BriefingException::notFound);
        if (!principal.responsibleFor(draft)) {
            throw BriefingException.notFound();
        }
        if (!draft.isApproved()) {
            throw BriefingException.retentionNotEligible(List.of("BRIEFING_NOT_APPROVED"));
        }
        if (draft.reviewedAt() != null
                && requested.isBefore(LocalDate.ofInstant(draft.reviewedAt(), ZoneOffset.UTC))) {
            throw BriefingException.retentionInvalid("delivery date cannot precede the human approval");
        }

        BriefingRetention current = retentions.findByBriefingId(draft.id()).orElse(null);
        if (current == null) {
            BriefingRetention candidate = BriefingRetention.newFor(draft, now)
                    .recordDelivery(requested, principal.id(), now, today);
            try {
                return new DeliveryResult(retentions.create(candidate), false);
            } catch (DuplicateKeyException concurrent) {
                current = retentions.findByBriefingId(draft.id()).orElseThrow(BriefingException::notFound);
            }
        }
        for (int attempt = 0; attempt < MAX_UPDATE_ATTEMPTS; attempt++) {
            current = requireAccessible(current);
            if (current.deliveryDate() != null) {
                if (current.deliveryDate().equals(requested)) {
                    return new DeliveryResult(current, true);
                }
                throw BriefingException.retentionDeliveryConflict();
            }
            if (BriefingRetention.CANCELLATION_UNDER_REVIEW.equals(
                    current.cancellation().status())
                    || BriefingRetention.CANCELLATION_DEFINITIVE.equals(
                    current.cancellation().status())) {
                throw BriefingException.retentionNotEligible(
                        List.of("CANCELLATION_" + current.cancellation().status()));
            }
            BriefingRetention changed;
            try {
                changed = current.recordDelivery(requested, principal.id(), now, today);
            } catch (IllegalArgumentException | IllegalStateException conflict) {
                throw BriefingException.retentionInvalid(conflict.getMessage());
            }
            Optional<BriefingRetention> saved = retentions.update(changed, current.version());
            if (saved.isPresent()) {
                return new DeliveryResult(saved.orElseThrow(), false);
            }
            current = retentions.findByBriefingId(draft.id()).orElseThrow(BriefingException::notFound);
        }
        throw BriefingException.retentionIncomplete(
                "retention delivery changed repeatedly; retry the operation", null);
    }

    public BriefingRetention requestCancellation(String briefingId, String reason, String actor) {
        String checkedReason = reason(reason);
        String checkedActor = requireText(actor, "actor");
        Instant now = clock.instant();
        BriefingRetention current = retentions.findByBriefingId(requireText(briefingId, "briefingId"))
                .orElse(null);
        if (current == null) {
            BriefingDraft draft = drafts.findById(briefingId)
                    .orElseThrow(BriefingException::notFound);
            if (isContentDisposed(draft.contractingUnitId())) {
                throw BriefingException.notFound();
            }
            BriefingRetention candidate = BriefingRetention.newFor(draft, now)
                    .requestCancellation(checkedReason, checkedActor, now);
            try {
                return retentions.create(candidate);
            } catch (DuplicateKeyException concurrent) {
                current = retentions.findByBriefingId(briefingId).orElseThrow(BriefingException::notFound);
            }
        }
        BriefingRetention accessible = requireAccessible(current);
        if (accessible.deliveryDate() != null) {
            throw BriefingException.retentionNotEligible(List.of("DELIVERY_ALREADY_RECORDED"));
        }
        if (BriefingRetention.CANCELLATION_DEFINITIVE.equals(accessible.cancellation().status())) {
            throw BriefingException.retentionNotEligible(List.of("CANCELLATION_DEFINITIVE"));
        }
        if (BriefingRetention.CANCELLATION_UNDER_REVIEW.equals(accessible.cancellation().status())
                && checkedReason.equals(accessible.cancellation().reason())) {
            return accessible;
        }
        return updateWithRetry(accessible,
                value -> value.requestCancellation(checkedReason, checkedActor, now));
    }

    public BriefingRetention decideCancellation(String briefingId, String decision, String reason,
                                                String actor) {
        String checkedActor = requireText(actor, "actor");
        String checkedReason = reason(reason);
        String checkedDecision = normalizeDecision(decision);
        BriefingRetention current = requireRecord(briefingId);
        if (current.isDisposed()
                && BriefingRetention.CANCELLATION_DEFINITIVE.equals(current.cancellation().status())) {
            return current;
        }
        current = requireAccessible(current);
        if (!BriefingRetention.CANCELLATION_UNDER_REVIEW.equals(current.cancellation().status())) {
            throw BriefingException.retentionInvalid("cancellation is not under review");
        }
        if ("DEFINITIVE".equals(checkedDecision) && current.deliveryDate() != null) {
            throw BriefingException.retentionNotEligible(List.of("DELIVERY_ALREADY_RECORDED"));
        }
        Instant now = clock.instant();
        BriefingRetention decided = updateWithRetry(current,
                value -> value.decideCancellation(checkedDecision, checkedReason, checkedActor, now));
        if ("DEFINITIVE".equals(checkedDecision) && !decided.hold().active()
                && !decided.isDisposed()) {
            return disposeEligible(decided, checkedActor, "AUTHORIZED_DEFINITIVE_CANCELLATION");
        }
        return decided;
    }

    public BriefingRetention placeHold(String briefingId, String reason, String actor) {
        String checkedReason = reason(reason);
        String checkedActor = requireText(actor, "actor");
        BriefingRetention current = requireRecord(briefingId);
        if (current.isDisposed() || current.isDisposing()) {
            throw BriefingException.retentionNotEligible(
                    List.of(current.isDisposed()
                            ? BriefingRetention.BLOCK_ALREADY_DISPOSED
                            : BriefingRetention.BLOCK_DISPOSAL_PENDING_RETRY));
        }
        return updateWithRetry(current, value -> value.placeHold(checkedReason, checkedActor,
                clock.instant()));
    }

    public BriefingRetention releaseHold(String briefingId, String actor) {
        String checkedActor = requireText(actor, "actor");
        BriefingRetention current = requireRecord(briefingId);
        if (current.isDisposed()) {
            return current;
        }
        return updateWithRetry(current, value -> value.releaseHold(checkedActor, clock.instant()));
    }

    /**
     * Explicit isolated operations approval. A record already {@code DISPOSED}
     * is still passed through the exact cleanup again, which is what makes a
     * post-restore reconciliation safe without any broad collection delete.
     */
    public BriefingRetention purge(String briefingId, String reason, String actor) {
        String checkedReason = reason(reason);
        String checkedActor = requireText(actor, "actor");
        BriefingRetention current = requireRecord(briefingId);
        for (int attempt = 0; attempt < MAX_UPDATE_ATTEMPTS; attempt++) {
            if (current.isDisposed()) {
                // Post-restore reconciliation may legitimately repeat the exact
                // cleanup; erase only the same unit's locator again.
                notifyDisposing(current);
                purgeContent(current);
                return current;
            }
            if (current.isDisposing()) {
                return completeDisposal(current, checkedActor);
            }
            List<String> blocking = current.blockingReasons(LocalDate.now(clock));
            if (!blocking.isEmpty()) {
                throw BriefingException.retentionNotEligible(blocking);
            }
            BriefingRetention started;
            try {
                started = current.beginDisposal(checkedActor, checkedReason, clock.instant(),
                        LocalDate.now(clock));
            } catch (IllegalArgumentException | IllegalStateException conflict) {
                current = requireRecord(briefingId);
                continue;
            }
            Optional<BriefingRetention> saved = retentions.update(started, current.version());
            if (saved.isPresent()) {
                return completeDisposal(saved.orElseThrow(), checkedActor);
            }
            current = requireRecord(briefingId);
        }
        throw BriefingException.retentionIncomplete(
                "retention disposal changed repeatedly; retry the operation", null);
    }

    public Optional<BriefingRetention> findForBriefing(String briefingId) {
        return retentions.findByBriefingId(briefingId);
    }

    public OperationsReport operations() {
        LocalDate today = LocalDate.now(clock);
        List<OperationView> items = retentions.findAll().stream()
                .map(retention -> OperationView.from(retention, today))
                .toList();
        BriefingProperties.Retention retention = properties.getRetention();
        PolicyView policy = new PolicyView(BriefingRetention.SUPPORT_MONTHS, true, true, true,
                true, true, retention.isSchedulerEnabled());
        return new OperationsReport(policy, items);
    }

    /**
     * Reconciliation used only by the default-off scheduler. It retries
     * durable pending dispositions and starts due support expiries; it never
     * overrides a hold or an under-review cancellation.
     */
    public int reconcileDue() {
        LocalDate today = LocalDate.now(clock);
        int completed = 0;
        for (BriefingRetention retention : retentions.findAll()) {
            try {
                if (retention.isDisposing()) {
                    completeDisposal(retention, SCHEDULER_ACTOR);
                    completed++;
                } else if (retention.eligibleForDisposal(today)) {
                    purge(retention.briefingId(), "SUPPORT_ENDED", SCHEDULER_ACTOR);
                    completed++;
                }
            } catch (RuntimeException failure) {
                LOGGER.warn("briefing_retention_reconciliation_failed briefing={} reason={}",
                        retention.briefingId(), failure.getClass().getSimpleName());
            }
        }
        return completed;
    }

    private BriefingRetention disposeEligible(BriefingRetention current, String actor, String reason) {
        if (!current.eligibleForDisposal(LocalDate.now(clock))) {
            return current;
        }
        return purge(current.briefingId(), reason, actor);
    }

    private BriefingRetention completeDisposal(BriefingRetention current, String actor) {
        notifyDisposing(current);
        PurgeStats stats;
        try {
            stats = purgeContent(current);
        } catch (BriefingException failure) {
            persistFailure(current, "PRIVATE_OBJECT_REMOVAL_INCOMPLETE");
            throw failure;
        }
        BriefingRetention disposed = current.disposed(actor, clock.instant(),
                stats.attachmentsDeleted(), stats.filesDeleted());
        for (int attempt = 0; attempt < MAX_UPDATE_ATTEMPTS; attempt++) {
            Optional<BriefingRetention> saved = retentions.update(disposed, current.version());
            if (saved.isPresent()) {
                return saved.orElseThrow();
            }
            BriefingRetention latest = requireRecord(current.briefingId());
            if (latest.isDisposed()) {
                return latest;
            }
            if (!latest.isDisposing()) {
                throw BriefingException.retentionIncomplete(
                        "retention left the disposing state unexpectedly", null);
            }
            disposed = latest.disposed(actor, clock.instant(), stats.attachmentsDeleted(),
                    stats.filesDeleted());
            current = latest;
        }
        throw BriefingException.retentionIncomplete(
                "retention disposal could not be finalized; retry the operation", null);
    }

    private PurgeStats purgeContent(BriefingRetention retention) {
        if (minorConsentDisposal != null) {
            try {
                minorConsentDisposal.disposeForUnit(retention.contractingUnitId());
            } catch (RuntimeException failure) {
                throw BriefingException.retentionIncomplete("private consent could not be expunged", failure);
            }
        }
        drafts.deleteById(retention.briefingId());
        int attachmentsDeleted = 0;
        int filesDeleted = 0;
        for (int pass = 0; pass < MAX_PURGE_PASSES; pass++) {
            List<BriefingAttachment> current = attachments.findByBriefingId(retention.briefingId());
            if (current.isEmpty()) {
                break;
            }
            for (BriefingAttachment attachment : current) {
                for (String key : storageKeys(attachment)) {
                    try {
                        storage.deleteExact(key);
                        filesDeleted++;
                    } catch (IOException | RuntimeException failure) {
                        throw BriefingException.retentionIncomplete(
                                "a private briefing object could not be removed", failure);
                    }
                }
                if (attachments.deleteByIdAndBriefingId(attachment.id(),
                        retention.briefingId())) {
                    attachmentsDeleted++;
                }
            }
        }
        if (!attachments.findByBriefingId(retention.briefingId()).isEmpty()) {
            throw BriefingException.retentionIncomplete(
                    "briefing attachments kept reappearing during disposal", null);
        }
        drafts.deleteById(retention.briefingId());
        if (drafts.findById(retention.briefingId()).isPresent()) {
            throw BriefingException.retentionIncomplete(
                    "the briefing draft kept reappearing during disposal", null);
        }
        return new PurgeStats(attachmentsDeleted, filesDeleted);
    }

    private static List<String> storageKeys(BriefingAttachment attachment) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        keys.add(attachment.storageKey());
        keys.addAll(attachment.supersededStorageKeys());
        return List.copyOf(keys);
    }

    private void notifyDisposing(BriefingRetention retention) {
        if (disposalListener == null) {
            return;
        }
        try {
            disposalListener.onDisposing(retention.briefingId(), retention.chargeId(),
                    retention.contractingUnitId(), clock.instant());
        } catch (RuntimeException failure) {
            // The tombstone is already durable and blocks every content read.
            // The notice gate must remain the fail-closed authority if this
            // best-effort locator/cancellation hook fails.
            LOGGER.warn("briefing_disposal_side_effect_failed briefing={} reason={}",
                    retention.briefingId(), failure.getClass().getSimpleName());
        }
    }

    private void persistFailure(BriefingRetention retention, String failure) {
        try {
            BriefingRetention latest = retentions.findByBriefingId(retention.briefingId()).orElse(null);
            if (latest != null && latest.isDisposing()) {
                retentions.update(latest.disposalFailed(failure, clock.instant()), latest.version());
            }
        } catch (RuntimeException persistenceFailure) {
            LOGGER.warn("briefing_retention_failure_not_recorded briefing={}",
                    retention.briefingId());
        }
    }

    private BriefingRetention updateWithRetry(BriefingRetention current,
                                              UnaryOperator<BriefingRetention> change) {
        BriefingRetention latest = current;
        for (int attempt = 0; attempt < MAX_UPDATE_ATTEMPTS; attempt++) {
            BriefingRetention changed;
            try {
                changed = change.apply(latest);
            } catch (IllegalArgumentException | IllegalStateException conflict) {
                throw BriefingException.retentionInvalid(conflict.getMessage());
            }
            if (changed == latest) {
                return latest;
            }
            Optional<BriefingRetention> saved = retentions.update(changed, latest.version());
            if (saved.isPresent()) {
                return saved.orElseThrow();
            }
            latest = requireRecord(latest.briefingId());
        }
        throw BriefingException.retentionIncomplete(
                "retention changed repeatedly; retry the operation", null);
    }

    private BriefingRetention requireAccessible(BriefingRetention retention) {
        if (retention.blocksContentAccess()) {
            throw BriefingException.notFound();
        }
        return retention;
    }

    private BriefingRetention requireRecord(String briefingId) {
        return retentions.findByBriefingId(requireText(briefingId, "briefingId"))
                .orElseThrow(BriefingException::notFound);
    }

    private boolean isContentDisposed(String contractingUnitId) {
        return retentions.findByContractingUnitId(contractingUnitId)
                .filter(BriefingRetention::blocksContentAccess)
                .isPresent();
    }

    private static LocalDate parseDate(String value) {
        String text = requireText(value, "deliveryDate");
        try {
            return LocalDate.parse(text);
        } catch (RuntimeException failure) {
            throw BriefingException.retentionInvalid("deliveryDate must be an ISO date");
        }
    }

    private static String normalizeDecision(String decision) {
        String value = requireText(decision, "decision").toUpperCase(Locale.ROOT);
        if (!"DEFINITIVE".equals(value) && !"REJECTED".equals(value)) {
            throw BriefingException.retentionInvalid("unsupported cancellation decision");
        }
        return value;
    }

    private static String reason(String value) {
        String text = requireText(value, "reason");
        if (text.length() > MAX_REASON_LENGTH) {
            throw BriefingException.retentionInvalid("reason exceeds the allowed length");
        }
        return text;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw BriefingException.retentionInvalid(field + " must not be blank");
        }
        return value.trim();
    }

    public record DeliveryResult(BriefingRetention retention, boolean duplicate) {
    }

    public record PurgeStats(int attachmentsDeleted, int filesDeleted) {
    }

    public record PolicyView(int supportMonths, boolean calendarMonths,
                             boolean deliveryRequiredForCancellationDisposal,
                             boolean activeHoldBlocksDisposal,
                             boolean underReviewCancellationBlocksDisposal,
                             boolean contractualAndFinancialHistoryPreserved,
                             boolean automaticSchedulerEnabled) {
    }

    public record OperationsReport(PolicyView policy, List<OperationView> operations) {
        public OperationsReport {
            operations = operations == null ? List.of() : List.copyOf(operations);
        }
    }

    public record OperationView(
            String briefingId,
            String contractingUnitId,
            String chargeId,
            String status,
            String retentionBasis,
            String deliveryDate,
            String supportEndsOn,
            String deliveryRegisteredBy,
            Instant deliveryRegisteredAt,
            String cancellationStatus,
            String cancellationReason,
            String cancellationRequestedBy,
            Instant cancellationRequestedAt,
            String cancellationDecisionReason,
            String cancellationDecidedBy,
            Instant cancellationDecidedAt,
            boolean holdActive,
            String holdReason,
            String holdPlacedBy,
            Instant holdPlacedAt,
            String holdReleasedBy,
            Instant holdReleasedAt,
            boolean eligibleNow,
            boolean retryable,
            List<String> blockingReasons,
            String disposedBy,
            Instant disposedAt,
            String lastFailure,
            int purgedAttachments,
            int purgedFiles,
            Instant updatedAt) {

        public static OperationView from(BriefingRetention retention, LocalDate today) {
            return new OperationView(retention.briefingId(), retention.contractingUnitId(),
                    retention.chargeId(), retention.status(), retention.retentionBasis(),
                    text(retention.deliveryDate()), text(retention.supportEndsOn()),
                    retention.deliveryRegisteredBy(), retention.deliveryRegisteredAt(),
                    retention.cancellation().status(), retention.cancellation().reason(),
                    retention.cancellation().requestedBy(), retention.cancellation().requestedAt(),
                    retention.cancellation().decisionReason(),
                    retention.cancellation().decidedBy(), retention.cancellation().decidedAt(),
                    retention.hold().active(), retention.hold().reason(),
                    retention.hold().placedBy(), retention.hold().placedAt(),
                    retention.hold().releasedBy(), retention.hold().releasedAt(),
                    retention.eligibleForDisposal(today), retention.isDisposing(),
                    retention.blockingReasons(today), retention.disposal().disposedBy(),
                    retention.disposal().disposedAt(), retention.disposal().lastFailure(),
                    retention.disposal().purgedAttachments(), retention.disposal().purgedFiles(),
                    retention.updatedAt());
        }

        private static String text(LocalDate date) {
            return date == null ? null : date.toString();
        }
    }
}
