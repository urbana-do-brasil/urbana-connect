package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingFormRequirements;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingFileStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    private final BriefingFileStorage storage;
    private final CommercialPolicyService catalog;
    private final BriefingProperties properties;
    private final Optional<BriefingReviewNotifier> notifier;
    private final Clock clock;

    public BriefingDraftService(BriefingDraftGateway drafts, BriefingAttachmentGateway attachments,
                                BriefingFileStorage storage, CommercialPolicyService catalog,
                                BriefingProperties properties, Optional<BriefingReviewNotifier> notifier,
                                Clock clock) {
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.notifier = notifier == null ? Optional.empty() : notifier;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public StateView state(BriefingPageService.BriefingAccess access) {
        return viewFor(ensureDraft(access));
    }

    public StateView save(BriefingPageService.BriefingAccess access, DraftContent content) {
        Objects.requireNonNull(content, "content");
        BriefingDraft draft = ensureDraft(access);
        requireEditable(draft);
        Instant now = clock.instant();
        Optional<BriefingDraft> updated = drafts.updateContent(draft.id(), draft.version(),
                blankToNull(cleanText(content.environmentName(), MAX_ENVIRONMENT_LENGTH, "environmentName")),
                measurement(content.widthMeters(), "widthMeters"),
                measurement(content.lengthMeters(), "lengthMeters"),
                measurement(content.ceilingMeters(), "ceilingMeters"),
                cleanText(content.notes(), MAX_NOTES_LENGTH, "notes"), now);
        if (updated.isEmpty()) {
            BriefingDraft current = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
            requireEditable(current);
            throw BriefingException.invalid("briefing changed while saving; reload the draft");
        }
        return viewFor(updated.orElseThrow());
    }

    /**
     * Explicit customer action. The first call transitions DRAFT to
     * AWAITING_REVIEW; later calls are idempotent and never notify again.
     */
    public StateView submit(BriefingPageService.BriefingAccess access) {
        BriefingDraft draft = ensureDraft(access);
        if (draft.isAwaitingReview()) {
            return viewFor(draft);
        }
        requireEditable(draft);
        BriefingFormRequirements requirements = requirements(draft.serviceType());
        List<String> missing = missingRequirements(draft, requirements);
        if (!missing.isEmpty()) {
            throw BriefingException.incomplete(missing);
        }
        Optional<BriefingDraft> submitted = drafts.submitForReview(draft.id(), draft.version(),
                clock.instant());
        if (submitted.isEmpty()) {
            BriefingDraft current = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
            if (current.isAwaitingReview()) {
                return viewFor(current);
            }
            requireEditable(current);
            // The content changed between validation and transition. The
            // customer must review the current draft and submit again.
            throw BriefingException.invalid("briefing changed while submitting; reload and try again");
        }
        BriefingDraft accepted = submitted.orElseThrow();
        notifySubmitted(accepted);
        return viewFor(accepted);
    }

    public BriefingAttachment upload(BriefingPageService.BriefingAccess access, BriefingAttachmentKind kind, byte[] bytes) {
        Objects.requireNonNull(kind, "kind");
        BriefingDraft draft = ensureDraft(access);
        requireEditable(draft);
        if (!storage.enabled()) {
            throw BriefingException.storageUnavailable();
        }
        BriefingFormRequirements requirements = requirements(access.serviceType());
        long limit = kind == BriefingAttachmentKind.PHOTO
                ? properties.getMaxPhotoBytes() : properties.getMaxVideoBytes();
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
        long current = attachments.countByBriefingIdAndKind(draft.id(), kind.name());
        int maximum = kind == BriefingAttachmentKind.PHOTO
                ? requirements.maxPhotos() : requirements.maxVideos();
        if (current >= maximum) {
            throw BriefingException.attachmentLimit();
        }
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
        if (!currentDraft.isEditable()) {
            storage.delete(storageKey);
            throw BriefingException.locked();
        }
        BriefingAttachment attachment = new BriefingAttachment(UUID.randomUUID().toString(), draft.id(),
                kind, storageKey, contentType, bytes.length, clock.instant());
        try {
            return attachments.save(attachment);
        } catch (RuntimeException failure) {
            storage.delete(storageKey);
            throw failure;
        }
    }

    public StoredFile customerFile(BriefingPageService.BriefingAccess access, String fileId) {
        BriefingDraft draft = drafts.findByContractingUnitId(access.contractingUnitId())
                .orElseThrow(BriefingException::notFound);
        BriefingAttachment attachment = attachments.findByIdAndBriefingId(fileId, draft.id())
                .orElseThrow(BriefingException::notFound);
        return load(attachment);
    }

    public StateView architectView(BriefingArchitectPrincipal principal, String briefingId) {
        Objects.requireNonNull(principal, "principal");
        BriefingDraft draft = drafts.findById(briefingId).orElseThrow(BriefingException::notFound);
        if (!principal.responsibleFor(draft)) {
            throw BriefingException.notFound();
        }
        return viewFor(draft);
    }

    public QueueSnapshot architectQueue(BriefingArchitectPrincipal principal) {
        Objects.requireNonNull(principal, "principal");
        List<QueueItem> items = drafts.findAwaitingReviewByArchitectId(principal.id()).stream()
                .map(draft -> new QueueItem(draft.id(), draft.status(), draft.serviceType(),
                        serviceName(draft.serviceType()), draft.environmentName(), draft.submittedAt(),
                        draft.revision(), attachments.countByBriefingIdAndKind(draft.id(),
                        BriefingAttachmentKind.PHOTO.name())))
                .toList();
        return new QueueSnapshot(items, items.size());
    }

    public ReviewResult review(BriefingArchitectPrincipal principal, String briefingId,
                               String decision, List<String> missingItems) {
        Objects.requireNonNull(principal, "principal");
        BriefingDraft draft = drafts.findById(briefingId).orElseThrow(BriefingException::notFound);
        if (!principal.responsibleFor(draft)) {
            throw BriefingException.notFound();
        }
        String reviewedStatus = reviewStatus(decision);
        List<String> normalizedMissing = normalizedMissingItems(reviewedStatus, missingItems);
        ReviewResult repeated = repeatedDecision(draft, reviewedStatus, normalizedMissing);
        if (repeated != null) {
            return repeated;
        }
        Optional<BriefingDraft> reviewed = drafts.recordReview(draft.id(), reviewedStatus,
                principal.id(), normalizedMissing, clock.instant());
        if (reviewed.isEmpty()) {
            BriefingDraft current = drafts.findById(draft.id()).orElseThrow(BriefingException::notFound);
            ReviewResult concurrent = repeatedDecision(current, reviewedStatus, normalizedMissing);
            if (concurrent != null) {
                return concurrent;
            }
            if (current.isEditable()) {
                throw BriefingException.reviewNotPending();
            }
            throw BriefingException.reviewAlreadyDecided();
        }
        return new ReviewResult(viewFor(reviewed.orElseThrow()), false);
    }

    public StoredFile architectFile(BriefingArchitectPrincipal principal, String briefingId, String fileId) {
        Objects.requireNonNull(principal, "principal");
        BriefingDraft draft = drafts.findById(briefingId).orElseThrow(BriefingException::notFound);
        if (!principal.responsibleFor(draft)) {
            throw BriefingException.notFound();
        }
        BriefingAttachment attachment = attachments.findByIdAndBriefingId(fileId, draft.id())
                .orElseThrow(BriefingException::notFound);
        return load(attachment);
    }

    private ReviewResult repeatedDecision(BriefingDraft draft, String decision, List<String> missing) {
        if (draft.status().equals(decision)) {
            if (draft.missingItems().equals(missing)) {
                return new ReviewResult(viewFor(draft), true);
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

    private List<String> missingRequirements(BriefingDraft draft, BriefingFormRequirements requirements) {
        List<String> missing = new ArrayList<>();
        if (requirements.measurementsRequired()
                && (draft.widthMeters() == null || draft.lengthMeters() == null)) {
            missing.add("MEASUREMENTS");
        }
        long photos = attachments.countByBriefingIdAndKind(draft.id(), BriefingAttachmentKind.PHOTO.name());
        if (photos < requirements.minPhotos()) {
            missing.add("PHOTOS");
        }
        if (requirements.videoRequired()) {
            long videos = attachments.countByBriefingIdAndKind(draft.id(),
                    BriefingAttachmentKind.VIDEO.name());
            if (videos < 1) {
                missing.add("VIDEO");
            }
        }
        return List.copyOf(missing);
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

    private static void requireEditable(BriefingDraft draft) {
        if (!draft.isEditable()) {
            throw BriefingException.locked();
        }
    }

    private StoredFile load(BriefingAttachment attachment) {
        try {
            return new StoredFile(storage.load(attachment.storageKey()), attachment.contentType());
        } catch (IOException failure) {
            throw new BriefingException(BriefingException.Code.STORAGE_UNAVAILABLE,
                    "Private attachment is unavailable", failure);
        }
    }

    private StateView viewFor(BriefingDraft draft) {
        BriefingFormRequirements requirements = BriefingFormPolicy.requirementsFor(draft.serviceType())
                .orElseThrow(BriefingException::formNotAvailable);
        return new StateView(draft, serviceName(draft.serviceType()), requirements,
                attachments.findByBriefingId(draft.id()));
    }

    private BriefingDraft ensureDraft(BriefingPageService.BriefingAccess access) {
        Optional<BriefingDraft> existing = drafts.findByContractingUnitId(access.contractingUnitId());
        if (existing.isPresent()) {
            BriefingDraft draft = existing.orElseThrow();
            if (!draft.contactId().equals(access.contactId())) {
                throw BriefingException.notFound();
            }
            return draft;
        }
        BriefingDraft draft = BriefingDraft.empty(UUID.randomUUID().toString(), access.chargeId(),
                access.contractingUnitId(), access.conversationId(), access.contactId(),
                access.serviceType(), blankToNull(properties.getDefaultArchitectId()),
                access.environmentLabel(), clock.instant());
        try {
            return drafts.create(draft);
        } catch (DuplicateKeyException race) {
            return drafts.findByContractingUnitId(access.contractingUnitId())
                    .filter(found -> found.contactId().equals(access.contactId()))
                    .orElseThrow(BriefingException::notFound);
        }
    }

    private String serviceName(String serviceType) {
        try {
            return catalog.service(serviceType).name();
        } catch (RuntimeException unavailable) {
            return serviceType;
        }
    }

    private static BriefingFormRequirements requirements(String serviceType) {
        return BriefingFormPolicy.requirementsFor(serviceType)
                .orElseThrow(BriefingException::formNotAvailable);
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

    private static boolean matchesKind(BriefingAttachmentKind kind, String contentType) {
        return kind == BriefingAttachmentKind.PHOTO
                ? contentType.startsWith("image/")
                : contentType.startsWith("video/");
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
        return null;
    }

    private static String extensionFor(String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "video/quicktime" -> ".mov";
            case "video/webm" -> ".webm";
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
                               BigDecimal ceilingMeters, String notes) {
    }

    public record StateView(BriefingDraft draft, String serviceName,
                            BriefingFormRequirements requirements, List<BriefingAttachment> attachments) {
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
    }
}
