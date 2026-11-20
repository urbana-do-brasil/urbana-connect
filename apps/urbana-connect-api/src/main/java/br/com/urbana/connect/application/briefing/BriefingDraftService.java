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
import org.springframework.dao.DuplicateKeyException;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Customer draft and private attachment use cases. No submit/review transition
 * exists yet; T05 owns that next step and notification.
 */
public final class BriefingDraftService {
    private static final int MAX_ENVIRONMENT_LENGTH = 120;
    private static final int MAX_NOTES_LENGTH = 2000;
    private static final BigDecimal MAX_MEASUREMENT = new BigDecimal("100");

    private final BriefingDraftGateway drafts;
    private final BriefingAttachmentGateway attachments;
    private final BriefingFileStorage storage;
    private final CommercialPolicyService catalog;
    private final BriefingProperties properties;
    private final Clock clock;

    public BriefingDraftService(BriefingDraftGateway drafts, BriefingAttachmentGateway attachments,
                                BriefingFileStorage storage, CommercialPolicyService catalog,
                                BriefingProperties properties, Clock clock) {
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public StateView state(BriefingPageService.BriefingAccess access) {
        return viewFor(ensureDraft(access));
    }

    public StateView save(BriefingPageService.BriefingAccess access, DraftContent content) {
        Objects.requireNonNull(content, "content");
        BriefingDraft draft = ensureDraft(access);
        Instant now = clock.instant();
        BriefingDraft updated = draft.withContent(cleanText(content.environmentName(),
                        MAX_ENVIRONMENT_LENGTH, "environmentName"),
                measurement(content.widthMeters(), "widthMeters"),
                measurement(content.lengthMeters(), "lengthMeters"),
                measurement(content.ceilingMeters(), "ceilingMeters"),
                cleanText(content.notes(), MAX_NOTES_LENGTH, "notes"), now);
        return viewFor(drafts.save(updated));
    }

    public BriefingAttachment upload(BriefingPageService.BriefingAccess access, BriefingAttachmentKind kind, byte[] bytes) {
        Objects.requireNonNull(kind, "kind");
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
        BriefingDraft draft = ensureDraft(access);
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
            return drafts.save(draft);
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

    public record StoredFile(byte[] bytes, String contentType) {
        public StoredFile {
            Objects.requireNonNull(bytes, "bytes");
            Objects.requireNonNull(contentType, "contentType");
        }
    }
}
