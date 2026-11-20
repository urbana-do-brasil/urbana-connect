package br.com.urbana.connect.domain.payment.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * One unit inside a joint charge. Scope, amount and the exact acceptance
 * snapshot stay bound to the unit even when the parent charge is revised.
 */
public record JointChargeItem(
        String itemId,
        String contractingUnitId,
        String conversationId,
        String serviceType,
        String serviceName,
        String environmentLabel,
        String environmentSourceMessageId,
        String termsPresentationId,
        String termsResource,
        String termsVersion,
        String acceptanceMessageId,
        String acceptanceEventId,
        String acceptanceTextExact,
        Instant acceptedAt,
        BigDecimal amount,
        String briefingTokenHash,
        JointChargeItemStatus status,
        boolean requiresHumanReview,
        String reviewReason,
        Instant releasedAt) {

    public JointChargeItem {
        itemId = require(itemId, "itemId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        conversationId = require(conversationId, "conversationId");
        serviceType = require(serviceType, "serviceType");
        serviceName = require(serviceName, "serviceName");
        environmentLabel = require(environmentLabel, "environmentLabel");
        environmentSourceMessageId = require(environmentSourceMessageId, "environmentSourceMessageId");
        termsPresentationId = require(termsPresentationId, "termsPresentationId");
        termsResource = require(termsResource, "termsResource");
        termsVersion = require(termsVersion, "termsVersion");
        acceptanceMessageId = require(acceptanceMessageId, "acceptanceMessageId");
        acceptanceEventId = require(acceptanceEventId, "acceptanceEventId");
        acceptanceTextExact = require(acceptanceTextExact, "acceptanceTextExact");
        acceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt");
        amount = Objects.requireNonNull(amount, "amount");
        briefingTokenHash = require(briefingTokenHash, "briefingTokenHash");
        status = Objects.requireNonNull(status, "status");
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (status == JointChargeItemStatus.RELEASED && releasedAt == null) {
            throw new IllegalArgumentException("released item must carry releasedAt");
        }
        if (status != JointChargeItemStatus.RELEASED && releasedAt != null) {
            throw new IllegalArgumentException("only a released item carries releasedAt");
        }
    }

    public static JointChargeItem pending(JointChargeItemDraft draft, String briefingTokenHash) {
        Objects.requireNonNull(draft, "draft");
        return new JointChargeItem(draft.contractingUnitId(), draft.contractingUnitId(),
                draft.conversationId(), draft.serviceType(), draft.serviceName(),
                draft.environmentLabel(), draft.environmentSourceMessageId(),
                draft.termsPresentationId(), draft.termsResource(), draft.termsVersion(),
                draft.acceptanceMessageId(), draft.acceptanceEventId(),
                draft.acceptanceTextExact(), draft.acceptedAt(), draft.amount(),
                briefingTokenHash, JointChargeItemStatus.PENDING_CREATION, false, null, null);
    }

    public JointChargeItem awaitPayment() {
        if (status != JointChargeItemStatus.PENDING_CREATION) {
            return this;
        }
        return copy(JointChargeItemStatus.AWAITING_PAYMENT, requiresHumanReview, reviewReason,
                releasedAt);
    }

    public JointChargeItem release(Instant now) {
        if (status == JointChargeItemStatus.RELEASED) {
            return this;
        }
        if (status != JointChargeItemStatus.AWAITING_PAYMENT) {
            throw new IllegalStateException("only an awaiting unit can be released");
        }
        return copy(JointChargeItemStatus.RELEASED, false, null, Objects.requireNonNull(now, "now"));
    }

    public JointChargeItem supersede() {
        if (status == JointChargeItemStatus.RELEASED) {
            throw new IllegalStateException("a released unit cannot be superseded");
        }
        return copy(JointChargeItemStatus.SUPERSEDED, requiresHumanReview, reviewReason, null);
    }

    public JointChargeItem review(String reason) {
        if (status == JointChargeItemStatus.RELEASED) {
            return this;
        }
        return copy(JointChargeItemStatus.REVIEW_REQUIRED, true, requireReason(reason), releasedAt);
    }

    public JointChargeItem markPaymentOnBlockedCharge(String reason) {
        return copy(status, true, requireReason(reason), releasedAt);
    }

    public boolean released() {
        return status == JointChargeItemStatus.RELEASED;
    }

    JointChargeItem rotateBriefingToken(String nextBriefingTokenHash) {
        if (!released()) {
            throw new IllegalStateException("only a released unit can rotate its briefing locator");
        }
        return new JointChargeItem(itemId, contractingUnitId, conversationId, serviceType, serviceName,
                environmentLabel, environmentSourceMessageId, termsPresentationId, termsResource,
                termsVersion, acceptanceMessageId, acceptanceEventId, acceptanceTextExact,
                acceptedAt, amount, require(nextBriefingTokenHash, "briefingTokenHash"), status,
                requiresHumanReview, reviewReason, releasedAt);
    }

    private JointChargeItem copy(JointChargeItemStatus nextStatus,
                                 boolean nextRequiresHumanReview,
                                 String nextReviewReason,
                                 Instant nextReleasedAt) {
        return new JointChargeItem(itemId, contractingUnitId, conversationId, serviceType, serviceName,
                environmentLabel, environmentSourceMessageId, termsPresentationId, termsResource,
                termsVersion, acceptanceMessageId, acceptanceEventId, acceptanceTextExact,
                acceptedAt, amount, briefingTokenHash, nextStatus, nextRequiresHumanReview,
                nextReviewReason, nextReleasedAt);
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reviewReason must not be blank");
        }
        return reason;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
