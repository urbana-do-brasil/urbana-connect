package br.com.urbana.connect.domain.payment.model;

import br.com.urbana.connect.domain.reception.model.FacadeBudget;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One provider charge that discloses several contracting units, each with its
 * own scope, amount, acceptance snapshot and briefing release state. The
 * aggregate is deliberately separate from the single-unit {@link PaymentCharge}
 * so the first MVP slice keeps its original behavior.
 */
public record JointCharge(
        String id,
        String provider,
        String providerChargeId,
        String contactId,
        String conversationId,
        List<JointChargeItem> items,
        BigDecimal expectedAmount,
        String billingType,
        JointChargeStatus status,
        boolean current,
        String externalReference,
        String idempotencyKey,
        String invoiceUrl,
        String pixPayload,
        String pixEncodedImage,
        Instant pixExpiresAt,
        String providerStatus,
        BigDecimal paidAmount,
        Instant paidAt,
        boolean requiresHumanReview,
        String reviewReason,
        String supersededByChargeId,
        Instant createdAt,
        Instant updatedAt,
        Instant releasedAt,
        long version) {

    private static final String PROVIDER = "ASAAS";
    private static final int PROVIDER_DESCRIPTION_LIMIT = 500;

    public JointCharge {
        id = require(id, "id");
        provider = require(provider, "provider");
        contactId = require(contactId, "contactId");
        conversationId = require(conversationId, "conversationId");
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (items.isEmpty()) {
            throw new IllegalArgumentException("a joint charge must contain at least one unit");
        }
        long distinctUnits = items.stream().map(JointChargeItem::contractingUnitId).distinct().count();
        if (distinctUnits != items.size()) {
            throw new IllegalArgumentException("a contracting unit can appear only once in a joint charge");
        }
        expectedAmount = Objects.requireNonNull(expectedAmount, "expectedAmount");
        if (expectedAmount.signum() <= 0) {
            throw new IllegalArgumentException("expectedAmount must be positive");
        }
        if (totalOf(items).compareTo(expectedAmount) != 0) {
            throw new IllegalArgumentException("expectedAmount must equal the sum of the disclosed items");
        }
        billingType = require(billingType, "billingType");
        status = Objects.requireNonNull(status, "status");
        externalReference = require(externalReference, "externalReference");
        idempotencyKey = require(idempotencyKey, "idempotencyKey");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        if (version < 0) {
            throw new IllegalArgumentException("version must be non-negative");
        }
        if (status == JointChargeStatus.RELEASED && releasedAt == null) {
            throw new IllegalArgumentException("released charge must carry releasedAt");
        }
        if (paidAmount != null && paidAmount.signum() <= 0) {
            throw new IllegalArgumentException("paidAmount must be positive");
        }
        if ((paidAmount == null) != (paidAt == null)) {
            throw new IllegalArgumentException("paidAmount and paidAt must be provided together");
        }
    }

    public static JointCharge pendingCreation(String id, String contactId, String conversationId,
                                              List<JointChargeItemDraft> drafts,
                                              Map<String, String> briefingTokenHashes,
                                              String idempotencyKey, Instant now) {
        return pendingCreation(id, contactId, conversationId, drafts, briefingTokenHashes,
                idempotencyKey, PaymentMethod.PIX, now);
    }

    public static JointCharge pendingCreation(String id, String contactId, String conversationId,
                                              List<JointChargeItemDraft> drafts,
                                              Map<String, String> briefingTokenHashes,
                                              String idempotencyKey, PaymentMethod method, Instant now) {
        return pendingCreation(id, contactId, conversationId, drafts, briefingTokenHashes,
                idempotencyKey, method, false, now);
    }

    public static JointCharge pendingCreation(String id, String contactId, String conversationId,
                                              List<JointChargeItemDraft> drafts,
                                              Map<String, String> briefingTokenHashes,
                                              String idempotencyKey, PaymentMethod method, boolean current, Instant now) {
        Objects.requireNonNull(drafts, "drafts");
        Objects.requireNonNull(briefingTokenHashes, "briefingTokenHashes");
        if (drafts.isEmpty()) {
            throw new IllegalArgumentException("a joint charge must contain at least one unit");
        }
        List<JointChargeItem> items = drafts.stream()
                .map(draft -> JointChargeItem.pending(draft,
                        briefingTokenHashes.get(draft.contractingUnitId())))
                .toList();
        BigDecimal total = totalOf(items);
        return new JointCharge(id, PROVIDER, null, contactId, conversationId, items, total,
                method.providerBillingType(),
                JointChargeStatus.PENDING_CREATION, current, id, idempotencyKey, null, null, null,
                null, "PENDING", null, null, false, null, null, now, now, null, 0);
    }

    public JointCharge activate(AsaasPixCharge providerCharge, Instant now) {
        return withProviderDetails(providerCharge, JointChargeStatus.AWAITING_PAYMENT, now);
    }

    public JointCharge activate(AsaasHostedCheckout checkout, Instant now) {
        return withProviderDetails(checkout, JointChargeStatus.AWAITING_PAYMENT, now);
    }

    public JointCharge stageActivation(AsaasPixCharge providerCharge, Instant now) {
        return withProviderDetails(providerCharge, JointChargeStatus.PENDING_CREATION, now);
    }

    public JointCharge stageActivation(AsaasHostedCheckout checkout, Instant now) {
        return withProviderDetails(checkout, JointChargeStatus.PENDING_CREATION, now);
    }

    private JointCharge withProviderDetails(AsaasPixCharge providerCharge, JointChargeStatus next, Instant now) {
        return withProviderDetails(providerCharge.providerChargeId(), providerCharge.invoiceUrl(),
                providerCharge.pixPayload(), providerCharge.pixEncodedImage(), providerCharge.pixExpiresAt(),
                providerCharge.providerStatus(), next, now);
    }

    private JointCharge withProviderDetails(AsaasHostedCheckout checkout, JointChargeStatus next, Instant now) {
        return withProviderDetails(checkout.checkoutId(), checkout.checkoutUrl(), null, null, null,
                checkout.providerStatus(), next, now);
    }

    public JointCharge publishActivation(Instant now) {
        return withProviderDetails(providerChargeId, invoiceUrl, pixPayload, pixEncodedImage, pixExpiresAt,
                providerStatus, JointChargeStatus.AWAITING_PAYMENT, now);
    }

    private JointCharge withProviderDetails(String chargeId, String url, String payload, String encodedImage,
                                            Instant expiresAt, String nextProviderStatus, JointChargeStatus next,
                                            Instant now) {
        if (status != JointChargeStatus.PENDING_CREATION) {
            throw new IllegalStateException("only a pending joint charge can be activated");
        }
        List<JointChargeItem> nextItems = next == JointChargeStatus.AWAITING_PAYMENT
                ? items.stream().map(JointChargeItem::awaitPayment).toList() : items;
        return new JointCharge(id, provider, require(chargeId, "providerChargeId"), contactId,
                conversationId, nextItems, expectedAmount, billingType, next, current,
                externalReference, idempotencyKey, url, payload, encodedImage, expiresAt,
                nextProviderStatus, paidAmount, paidAt,
                requiresHumanReview, reviewReason, supersededByChargeId, createdAt, now, releasedAt,
                version + 1);
    }

    public JointCharge makeCurrent(Instant now) {
        if (status != JointChargeStatus.AWAITING_PAYMENT || current) {
            throw new IllegalStateException("only an awaiting replacement charge can become current");
        }
        return copy(status, true, providerStatus, paidAmount, paidAt, requiresHumanReview,
                reviewReason, supersededByChargeId, now, releasedAt, items);
    }

    public JointCharge failCreation(String reason, Instant now) {
        if (status != JointChargeStatus.PENDING_CREATION) {
            return this;
        }
        return copy(JointChargeStatus.CREATION_FAILED, false, providerStatus, paidAmount, paidAt, true,
                require(reason, "reviewReason"), supersededByChargeId, now, releasedAt,
                items.stream().map(item -> item.review(reason)).toList());
    }

    public JointCharge abandon(String reason, Instant now) {
        if (status != JointChargeStatus.PENDING_CREATION
                && status != JointChargeStatus.AWAITING_PAYMENT) {
            return this;
        }
        return copy(JointChargeStatus.CREATION_FAILED, false, providerStatus, paidAmount, paidAt, true,
                require(reason, "reviewReason"), supersededByChargeId, now, releasedAt,
                items.stream().map(item -> item.review(reason)).toList());
    }

    public JointCharge supersede(String nextChargeId, Instant now) {
        if (status == JointChargeStatus.RELEASED) {
            throw new IllegalStateException("a released charge cannot be superseded");
        }
        require(nextChargeId, "nextChargeId");
        return copy(JointChargeStatus.SUPERSEDED, false, providerStatus, paidAmount, paidAt,
                false, null, nextChargeId, now, releasedAt,
                items.stream().map(JointChargeItem::supersede).toList());
    }

    /** Records provider identity and blocks an activation that was not persisted from pending. */
    public JointCharge reviewUnpersistedActivation(String reason, Instant now) {
        if (status != JointChargeStatus.PENDING_CREATION || providerChargeId == null) {
            throw new IllegalStateException("an unpersisted activation requires a provider charge");
        }
        String checkedReason = require(reason, "reviewReason");
        return new JointCharge(id, provider, providerChargeId, contactId, conversationId,
                items.stream().map(item -> item.review(checkedReason)).toList(), expectedAmount, billingType,
                JointChargeStatus.REVIEW_REQUIRED, current, externalReference, idempotencyKey, invoiceUrl,
                pixPayload, pixEncodedImage, pixExpiresAt, providerStatus, paidAmount, paidAt,
                true, checkedReason, supersededByChargeId, createdAt, now, releasedAt, version);
    }

    public JointCharge blockForReview(String reason, Instant now) {
        if (status == JointChargeStatus.RELEASED) {
            return this;
        }
        String checkedReason = require(reason, "reviewReason");
        return copy(JointChargeStatus.REVIEW_REQUIRED, current, providerStatus, paidAmount, paidAt,
                true, checkedReason, supersededByChargeId, now, releasedAt,
                items.stream().map(item -> item.review(checkedReason)).toList());
    }

    public JointCharge markReview(String reason, String nextProviderStatus, Instant now) {
        if (status == JointChargeStatus.RELEASED) {
            return this;
        }
        String checkedReason = require(reason, "reviewReason");
        return copy(JointChargeStatus.REVIEW_REQUIRED, current, nextProviderStatus, paidAmount,
                paidAt, true, checkedReason, supersededByChargeId, now, releasedAt,
                items.stream().map(item -> item.review(checkedReason)).toList());
    }

    public JointCharge markPaidOnSuperseded(BigDecimal paidAmount, String nextProviderStatus,
                                            Instant now) {
        if (status != JointChargeStatus.SUPERSEDED
                && status != JointChargeStatus.PAID_ON_SUPERSEDED) {
            throw new IllegalStateException("only a superseded charge can record a late payment");
        }
        if (paidAmount == null || paidAmount.signum() <= 0) {
            throw new IllegalArgumentException("paidAmount must be positive");
        }
        String reason = "PAYMENT_ON_SUPERSEDED_CHARGE";
        return copy(JointChargeStatus.PAID_ON_SUPERSEDED, false, nextProviderStatus, paidAmount,
                Objects.requireNonNull(now, "now"), true, reason, supersededByChargeId, now,
                releasedAt, items.stream().map(item -> item.markPaymentOnBlockedCharge(reason)).toList());
    }

    public JointCharge recordPaymentUnderReview(BigDecimal amount, String nextProviderStatus, Instant now) {
        if (status != JointChargeStatus.REVIEW_REQUIRED) {
            throw new IllegalStateException("only a blocked charge can record a payment under review");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("paidAmount must be positive");
        }
        return copy(status, current, nextProviderStatus, amount, paidAt == null ? now : paidAt,
                true, reviewReason, supersededByChargeId, now, releasedAt, items);
    }

    public JointCharge recordProviderStatus(String nextProviderStatus, Instant now) {
        if (status != JointChargeStatus.AWAITING_PAYMENT) {
            return this;
        }
        return copy(status, current, nextProviderStatus, paidAmount, paidAt, requiresHumanReview,
                reviewReason, supersededByChargeId, now, releasedAt, items);
    }

    public JointCharge release(Instant now) {
        if (status != JointChargeStatus.AWAITING_PAYMENT || !current) {
            throw new IllegalStateException("only the current awaiting charge can be released");
        }
        Instant releasedAt = Objects.requireNonNull(now, "now");
        return copy(JointChargeStatus.RELEASED, current, providerStatus, paidAmount, paidAt, false,
                null, supersededByChargeId, now, releasedAt,
                items.stream().map(item -> item.release(now)).toList());
    }

    public Optional<JointChargeItem> itemByContractingUnitId(String contractingUnitId) {
        if (contractingUnitId == null || contractingUnitId.isBlank()) {
            return Optional.empty();
        }
        return items.stream()
                .filter(item -> contractingUnitId.equals(item.contractingUnitId()))
                .findFirst();
    }

    /** Rotates only the requested unit's locator; every other item is preserved. */
    public JointCharge rotateBriefingToken(String contractingUnitId, String nextBriefingTokenHash,
                                           Instant now) {
        JointChargeItem target = itemByContractingUnitId(contractingUnitId)
                .orElseThrow(() -> new IllegalArgumentException("contracting unit is not part of the charge"));
        if (!target.released()) {
            throw new IllegalStateException("only a released unit can rotate its briefing locator");
        }
        List<JointChargeItem> rotated = items.stream()
                .map(item -> item.contractingUnitId().equals(contractingUnitId)
                        ? item.rotateBriefingToken(nextBriefingTokenHash) : item)
                .toList();
        return copy(status, current, providerStatus, paidAmount, paidAt, requiresHumanReview,
                reviewReason, supersededByChargeId, now, releasedAt, rotated);
    }

    public Optional<JointChargeItem> itemByBriefingTokenHash(String briefingTokenHash) {
        if (briefingTokenHash == null || briefingTokenHash.isBlank()) {
            return Optional.empty();
        }
        return items.stream()
                .filter(item -> briefingTokenHash.equals(item.briefingTokenHash()))
                .findFirst();
    }

    /**
     * True when the proposed units, amounts and acceptance evidence are exactly
     * the ones already represented by this charge.
     */
    public boolean sameItems(List<JointChargeItemDraft> drafts) {
        if (drafts == null || drafts.size() != items.size()) {
            return false;
        }
        Map<String, JointChargeItem> byUnit = new LinkedHashMap<>();
        items.forEach(item -> byUnit.put(item.contractingUnitId(), item));
        for (JointChargeItemDraft draft : drafts) {
            JointChargeItem current = byUnit.get(draft.contractingUnitId());
            if (current == null
                    || !current.serviceType().equals(draft.serviceType())
                    || !current.environmentLabel().equals(draft.environmentLabel())
                    || current.amount().compareTo(draft.amount()) != 0
                    || !current.termsPresentationId().equals(draft.termsPresentationId())
                    || !current.termsResource().equals(draft.termsResource())
                    || !current.acceptanceEventId().equals(draft.acceptanceEventId())
                    || !current.acceptedAt().equals(draft.acceptedAt())) {
                return false;
            }
        }
        return true;
    }

    public boolean released() {
        return status == JointChargeStatus.RELEASED;
    }

    public boolean awaitingPayment() {
        return status == JointChargeStatus.AWAITING_PAYMENT && current;
    }

    public boolean uses(PaymentMethod method) {
        return method != null && method.matchesProviderBillingType(billingType);
    }

    /** Human-readable disclosure used by the provider description and audit output. */
    public String itemizedSummary() {
        StringBuilder summary = new StringBuilder();
        int position = 1;
        for (JointChargeItem item : items) {
            if (position > 1) {
                summary.append('\n');
            }
            summary.append(position++).append(". ").append(item.serviceName())
                    .append(" — ").append(item.environmentLabel())
                    .append(" — R$ ").append(formatAmount(item.amount()));
        }
        FacadeBudget.quote(items.stream()
                        .map(item -> new FacadeBudget.Line(
                                item.serviceType(), item.environmentLabel(), item.amount()))
                        .toList())
                .ifPresent(quote -> summary.append('\n').append(quote.disclosure()));
        summary.append("\nTotal: R$ ").append(formatAmount(expectedAmount));
        return summary.toString();
    }

    /** Asaas limits the payment description to 500 characters. */
    public String providerDescription() {
        String summary = itemizedSummary();
        if (summary.length() <= PROVIDER_DESCRIPTION_LIMIT) {
            return summary;
        }
        return summary.substring(0, PROVIDER_DESCRIPTION_LIMIT - 3) + "...";
    }

    public long unitCount() {
        return items.size();
    }

    public boolean matchesAcceptedAmount(BigDecimal providerValue) {
        return providerValue != null && expectedAmount.compareTo(providerValue) == 0;
    }

    private static BigDecimal totalOf(List<JointChargeItem> items) {
        return items.stream()
                .map(JointChargeItem::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private static String formatAmount(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',');
    }

    private JointCharge copy(JointChargeStatus nextStatus, boolean nextCurrent,
                             String nextProviderStatus, BigDecimal nextPaidAmount, Instant nextPaidAt,
                             boolean nextRequiresHumanReview, String nextReviewReason,
                             String nextSupersededByChargeId, Instant now,
                             Instant nextReleasedAt, List<JointChargeItem> nextItems) {
        return new JointCharge(id, provider, providerChargeId, contactId, conversationId,
                nextItems, expectedAmount, billingType, nextStatus, nextCurrent, externalReference,
                idempotencyKey, invoiceUrl, pixPayload, pixEncodedImage, pixExpiresAt,
                nextProviderStatus, nextPaidAmount, nextPaidAt, nextRequiresHumanReview,
                nextReviewReason, nextSupersededByChargeId, createdAt, now, nextReleasedAt,
                version + 1);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
