package br.com.urbana.connect.domain.briefing.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Customer-authored briefing for one contracting unit. T04 creates and edits
 * the draft; T05 adds the explicit submission and the human review decision;
 * T06 lets the customer correct only the fields the architect explicitly
 * released. The official-form answers are stored per question id and reviewed
 * item by item. Only a DRAFT is fully editable. While the unit is
 * AWAITING_REVIEW or already approved, the content and its files stay locked.
 */
public record BriefingDraft(
        String id,
        String chargeId,
        String contractingUnitId,
        String conversationId,
        String contactId,
        String serviceType,
        String formVersion,
        String architectId,
        String environmentName,
        BigDecimal widthMeters,
        BigDecimal lengthMeters,
        BigDecimal ceilingMeters,
        String notes,
        Map<String, List<String>> answers,
        String status,
        Instant submittedAt,
        Instant reviewedAt,
        String reviewedBy,
        List<String> missingItems,
        List<String> correctionFields,
        List<String> correctionQuestionIds,
        long revision,
        Instant createdAt,
        Instant updatedAt,
        long version,
        PhotoPublication photoPublication) {

    public BriefingDraft(String id, String chargeId, String contractingUnitId, String conversationId,
                         String contactId, String serviceType, String formVersion, String architectId,
                         String environmentName, BigDecimal widthMeters, BigDecimal lengthMeters,
                         BigDecimal ceilingMeters, String notes, Map<String, List<String>> answers,
                         String status, Instant submittedAt, Instant reviewedAt, String reviewedBy,
                         List<String> missingItems, List<String> correctionFields,
                         List<String> correctionQuestionIds, long revision, Instant createdAt,
                         Instant updatedAt, long version) {
        this(id, chargeId, contractingUnitId, conversationId, contactId, serviceType, formVersion,
                architectId, environmentName, widthMeters, lengthMeters, ceilingMeters, notes, answers,
                status, submittedAt, reviewedAt, reviewedBy, missingItems, correctionFields,
                correctionQuestionIds, revision, createdAt, updatedAt, version, null);
    }

    public static final String DRAFT = "DRAFT";
    public static final String AWAITING_REVIEW = "AWAITING_REVIEW";
    public static final String APPROVED = "APPROVED";
    public static final String CHANGES_REQUESTED = "CHANGES_REQUESTED";

    private static final Set<String> STATUSES = Set.of(DRAFT, AWAITING_REVIEW, APPROVED, CHANGES_REQUESTED);

    /** Compatibility constructor for drafts created before official answers. */
    public BriefingDraft(String id, String chargeId, String contractingUnitId, String conversationId,
                         String contactId, String serviceType, String architectId,
                         String environmentName, BigDecimal widthMeters, BigDecimal lengthMeters,
                         BigDecimal ceilingMeters, String notes, String status, Instant submittedAt,
                         Instant reviewedAt, String reviewedBy, List<String> missingItems,
                         List<String> correctionFields, long revision, Instant createdAt,
                         Instant updatedAt, long version) {
        this(id, chargeId, contractingUnitId, conversationId, contactId, serviceType, null,
                architectId, environmentName, widthMeters, lengthMeters, ceilingMeters, notes,
                Map.of(), status, submittedAt, reviewedAt, reviewedBy, missingItems,
                correctionFields, List.of(), revision, createdAt, updatedAt, version);
    }

    public BriefingDraft {
        id = require(id, "id");
        chargeId = require(chargeId, "chargeId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        serviceType = require(serviceType, "serviceType");
        formVersion = blankToNull(formVersion);
        status = require(status, "status");
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("unsupported briefing status");
        }
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        missingItems = missingItems == null ? List.of() : List.copyOf(missingItems);
        correctionFields = normalizeCorrectionFields(correctionFields);
        correctionQuestionIds = normalizeQuestionIds(correctionQuestionIds);
        answers = normalizeAnswers(answers);
        if (version < 0 || revision < 0) {
            throw new IllegalArgumentException("version and revision must be non-negative");
        }
        switch (status) {
            case DRAFT -> {
                if (reviewedAt != null || reviewedBy != null || !missingItems.isEmpty()
                        || !correctionFields.isEmpty() || !correctionQuestionIds.isEmpty()) {
                    throw new IllegalArgumentException("a draft cannot carry a review decision");
                }
            }
            case AWAITING_REVIEW -> {
                if (submittedAt == null || reviewedAt != null || reviewedBy != null
                        || !missingItems.isEmpty() || !correctionFields.isEmpty()
                        || !correctionQuestionIds.isEmpty()) {
                    throw new IllegalArgumentException("an awaiting-review briefing must have a submission");
                }
            }
            case APPROVED -> {
                if (submittedAt == null || reviewedAt == null || blank(reviewedBy)
                        || !missingItems.isEmpty() || !correctionFields.isEmpty()
                        || !correctionQuestionIds.isEmpty()) {
                    throw new IllegalArgumentException("an approved briefing must have a human approval");
                }
            }
            case CHANGES_REQUESTED -> {
                if (submittedAt == null || reviewedAt == null || blank(reviewedBy)
                        || missingItems.isEmpty()) {
                    throw new IllegalArgumentException("changes requested require listed missing items");
                }
            }
            default -> throw new IllegalArgumentException("unsupported briefing status");
        }
    }

    public static BriefingDraft empty(String id, String chargeId, String contractingUnitId,
                                      String conversationId, String contactId, String serviceType,
                                      String formVersion, String architectId, String environmentName,
                                      Instant now) {
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId,
                serviceType, formVersion, blankToNull(architectId), blankToNull(environmentName),
                null, null, null, null, Map.of(), DRAFT, null, null, null, List.of(), List.of(),
                List.of(), 0, now, now, 0);
    }

    public BriefingDraft withContent(String environmentName, BigDecimal widthMeters,
                                     BigDecimal lengthMeters, BigDecimal ceilingMeters,
                                     String notes, Map<String, List<String>> answers, Instant now) {
        if (!isEditable()) {
            throw new IllegalStateException("only a draft can be edited");
        }
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                formVersion, architectId, blankToNull(environmentName), widthMeters, lengthMeters,
                ceilingMeters, blankToNull(notes), answers, status, submittedAt, reviewedAt, reviewedBy,
                missingItems, correctionFields, correctionQuestionIds, revision, createdAt, now,
                version + 1, photoPublication);
    }

    /** One deliberate customer submission from a draft. */
    public BriefingDraft submitted(Instant now) {
        if (!isEditable()) {
            throw new IllegalStateException("only a draft can be submitted");
        }
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                formVersion, architectId, environmentName, widthMeters, lengthMeters, ceilingMeters,
                notes, answers, AWAITING_REVIEW, now, null, null, List.of(), List.of(), List.of(),
                revision + 1, createdAt, now, version + 1, photoPublication);
    }

    /**
     * Customer correction after a CHANGES_REQUESTED decision. Only the
     * explicitly released content fields or official answers may differ from
     * the reviewed draft; every other value is carried over unchanged.
     */
    public BriefingDraft corrected(String environmentName, BigDecimal widthMeters,
                                   BigDecimal lengthMeters, BigDecimal ceilingMeters,
                                   String notes, Map<String, List<String>> answers, Instant now) {
        if (!isChangesRequested()) {
            throw new IllegalStateException("only a changes-requested briefing can be corrected");
        }
        String correctedEnvironment = blankToNull(environmentName);
        String correctedNotes = blankToNull(notes);
        if (!Objects.equals(this.environmentName, correctedEnvironment)
                && !allows(BriefingCorrectionField.ENVIRONMENT_NAME)) {
            throw new IllegalArgumentException("environmentName was not requested");
        }
        if ((!sameMeasurement(this.widthMeters, widthMeters)
                || !sameMeasurement(this.lengthMeters, lengthMeters)
                || !sameMeasurement(this.ceilingMeters, ceilingMeters))
                && !allows(BriefingCorrectionField.MEASUREMENTS)) {
            throw new IllegalArgumentException("measurements were not requested");
        }
        if (!Objects.equals(this.notes, correctedNotes) && !allows(BriefingCorrectionField.NOTES)) {
            throw new IllegalArgumentException("notes were not requested");
        }
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                formVersion, architectId, correctedEnvironment, widthMeters, lengthMeters, ceilingMeters,
                correctedNotes, answers, status, submittedAt, reviewedAt, reviewedBy, missingItems,
                correctionFields, correctionQuestionIds, revision, createdAt, now, version + 1, photoPublication);
    }

    /** Explicit customer resubmission after correcting the requested items. */
    public BriefingDraft resubmitted(Instant now) {
        if (!isChangesRequested()) {
            throw new IllegalStateException("only a changes-requested briefing can be resubmitted");
        }
        if (correctionFields.isEmpty() && correctionQuestionIds.isEmpty()) {
            throw new IllegalStateException("a correction without released fields cannot be resubmitted");
        }
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                formVersion, architectId, environmentName, widthMeters, lengthMeters, ceilingMeters,
                notes, answers, AWAITING_REVIEW, now, null, null, List.of(), List.of(), List.of(),
                revision + 1, createdAt, now, version + 1, photoPublication);
    }

    public BriefingDraft reviewed(String decision, String reviewerId, List<String> missing,
                                  List<String> releasedFields, List<String> releasedQuestionIds,
                                  Instant now) {
        if (!isAwaitingReview()) {
            throw new IllegalStateException("only an awaiting-review briefing can be decided");
        }
        if (!APPROVED.equals(decision) && !CHANGES_REQUESTED.equals(decision)) {
            throw new IllegalArgumentException("unsupported review decision");
        }
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                formVersion, architectId, environmentName, widthMeters, lengthMeters, ceilingMeters,
                notes, answers, decision, submittedAt, now, require(reviewerId, "reviewerId"), missing,
                releasedFields, releasedQuestionIds, revision, createdAt, now, version + 1, photoPublication);
    }

    public boolean isEditable() {
        return DRAFT.equals(status);
    }

    public boolean isAwaitingReview() {
        return AWAITING_REVIEW.equals(status);
    }

    public boolean isApproved() {
        return APPROVED.equals(status);
    }

    public boolean isChangesRequested() {
        return CHANGES_REQUESTED.equals(status);
    }

    public boolean isCorrectionAvailable() {
        return isChangesRequested() && (!correctionFields.isEmpty() || !correctionQuestionIds.isEmpty());
    }

    public boolean allows(BriefingCorrectionField field) {
        return isCorrectionAvailable() && field != null
                && correctionFields.contains(field.name());
    }

    /** Item-level release for one official-form question. */
    public boolean allowsQuestion(String questionId) {
        return isCorrectionAvailable() && questionId != null
                && correctionQuestionIds.contains(questionId.trim());
    }

    public boolean isReadyForScheduling() {
        return isApproved();
    }

    private static List<String> normalizeCorrectionFields(List<String> fields) {
        if (fields == null || fields.isEmpty()) {
            return List.of();
        }
        List<String> normalized = fields.stream()
                .map(BriefingCorrectionField::parse)
                .map(field -> field.orElseThrow(
                        () -> new IllegalArgumentException("unsupported correction field")))
                .map(Enum::name)
                .distinct()
                .toList();
        return List.copyOf(normalized);
    }

    private static List<String> normalizeQuestionIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> normalized = ids.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .distinct()
                .toList();
        if (normalized.size() > 100) {
            throw new IllegalArgumentException("too many correction questions");
        }
        return List.copyOf(normalized);
    }

    private static Map<String, List<String>> normalizeAnswers(Map<String, List<String>> answers) {
        if (answers == null || answers.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> normalized = new LinkedHashMap<>();
        answers.forEach((questionId, values) -> {
            if (questionId == null || questionId.isBlank() || values == null || values.isEmpty()) {
                return;
            }
            normalized.put(questionId.trim(), List.copyOf(values.stream()
                    .filter(value -> value != null && !value.isBlank())
                    .map(String::trim)
                    .toList()));
        });
        normalized.values().removeIf(List::isEmpty);
        return Map.copyOf(normalized);
    }

    /** Measurements are numeric values, so equality must ignore the BigDecimal scale. */
    private static boolean sameMeasurement(BigDecimal left, BigDecimal right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.compareTo(right) == 0;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
