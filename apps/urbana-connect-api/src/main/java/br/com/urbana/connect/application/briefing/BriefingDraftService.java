package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import br.com.urbana.connect.domain.briefing.model.BriefingCorrectionField;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition;
import br.com.urbana.connect.domain.briefing.model.BriefingFormRequirements;
import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.model.PhotoPublication;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingFileStorage;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Customer draft, explicit submission and assigned-architect review use cases.
 * The draft is editable only in DRAFT; submission and review are atomic
 * conditional transitions, so a repeated or concurrent request cannot create a
 * second submission, notice or decision.
 */
public final class BriefingDraftService {
    private static final Logger LOGGER = LoggerFactory.getLogger(BriefingDraftService.class);
    private static final int MAX_ENVIRONMENT_LENGTH = 120;
    private static final int MAX_NOTES_LENGTH = 2000;
    private static final int MAX_MISSING_ITEMS = 20;
    private static final int MAX_MISSING_ITEM_LENGTH = 200;
    private static final BigDecimal MAX_MEASUREMENT = new BigDecimal("100");

    private final BriefingDraftGateway drafts;
    private final BriefingAttachmentGateway attachments;
    private final BriefingRetentionGateway retentions;
    private final BriefingFileStorage storage;
    private final CommercialPolicyService catalog;
    private final BriefingFormCatalog forms;
    private final BriefingProperties properties;
    private final Optional<BriefingReviewNotifier> notifier;
    private final Optional<BriefingCorrectionNotifier> correctionNotifier;
    private OperationalNoticeService operationalNotices;
    private final Clock clock;

    public BriefingDraftService(BriefingDraftGateway drafts, BriefingAttachmentGateway attachments,
                                BriefingRetentionGateway retentions, BriefingFileStorage storage,
                                CommercialPolicyService catalog, BriefingFormCatalog forms,
                                BriefingProperties properties, Optional<BriefingReviewNotifier> notifier,
                                Optional<BriefingCorrectionNotifier> correctionNotifier, Clock clock) {
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.retentions = Objects.requireNonNull(retentions, "retentions");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.forms = Objects.requireNonNull(forms, "forms");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.notifier = Objects.requireNonNull(notifier, "notifier");
        this.correctionNotifier = Objects.requireNonNull(correctionNotifier, "correctionNotifier");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Additive T09 wiring; the correction decision stays durable without it. */
    public void setOperationalNotices(OperationalNoticeService operationalNotices) {
        this.operationalNotices = operationalNotices;
    }

    public StateView state(BriefingPageService.BriefingAccess access) {
        assertContentAvailable(access.contractingUnitId());
        return viewAfterWrite(ensureDraft(access));
    }

    public PublicationView decidePublication(BriefingPageService.BriefingAccess access, Boolean authorized,
                                             String termsVersion, List<String> photos, Long version) {
        StateView state = state(access);
        PublicationView offer = state.publication();
        if (authorized == null || !offer.termsVersion().equals(termsVersion) || offer.photos().isEmpty()) {
            throw BriefingException.invalid("Invalid photo publication choice");
        }
        if (version == null || version != offer.version() || !offer.photos().equals(photos)) {
            throw BriefingException.fileChanged();
        }
        PhotoPublication decision = new PhotoPublication(authorized, termsVersion, offer.photos(), clock.instant());
        BriefingDraft updated = drafts.decidePublication(state.draft().id(), version, decision)
                .orElseThrow(BriefingException::fileChanged);
        return viewAfterWrite(updated).publication();
    }

    public record PublicationView(boolean authorized, String termsVersion, List<String> photos,
                                  long version, Instant decidedAt) {}

    public StateView save(BriefingPageService.BriefingAccess access, DraftContent content) {
        Objects.requireNonNull(content, "content");
        assertContentAvailable(access.contractingUnitId());
        BriefingDraft draft = ensureDraft(access);
        Instant now = clock.instant();
        NormalizedContent normalized = normalizedContent(draft, content);
        if (draft.isChangesRequested()) {
            return saveCorrection(draft, normalized, now);
        }
        requireEditable(draft);
        Optional<BriefingDraft> updated = drafts.updateContent(draft.id(), draft.version(),
                normalized.environmentName(), normalized.widthMeters(), normalized.lengthMeters(),
                normalized.ceilingMeters(), normalized.notes(), normalized.answers(), now);
        if (updated.isEmpty()) {
            BriefingDraft current = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
            requireEditable(current);
            throw BriefingException.invalid("briefing changed while saving; reload the draft");
        }
        return viewAfterWrite(updated.orElseThrow());
    }

    private StateView saveCorrection(BriefingDraft draft, NormalizedContent content, Instant now) {
        if (!draft.isCorrectionAvailable()) {
            throw BriefingException.correctionUnavailable();
        }
        List<String> changedButNotRequested = new ArrayList<>();
        if (!Objects.equals(draft.environmentName(), content.environmentName())
                && !draft.allows(BriefingCorrectionField.ENVIRONMENT_NAME)) {
            changedButNotRequested.add("environmentName");
        }
        if (!sameMeasurement(draft.widthMeters(), content.widthMeters())
                && !draft.allows(BriefingCorrectionField.MEASUREMENTS)) {
            changedButNotRequested.add("widthMeters");
        }
        if (!sameMeasurement(draft.lengthMeters(), content.lengthMeters())
                && !draft.allows(BriefingCorrectionField.MEASUREMENTS)) {
            changedButNotRequested.add("lengthMeters");
        }
        if (!sameMeasurement(draft.ceilingMeters(), content.ceilingMeters())
                && !draft.allows(BriefingCorrectionField.MEASUREMENTS)) {
            changedButNotRequested.add("ceilingMeters");
        }
        if (!Objects.equals(draft.notes(), content.notes())
                && !draft.allows(BriefingCorrectionField.NOTES)) {
            changedButNotRequested.add("notes");
        }
        for (String questionId : changedAnswers(draft.answers(), content.answers())) {
            if (!draft.allowsQuestion(questionId)) {
                changedButNotRequested.add("answers." + questionId);
            }
        }
        if (!changedButNotRequested.isEmpty()) {
            throw BriefingException.fieldNotRequested(changedButNotRequested);
        }
        if (!contentChanges(draft, content)) {
            return viewAfterWrite(draft);
        }
        Optional<BriefingDraft> updated = drafts.updateCorrectionContent(draft.id(), draft.version(),
                content.environmentName(), content.widthMeters(), content.lengthMeters(),
                content.ceilingMeters(), content.notes(), content.answers(), now);
        if (updated.isEmpty()) {
            BriefingDraft current = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
            if (current.isChangesRequested()) {
                if (!current.isCorrectionAvailable()) {
                    throw BriefingException.correctionUnavailable();
                }
                throw BriefingException.invalid("briefing changed while saving; reload the correction");
            }
            throw BriefingException.locked();
        }
        return viewAfterWrite(updated.orElseThrow());
    }

    private static boolean contentChanges(BriefingDraft draft, NormalizedContent content) {
        return !Objects.equals(draft.environmentName(), content.environmentName())
                || !sameMeasurement(draft.widthMeters(), content.widthMeters())
                || !sameMeasurement(draft.lengthMeters(), content.lengthMeters())
                || !sameMeasurement(draft.ceilingMeters(), content.ceilingMeters())
                || !Objects.equals(draft.notes(), content.notes())
                || !Objects.equals(draft.answers(), content.answers());
    }

    /** Measurements are numeric values, so equality must ignore the BigDecimal scale. */
    private static boolean sameMeasurement(BigDecimal left, BigDecimal right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.compareTo(right) == 0;
    }

    private static Set<String> changedAnswers(Map<String, List<String>> before,
                                              Map<String, List<String>> after) {
        Set<String> changed = new LinkedHashSet<>();
        Set<String> ids = new LinkedHashSet<>();
        ids.addAll(before.keySet());
        ids.addAll(after.keySet());
        for (String id : ids) {
            if (!Objects.equals(before.get(id), after.get(id))) {
                changed.add(id);
            }
        }
        return changed;
    }

    private NormalizedContent normalizedContent(BriefingDraft draft, DraftContent content) {
        BriefingFormDefinition form = form(draft.serviceType());
        Map<String, List<String>> answers = draft.answers();
        if (content.answers() != null) {
            Map<String, List<String>> incoming;
            try {
                incoming = form.normalizeAnswers(content.answers());
            } catch (IllegalArgumentException invalid) {
                throw BriefingException.invalid(invalid.getMessage());
            }
            Map<String, List<String>> merged = new LinkedHashMap<>(draft.answers());
            for (String answerId : content.answers().keySet()) {
                List<String> value = incoming.get(answerId);
                if (value == null) {
                    merged.remove(answerId);
                } else {
                    merged.put(answerId, value);
                }
            }
            answers = Map.copyOf(merged);
        }
        return new NormalizedContent(
                blankToNull(cleanText(content.environmentName(), MAX_ENVIRONMENT_LENGTH, "environmentName")),
                measurement(content.widthMeters(), "widthMeters"),
                measurement(content.lengthMeters(), "lengthMeters"),
                measurement(content.ceilingMeters(), "ceilingMeters"),
                cleanText(content.notes(), MAX_NOTES_LENGTH, "notes"),
                answers);
    }

    /**
     * Explicit customer action. A draft transitions to AWAITING_REVIEW; a
     * corrected unit starts a new revision. Repeating the same action is
     * idempotent and never notifies the architect again.
     */
    public StateView submit(BriefingPageService.BriefingAccess access) {
        assertContentAvailable(access.contractingUnitId());
        BriefingDraft draft = ensureDraft(access);
        if (draft.isAwaitingReview()) {
            return viewAfterWrite(draft);
        }
        Instant now = clock.instant();
        if (draft.isChangesRequested()) {
            if (!draft.isCorrectionAvailable()) {
                throw BriefingException.correctionUnavailable();
            }
            BriefingFormRequirements requirements = requirements(draft.serviceType());
            List<String> missing = missingRequirements(draft, requirements,
                    requirements.videoRequired() || draft.allows(BriefingCorrectionField.VIDEO));
            if (!missing.isEmpty()) {
                throw BriefingException.incomplete(missing);
            }
            Optional<BriefingDraft> resubmitted = drafts.resubmitForReview(draft.id(),
                    draft.version(), now);
            if (resubmitted.isEmpty()) {
                BriefingDraft current = drafts.findById(draft.id())
                        .orElseThrow(BriefingException::notFound);
                if (current.isAwaitingReview()) {
                    return viewAfterWrite(current);
                }
                if (current.isChangesRequested()) {
                    throw BriefingException.invalid(
                            "briefing changed while submitting; reload and try again");
                }
                throw BriefingException.locked();
            }
            BriefingDraft accepted = resubmitted.orElseThrow();
            assertContentAvailable(accepted.contractingUnitId());
            notifySubmitted(accepted);
            return viewAfterWrite(accepted);
        }
        requireEditable(draft);
        BriefingFormRequirements requirements = requirements(draft.serviceType());
        List<String> missing = missingRequirements(draft, requirements, requirements.videoRequired());
        if (!missing.isEmpty()) {
            throw BriefingException.incomplete(missing);
        }
        Optional<BriefingDraft> submitted = drafts.submitForReview(draft.id(), draft.version(), now);
        if (submitted.isEmpty()) {
            BriefingDraft current = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
            if (current.isAwaitingReview()) {
                return viewAfterWrite(current);
            }
            requireEditable(current);
            // The content changed between validation and transition. The
            // customer must review the current draft and submit again.
            throw BriefingException.invalid("briefing changed while submitting; reload and try again");
        }
        BriefingDraft accepted = submitted.orElseThrow();
        assertContentAvailable(accepted.contractingUnitId());
        notifySubmitted(accepted);
        return viewAfterWrite(accepted);
    }

    public BriefingAttachment upload(BriefingPageService.BriefingAccess access,
                                     BriefingAttachmentKind kind, byte[] bytes) {
        return upload(access, kind, null, bytes);
    }

    public BriefingAttachment upload(BriefingPageService.BriefingAccess access,
                                     BriefingAttachmentKind kind, String questionId, byte[] bytes) {
        Objects.requireNonNull(kind, "kind");
        assertContentAvailable(access.contractingUnitId());
        BriefingDraft draft = ensureDraft(access);
        BriefingFormDefinition form = form(draft.serviceType());
        BriefingFormDefinition.Question question = null;
        if (questionId != null && !questionId.isBlank()) {
            question = form.question(questionId.trim());
            if (question == null || !question.isFileUpload()
                    || !form.visibleQuestions(draft.answers()).contains(question)) {
                throw BriefingException.invalid("unknown or hidden upload question: " + questionId);
            }
            if (!acceptsKind(question, kind)) {
                throw BriefingException.unsupportedFileType();
            }
        } else if (kind == BriefingAttachmentKind.DOCUMENT) {
            throw BriefingException.unsupportedFileType();
        }
        BriefingCorrectionField field = attachmentField(kind);
        requireUploadAllowed(draft, field, question == null ? null : question.id());
        if (!storage.enabled()) {
            throw BriefingException.storageUnavailable();
        }
        BriefingFormRequirements requirements = requirements(access.serviceType());
        long limit = limitFor(kind);
        if (bytes == null || bytes.length == 0) {
            throw BriefingException.unsupportedFileType();
        }
        if (bytes.length > limit) {
            throw BriefingException.fileTooLarge();
        }
        String contentType = detectContentType(bytes);
        if (contentType == null || !matchesKind(kind, contentType)) {
            throw BriefingException.unsupportedFileType();
        }
        enforceUploadLimit(draft, kind, question, requirements);
        String storageKey = UUID.randomUUID() + extensionFor(contentType);
        try {
            storage.store(storageKey, bytes);
        } catch (IOException failure) {
            throw new BriefingException(BriefingException.Code.STORAGE_UNAVAILABLE,
                    "Private attachment storage is unavailable", failure);
        }
        // Re-check the lock after the file landed so a concurrent submission
        // cannot accept a late attachment.
        BriefingDraft currentDraft = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
        if (isContentDisposed(currentDraft.contractingUnitId())) {
            storage.delete(storageKey);
            throw BriefingException.notFound();
        }
        if (!uploadStillAllowed(currentDraft, field, question == null ? null : question.id())) {
            storage.delete(storageKey);
            throw notAllowedForCurrentState(currentDraft, field, question == null ? null : question.id());
        }
        BriefingAttachment attachment = new BriefingAttachment(UUID.randomUUID().toString(), draft.id(),
                kind, storageKey, contentType, bytes.length, clock.instant(), 0,
                question == null ? null : question.id(), List.of());
        BriefingAttachment saved;
        try {
            saved = attachments.save(attachment);
        } catch (RuntimeException failure) {
            storage.delete(storageKey);
            throw failure;
        }
        if (isContentDisposed(draft.contractingUnitId())) {
            attachments.deleteByIdAndBriefingId(saved.id(), draft.id());
            storage.delete(storageKey);
            throw BriefingException.notFound();
        }
        return saved;
    }

    /**
     * Replaces one already identified attachment slot during a requested
     * correction. The slot keeps its identifier and kind; only its private
     * content changes. The old object is deleted after the conditional
     * metadata update wins, so a failed replacement never removes the file the
     * customer can still see.
     */
    public BriefingAttachment replace(BriefingPageService.BriefingAccess access, String fileId,
                                      byte[] bytes) {
        if (fileId == null || fileId.isBlank()) {
            throw BriefingException.notFound();
        }
        assertContentAvailable(access.contractingUnitId());
        BriefingDraft draft = ensureDraft(access);
        BriefingAttachment existing = attachments.findByIdAndBriefingId(fileId, draft.id())
                .orElseThrow(BriefingException::notFound);
        BriefingCorrectionField field = attachmentField(existing.kind());
        if (!draft.isChangesRequested()) {
            throw BriefingException.locked();
        }
        if (!draft.isCorrectionAvailable()) {
            throw BriefingException.correctionUnavailable();
        }
        if (!uploadStillAllowed(draft, field, existing.questionId())) {
            throw notAllowedForCurrentState(draft, field, existing.questionId());
        }
        if (!storage.enabled()) {
            throw BriefingException.storageUnavailable();
        }
        long limit = limitFor(existing.kind());
        if (bytes == null || bytes.length == 0) {
            throw BriefingException.unsupportedFileType();
        }
        if (bytes.length > limit) {
            throw BriefingException.fileTooLarge();
        }
        String contentType = detectContentType(bytes);
        if (contentType == null || !matchesKind(existing.kind(), contentType)) {
            throw BriefingException.unsupportedFileType();
        }

        String storageKey = UUID.randomUUID() + extensionFor(contentType);
        try {
            storage.store(storageKey, bytes);
        } catch (IOException failure) {
            throw new BriefingException(BriefingException.Code.STORAGE_UNAVAILABLE,
                    "Private attachment storage is unavailable", failure);
        }
        Optional<BriefingAttachment> replaced;
        try {
            BriefingDraft current = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
            if (!current.isChangesRequested()) {
                throw BriefingException.locked();
            }
            if (current.version() != draft.version()) {
                throw BriefingException.fileChanged();
            }
            if (!current.isCorrectionAvailable()) {
                throw BriefingException.correctionUnavailable();
            }
            if (!uploadStillAllowed(current, field, existing.questionId())) {
                throw notAllowedForCurrentState(current, field, existing.questionId());
            }
            BriefingAttachment candidate = new BriefingAttachment(existing.id(), existing.briefingId(),
                    existing.kind(), storageKey, contentType, bytes.length, existing.createdAt(),
                    existing.version(), existing.questionId(), existing.supersededStorageKeys());
            replaced = attachments.replace(existing.id(), existing.version(), existing.storageKey(),
                    candidate);
        } catch (RuntimeException failure) {
            storage.delete(storageKey);
            throw failure;
        }
        if (replaced.isEmpty()) {
            storage.delete(storageKey);
            throw BriefingException.fileChanged();
        }
        if (isContentDisposed(draft.contractingUnitId())) {
            storage.delete(storageKey);
            throw BriefingException.notFound();
        }
        // Access was already switched to the new object inside the conditional
        // update. Deletion is best effort; retention still owns any object that
        // could not be removed here, and the replacement key remains recorded
        // in the attachment metadata for the exact briefing.
        try {
            storage.delete(existing.storageKey());
        } catch (RuntimeException failure) {
            LOGGER.warn("Superseded briefing attachment object was not removed for briefing {}",
                    draft.id(), failure);
        }
        return replaced.orElseThrow();
    }

    public StoredFile customerFile(BriefingPageService.BriefingAccess access, String fileId) {
        assertContentAvailable(access.contractingUnitId());
        BriefingDraft draft = drafts.findByContractingUnitId(access.contractingUnitId())
                .orElseThrow(BriefingException::notFound);
        BriefingAttachment attachment = attachments.findByIdAndBriefingId(fileId, draft.id())
                .orElseThrow(BriefingException::notFound);
        return loadGuarded(attachment, draft.contractingUnitId());
    }

    public StateView architectView(BriefingArchitectPrincipal principal, String briefingId) {
        Objects.requireNonNull(principal, "principal");
        BriefingDraft draft = drafts.findById(briefingId).orElseThrow(BriefingException::notFound);
        if (!principal.responsibleFor(draft)) {
            throw BriefingException.notFound();
        }
        assertContentAvailable(draft.contractingUnitId());
        StateView view = viewFor(draft);
        assertContentAvailable(draft.contractingUnitId());
        return view;
    }

    public QueueSnapshot architectQueue(BriefingArchitectPrincipal principal) {
        Objects.requireNonNull(principal, "principal");
        List<QueueItem> items = drafts.findAwaitingReviewByArchitectId(principal.id()).stream()
                .filter(draft -> !isContentDisposed(draft.contractingUnitId()))
                .map(draft -> new QueueItem(draft.id(), draft.status(), draft.serviceType(),
                        serviceName(draft.serviceType()), draft.environmentName(), draft.submittedAt(),
                        draft.revision(), attachments.countByBriefingIdAndKind(draft.id(),
                        BriefingAttachmentKind.PHOTO.name())))
                .toList();
        return new QueueSnapshot(items, items.size());
    }

    public ReviewResult review(BriefingArchitectPrincipal principal, String briefingId,
                               String decision, List<String> missingItems) {
        return review(principal, briefingId, decision, missingItems, List.of(), List.of());
    }

    public ReviewResult review(BriefingArchitectPrincipal principal, String briefingId,
                               String decision, List<String> missingItems,
                               List<String> correctionFields) {
        return review(principal, briefingId, decision, missingItems, correctionFields, List.of());
    }

    public ReviewResult review(BriefingArchitectPrincipal principal, String briefingId,
                               String decision, List<String> missingItems,
                               List<String> correctionFields, List<String> correctionQuestionIds) {
        Objects.requireNonNull(principal, "principal");
        BriefingDraft draft = drafts.findById(briefingId).orElseThrow(BriefingException::notFound);
        if (!principal.responsibleFor(draft)) {
            throw BriefingException.notFound();
        }
        assertContentAvailable(draft.contractingUnitId());
        String reviewedStatus = reviewStatus(decision);
        List<String> normalizedMissing = normalizedMissingItems(reviewedStatus, missingItems);
        List<String> normalizedQuestions = normalizedCorrectionQuestionIds(draft,
                reviewedStatus, correctionQuestionIds);
        List<String> normalizedFields = normalizedCorrectionFields(reviewedStatus, correctionFields,
                normalizedQuestions);
        ReviewResult repeated = repeatedDecision(draft, reviewedStatus, normalizedMissing,
                normalizedFields, normalizedQuestions);
        if (repeated != null) {
            return repeated;
        }
        Optional<BriefingDraft> reviewed = drafts.recordReview(draft.id(), reviewedStatus,
                principal.id(), normalizedMissing, normalizedFields, normalizedQuestions,
                clock.instant());
        if (reviewed.isEmpty()) {
            BriefingDraft current = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
            ReviewResult concurrent = repeatedDecision(current, reviewedStatus, normalizedMissing,
                    normalizedFields, normalizedQuestions);
            if (concurrent != null) {
                return concurrent;
            }
            if (current.isEditable()) {
                throw BriefingException.reviewNotPending();
            }
            throw BriefingException.reviewAlreadyDecided();
        }
        BriefingDraft decided = reviewed.orElseThrow();
        assertContentAvailable(decided.contractingUnitId());
        notifyCorrection(decided);
        return new ReviewResult(viewAfterWrite(decided), false);
    }

    public StoredFile architectFile(BriefingArchitectPrincipal principal, String briefingId, String fileId) {
        Objects.requireNonNull(principal, "principal");
        BriefingDraft draft = drafts.findById(briefingId).orElseThrow(BriefingException::notFound);
        if (!principal.responsibleFor(draft)) {
            throw BriefingException.notFound();
        }
        assertContentAvailable(draft.contractingUnitId());
        BriefingAttachment attachment = attachments.findByIdAndBriefingId(fileId, draft.id())
                .orElseThrow(BriefingException::notFound);
        return loadGuarded(attachment, draft.contractingUnitId());
    }

    private ReviewResult repeatedDecision(BriefingDraft draft, String decision, List<String> missing,
                                          List<String> correctionFields,
                                          List<String> correctionQuestionIds) {
        if (draft.status().equals(decision)) {
            if (draft.missingItems().equals(missing)
                    && draft.correctionFields().equals(correctionFields)
                    && draft.correctionQuestionIds().equals(correctionQuestionIds)) {
                return new ReviewResult(viewAfterWrite(draft), true);
            }
            throw BriefingException.reviewAlreadyDecided();
        }
        if (draft.isAwaitingReview()) {
            return null;
        }
        if (draft.isEditable()) {
            throw BriefingException.reviewNotPending();
        }
        throw BriefingException.reviewAlreadyDecided();
    }

    private List<String> missingRequirements(BriefingDraft draft, BriefingFormRequirements requirements,
                                             boolean videoRequired) {
        List<String> missing = new ArrayList<>();
        if (requirements.measurementsRequired()
                && (draft.widthMeters() == null || draft.lengthMeters() == null)) {
            missing.add("MEASUREMENTS");
        }
        List<BriefingAttachment> files = attachments.findByBriefingId(draft.id());
        long photos = files.stream()
                .filter(file -> file.kind() == BriefingAttachmentKind.PHOTO)
                .count();
        if (photos < requirements.minPhotos()) {
            missing.add("PHOTOS");
        }
        if (videoRequired) {
            long videos = files.stream()
                    .filter(file -> file.kind() == BriefingAttachmentKind.VIDEO)
                    .count();
            if (videos < 1) {
                missing.add("VIDEO");
            }
        }
        missing.addAll(form(draft.serviceType()).missingRequiredAnswers(draft.answers(), files));
        return List.copyOf(new LinkedHashSet<>(missing));
    }

    private void notifySubmitted(BriefingDraft draft) {
        if (notifier.isEmpty()) {
            return;
        }
        try {
            notifier.orElseThrow().notifySubmitted(new BriefingReviewNotice(draft.id(),
                    serviceName(draft.serviceType()), draft.submittedAt()));
        } catch (RuntimeException failure) {
            // The durable queue item is already committed. A failed internal
            // notice must not roll back or duplicate the submission.
            LOGGER.warn("Internal briefing review notice not delivered for briefing {}", draft.id(), failure);
        }
    }

    private void notifyCorrection(BriefingDraft draft) {
        if (!draft.isCorrectionAvailable()) {
            return;
        }
        if (operationalNotices != null) {
            try {
                operationalNotices.correctionRequested(draft);
            } catch (RuntimeException failure) {
                // The review decision is already durable. The notice intent can
                // be rebuilt only from the same unit provenance, never from an
                // inferred link.
                LOGGER.warn("Correction notice not queued for briefing {}", draft.id());
            }
        }
        if (correctionNotifier.isEmpty()) {
            return;
        }
        try {
            correctionNotifier.orElseThrow().notifyCorrectionRequested(
                    new BriefingCorrectionNotice(draft.id(), draft.revision(),
                            draft.correctionFields(), draft.reviewedAt()));
        } catch (RuntimeException failure) {
            // The durable review decision is already committed. A failed
            // simulated/outbound notice must not roll it back or retry here.
            LOGGER.warn("Correction guidance not delivered for briefing {}", draft.id(), failure);
        }
    }

    private static void requireEditable(BriefingDraft draft) {
        if (!draft.isEditable()) {
            throw BriefingException.locked();
        }
    }

    private static BriefingCorrectionField attachmentField(BriefingAttachmentKind kind) {
        return switch (kind) {
            case PHOTO -> BriefingCorrectionField.PHOTOS;
            case VIDEO -> BriefingCorrectionField.VIDEO;
            case DOCUMENT -> BriefingCorrectionField.FORM_ANSWERS;
        };
    }

    private static void requireUploadAllowed(BriefingDraft draft, BriefingCorrectionField field,
                                             String questionId) {
        if (draft.isEditable()) {
            return;
        }
        if (draft.isChangesRequested()) {
            if (!draft.isCorrectionAvailable()) {
                throw BriefingException.correctionUnavailable();
            }
            if (!uploadStillAllowed(draft, field, questionId)) {
                throw notAllowedForCurrentState(draft, field, questionId);
            }
            return;
        }
        throw BriefingException.locked();
    }

    private static boolean uploadStillAllowed(BriefingDraft draft, BriefingCorrectionField field,
                                              String questionId) {
        if (draft.isEditable()) {
            return true;
        }
        if (!draft.isChangesRequested() || !draft.isCorrectionAvailable()) {
            return false;
        }
        return draft.allows(field) || (questionId != null && draft.allowsQuestion(questionId));
    }

    private static BriefingException notAllowedForCurrentState(BriefingDraft draft,
                                                               BriefingCorrectionField field,
                                                               String questionId) {
        if (draft.isChangesRequested()) {
            if (!draft.isCorrectionAvailable()) {
                return BriefingException.correctionUnavailable();
            }
            if (questionId != null && draft.correctionFields().contains("FORM_ANSWERS")
                    && !draft.allowsQuestion(questionId)) {
                return BriefingException.fieldNotRequested(List.of("answers." + questionId));
            }
            return BriefingException.fieldNotRequested(List.of(field.name()));
        }
        return BriefingException.locked();
    }

    private void enforceUploadLimit(BriefingDraft draft, BriefingAttachmentKind kind,
                                    BriefingFormDefinition.Question question,
                                    BriefingFormRequirements requirements) {
        long byKind = attachments.countByBriefingIdAndKind(draft.id(), kind.name());
        if (kind == BriefingAttachmentKind.PHOTO && byKind >= requirements.maxPhotos()) {
            throw BriefingException.attachmentLimit();
        }
        if (kind == BriefingAttachmentKind.VIDEO && byKind >= requirements.maxVideos()) {
            throw BriefingException.attachmentLimit();
        }
        if (question != null) {
            long byQuestion = attachments.countByBriefingIdAndQuestionId(draft.id(), question.id());
            if (byQuestion >= question.fileSpec().maxFiles()) {
                throw BriefingException.attachmentLimit();
            }
        }
        if (kind == BriefingAttachmentKind.DOCUMENT && question == null) {
            throw BriefingException.attachmentLimit();
        }
    }

    private long limitFor(BriefingAttachmentKind kind) {
        return switch (kind) {
            case PHOTO -> properties.getMaxPhotoBytes();
            case VIDEO -> properties.getMaxVideoBytes();
            case DOCUMENT -> properties.getMaxDocumentBytes();
        };
    }

    private static boolean acceptsKind(BriefingFormDefinition.Question question,
                                       BriefingAttachmentKind kind) {
        if (question.fileSpec() == null) {
            return false;
        }
        return question.fileSpec().types().stream().map(type -> type.toLowerCase(Locale.ROOT))
                .anyMatch(type -> switch (kind) {
                    case PHOTO -> type.equals("imagem") || type.equals("image");
                    case VIDEO -> type.equals("vídeo") || type.equals("video");
                    case DOCUMENT -> type.equals("pdf");
                });
    }

    private StoredFile load(BriefingAttachment attachment) {
        try {
            return new StoredFile(storage.load(attachment.storageKey()), attachment.contentType());
        } catch (IOException failure) {
            throw new BriefingException(BriefingException.Code.STORAGE_UNAVAILABLE,
                    "Private attachment is unavailable", failure);
        }
    }

    private StoredFile loadGuarded(BriefingAttachment attachment, String contractingUnitId) {
        StoredFile file = load(attachment);
        assertContentAvailable(contractingUnitId);
        return file;
    }

    private StateView viewFor(BriefingDraft draft) {
        BriefingFormRequirements requirements = requirements(draft.serviceType());
        return new StateView(draft, serviceName(draft.serviceType()), requirements,
                attachments.findByBriefingId(draft.id()), form(draft.serviceType()));
    }

    /** Public form definition for the authenticated customer workspace. */
    public BriefingFormDefinition form(BriefingPageService.BriefingAccess access) {
        assertContentAvailable(access.contractingUnitId());
        BriefingDraft draft = ensureDraft(access);
        return form(draft.serviceType());
    }

    private StateView viewAfterWrite(BriefingDraft draft) {
        assertContentAvailable(draft.contractingUnitId());
        return viewFor(draft);
    }

    /**
     * The tombstone is the source of truth once disposal starts. Checking it
     * before and after content creation/update closes the read/creation race
     * that could otherwise resurrect a briefing from an old client or backup.
     */
    private void assertContentAvailable(String contractingUnitId) {
        if (isContentDisposed(contractingUnitId)) {
            throw BriefingException.notFound();
        }
    }

    private boolean isContentDisposed(String contractingUnitId) {
        return contractingUnitId != null && retentions.findByContractingUnitId(contractingUnitId)
                .filter(BriefingRetention::blocksContentAccess)
                .isPresent();
    }

    private BriefingDraft ensureDraft(BriefingPageService.BriefingAccess access) {
        assertContentAvailable(access.contractingUnitId());
        Optional<BriefingDraft> existing = drafts.findByContractingUnitId(access.contractingUnitId());
        if (existing.isPresent()) {
            BriefingDraft draft = existing.orElseThrow();
            if (!draft.contactId().equals(access.contactId())) {
                throw BriefingException.notFound();
            }
            assertContentAvailable(draft.contractingUnitId());
            return draft;
        }
        BriefingFormDefinition form = form(access.serviceType());
        BriefingDraft draft = BriefingDraft.empty(UUID.randomUUID().toString(), access.chargeId(),
                access.contractingUnitId(), access.conversationId(), access.contactId(),
                access.serviceType(), form.version(), blankToNull(properties.getDefaultArchitectId()),
                access.environmentLabel(), clock.instant());
        BriefingDraft created;
        try {
            created = drafts.create(draft);
        } catch (DuplicateKeyException race) {
            BriefingDraft found = drafts.findByContractingUnitId(access.contractingUnitId())
                    .filter(candidate -> candidate.contactId().equals(access.contactId()))
                    .orElseThrow(BriefingException::notFound);
            assertContentAvailable(found.contractingUnitId());
            return found;
        }
        if (isContentDisposed(created.contractingUnitId())) {
            drafts.deleteById(created.id());
            throw BriefingException.notFound();
        }
        return created;
    }

    private String serviceName(String serviceType) {
        try {
            return catalog.service(serviceType).name();
        } catch (RuntimeException unavailable) {
            return serviceType;
        }
    }

    private BriefingFormRequirements requirements(String serviceType) {
        return BriefingFormPolicy.requirementsFor(serviceType)
                .orElseThrow(BriefingException::formNotAvailable);
    }

    private BriefingFormDefinition form(String serviceType) {
        return forms.formFor(serviceType).orElseThrow(BriefingException::formNotAvailable);
    }

    private static String reviewStatus(String decision) {
        if (decision == null || decision.isBlank()) {
            throw BriefingException.invalidReview("decision is required");
        }
        String normalized = decision.trim().toUpperCase(Locale.ROOT);
        if (!BriefingDraft.APPROVED.equals(normalized)
                && !BriefingDraft.CHANGES_REQUESTED.equals(normalized)) {
            throw BriefingException.invalidReview("unsupported review decision");
        }
        return normalized;
    }

    private static List<String> normalizedMissingItems(String decision, List<String> missingItems) {
        if (BriefingDraft.APPROVED.equals(decision)) {
            if (missingItems != null && !missingItems.isEmpty()) {
                throw BriefingException.invalidReview("an approval cannot list missing items");
            }
            return List.of();
        }
        if (missingItems == null || missingItems.isEmpty()) {
            throw BriefingException.invalidReview("changes requested require at least one missing item");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String item : missingItems) {
            if (item == null || item.isBlank()) {
                throw BriefingException.invalidReview("missing items must not be blank");
            }
            String trimmed = item.trim();
            if (trimmed.length() > MAX_MISSING_ITEM_LENGTH) {
                throw BriefingException.invalidReview("a missing item exceeds the allowed length");
            }
            normalized.add(trimmed);
            if (normalized.size() > MAX_MISSING_ITEMS) {
                throw BriefingException.invalidReview("too many missing items");
            }
        }
        return List.copyOf(normalized);
    }

    private static List<String> normalizedCorrectionFields(String decision,
                                                           List<String> correctionFields,
                                                           List<String> correctionQuestionIds) {
        if (BriefingDraft.APPROVED.equals(decision)) {
            if ((correctionFields != null && !correctionFields.isEmpty())
                    || (correctionQuestionIds != null && !correctionQuestionIds.isEmpty())) {
                throw BriefingException.invalidReview("an approval cannot release correction fields");
            }
            return List.of();
        }
        EnumSet<BriefingCorrectionField> normalized = EnumSet.noneOf(BriefingCorrectionField.class);
        if (correctionFields != null) {
            for (String field : correctionFields) {
                BriefingCorrectionField parsed = BriefingCorrectionField.parse(field)
                        .orElseThrow(() -> BriefingException.invalidReview(
                                "unsupported correction field"));
                normalized.add(parsed);
            }
        }
        if (correctionQuestionIds != null && !correctionQuestionIds.isEmpty()
                && !normalized.contains(BriefingCorrectionField.FORM_ANSWERS)) {
            normalized.add(BriefingCorrectionField.FORM_ANSWERS);
        }
        if (normalized.contains(BriefingCorrectionField.FORM_ANSWERS)
                && (correctionQuestionIds == null || correctionQuestionIds.isEmpty())) {
            throw BriefingException.invalidReview(
                    "releasing the official answers requires at least one question");
        }
        return normalized.stream().map(Enum::name).toList();
    }

    private List<String> normalizedCorrectionQuestionIds(BriefingDraft draft, String decision,
                                                         List<String> questionIds) {
        if (BriefingDraft.APPROVED.equals(decision)) {
            if (questionIds != null && !questionIds.isEmpty()) {
                throw BriefingException.invalidReview("an approval cannot release questions");
            }
            return List.of();
        }
        if (questionIds == null || questionIds.isEmpty()) {
            return List.of();
        }
        BriefingFormDefinition form = form(draft.serviceType());
        Map<String, BriefingFormDefinition.Question> byId = form.questionsById();
        Set<String> requested = new LinkedHashSet<>();
        for (String raw : questionIds) {
            if (raw == null || raw.isBlank()) {
                throw BriefingException.invalidReview("correction questions must not be blank");
            }
            String id = raw.trim();
            BriefingFormDefinition.Question question = byId.get(id);
            if (question == null || question.type() == BriefingFormDefinition.QuestionType.VIDEO_GUIDANCE) {
                throw BriefingException.invalidReview("unsupported correction question: " + id);
            }
            requested.add(id);
            if (requested.size() > 100) {
                throw BriefingException.invalidReview("too many correction questions");
            }
        }
        return form.allQuestions().stream()
                .map(BriefingFormDefinition.Question::id)
                .filter(requested::contains)
                .toList();
    }

    private static boolean matchesKind(BriefingAttachmentKind kind, String contentType) {
        return switch (kind) {
            case PHOTO -> contentType.startsWith("image/");
            case VIDEO -> contentType.startsWith("video/");
            case DOCUMENT -> "application/pdf".equals(contentType);
        };
    }

    private static String detectContentType(byte[] bytes) {
        if (startsWith(bytes, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})) {
            return "image/jpeg";
        }
        if (startsWith(bytes, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A})) {
            return "image/png";
        }
        if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return "image/webp";
        }
        if (bytes.length >= 12 && bytes[4] == 'f' && bytes[5] == 't' && bytes[6] == 'y' && bytes[7] == 'p') {
            return bytes[8] == 'q' && bytes[9] == 't' ? "video/quicktime" : "video/mp4";
        }
        if (startsWith(bytes, new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3})) {
            return "video/webm";
        }
        if (startsWith(bytes, new byte[]{'%', 'P', 'D', 'F', '-'})) {
            return "application/pdf";
        }
        return null;
    }

    private static String extensionFor(String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "video/quicktime" -> ".mov";
            case "video/webm" -> ".webm";
            case "application/pdf" -> ".pdf";
            default -> ".mp4";
        };
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if (bytes[index] != prefix[index]) {
                return false;
            }
        }
        return true;
    }

    private static BigDecimal measurement(BigDecimal value, String field) {
        if (value == null) {
            return null;
        }
        if (value.signum() <= 0 || value.compareTo(MAX_MEASUREMENT) > 0
                || value.stripTrailingZeros().scale() > 2) {
            throw BriefingException.invalid(field + " must be greater than zero, at most 100, with up to 2 decimals");
        }
        return value.stripTrailingZeros();
    }

    private static String cleanText(String value, int maximum, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > maximum) {
            throw BriefingException.invalid(field + " exceeds the allowed length");
        }
        return trimmed;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record DraftContent(String environmentName, BigDecimal widthMeters, BigDecimal lengthMeters,
                               BigDecimal ceilingMeters, String notes,
                               Map<String, List<String>> answers) {
        public DraftContent(String environmentName, BigDecimal widthMeters, BigDecimal lengthMeters,
                            BigDecimal ceilingMeters, String notes) {
            this(environmentName, widthMeters, lengthMeters, ceilingMeters, notes, null);
        }
    }

    private record NormalizedContent(String environmentName, BigDecimal widthMeters,
                                     BigDecimal lengthMeters, BigDecimal ceilingMeters, String notes,
                                     Map<String, List<String>> answers) {
    }

    public record StateView(BriefingDraft draft, String serviceName,
                            BriefingFormRequirements requirements, List<BriefingAttachment> attachments,
                            BriefingFormDefinition form) {
        public PublicationView publication() {
            List<String> photos = PhotoPublication.scope(attachments);
            PhotoPublication choice = draft.photoPublication();
            return new PublicationView(choice != null && choice.appliesTo(photos),
                    PhotoPublication.VERSION, photos, draft.version(),
                    choice == null ? null : choice.decidedAt());
        }

        public StateView {
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
        }
    }

    public record QueueItem(String briefingId, String status, String serviceType, String serviceName,
                            String environmentName, Instant submittedAt, long revision,
                            long photoCount) {
    }

    public record QueueSnapshot(List<QueueItem> items, int waitingCount) {
        public QueueSnapshot {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record ReviewResult(StateView state, boolean duplicate) {
    }

    public record StoredFile(byte[] bytes, String contentType) {
        public StoredFile {
            Objects.requireNonNull(bytes, "bytes");
            Objects.requireNonNull(contentType, "contentType");
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof StoredFile file)) {
                return false;
            }
            return contentType.equals(file.contentType) && Arrays.equals(bytes, file.bytes);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(bytes) + contentType.hashCode();
        }

        @Override
        public String toString() {
            return "StoredFile[bytes=" + bytes.length + ", contentType=" + contentType + "]";
        }
    }
}
