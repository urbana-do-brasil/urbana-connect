package br.com.urbana.connect.domain.briefing.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Customer-authored briefing for one contracting unit. T04 creates and edits
 * the draft; T05 adds the explicit submission and the human review decision.
 * Only a DRAFT is editable. While the unit is AWAITING_REVIEW or already
 * reviewed, the content and its files stay locked for the customer.
 */
public record BriefingDraft(
        String id,
        String chargeId,
        String contractingUnitId,
        String conversationId,
        String contactId,
        String serviceType,
        String architectId,
        String environmentName,
        BigDecimal widthMeters,
        BigDecimal lengthMeters,
        BigDecimal ceilingMeters,
        String notes,
        String status,
        Instant submittedAt,
        Instant reviewedAt,
        String reviewedBy,
        List<String> missingItems,
        long revision,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    public static final String DRAFT = "DRAFT";
    public static final String AWAITING_REVIEW = "AWAITING_REVIEW";
    public static final String APPROVED = "APPROVED";
    public static final String CHANGES_REQUESTED = "CHANGES_REQUESTED";

    private static final Set<String> STATUSES = Set.of(DRAFT, AWAITING_REVIEW, APPROVED, CHANGES_REQUESTED);

    public BriefingDraft {
        id = require(id, "id");
        chargeId = require(chargeId, "chargeId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        serviceType = require(serviceType, "serviceType");
        status = require(status, "status");
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("unsupported briefing status");
        }
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        missingItems = missingItems == null ? List.of() : List.copyOf(missingItems);
        if (version < 0 || revision < 0) {
            throw new IllegalArgumentException("version and revision must be non-negative");
        }
        switch (status) {
            case DRAFT -> {
                if (reviewedAt != null || reviewedBy != null || !missingItems.isEmpty()) {
                    throw new IllegalArgumentException("a draft cannot carry a review decision");
                }
            }
            case AWAITING_REVIEW -> {
                if (submittedAt == null || reviewedAt != null || reviewedBy != null
                        || !missingItems.isEmpty()) {
                    throw new IllegalArgumentException("an awaiting-review briefing must have a submission");
                }
            }
            case APPROVED -> {
                if (submittedAt == null || reviewedAt == null || blank(reviewedBy)
                        || !missingItems.isEmpty()) {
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
                                      String architectId, String environmentName, Instant now) {
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                blankToNull(architectId), blankToNull(environmentName), null, null, null, null,
                DRAFT, null, null, null, List.of(), 0, now, now, 0);
    }

    public BriefingDraft withContent(String environmentName, BigDecimal widthMeters,
                                     BigDecimal lengthMeters, BigDecimal ceilingMeters,
                                     String notes, Instant now) {
        if (!isEditable()) {
            throw new IllegalStateException("only a draft can be edited");
        }
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                architectId, blankToNull(environmentName), widthMeters, lengthMeters, ceilingMeters,
                blankToNull(notes), status, submittedAt, reviewedAt, reviewedBy, missingItems, revision,
                createdAt, now, version + 1);
    }

    /** One deliberate customer submission; T05 does not support resubmission. */
    public BriefingDraft submitted(Instant now) {
        if (!isEditable()) {
            throw new IllegalStateException("only a draft can be submitted");
        }
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                architectId, environmentName, widthMeters, lengthMeters, ceilingMeters, notes,
                AWAITING_REVIEW, now, null, null, List.of(), revision + 1, createdAt, now, version + 1);
    }

    public BriefingDraft reviewed(String decision, String reviewerId, List<String> missing,
                                  Instant now) {
        if (!isAwaitingReview()) {
            throw new IllegalStateException("only an awaiting-review briefing can be decided");
        }
        if (!APPROVED.equals(decision) && !CHANGES_REQUESTED.equals(decision)) {
            throw new IllegalArgumentException("unsupported review decision");
        }
        return new BriefingDraft(id, chargeId, contractingUnitId, conversationId, contactId, serviceType,
                architectId, environmentName, widthMeters, lengthMeters, ceilingMeters, notes,
                decision, submittedAt, now, require(reviewerId, "reviewerId"), missing, revision,
                createdAt, now, version + 1);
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

    public boolean isReadyForScheduling() {
        return isApproved();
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
