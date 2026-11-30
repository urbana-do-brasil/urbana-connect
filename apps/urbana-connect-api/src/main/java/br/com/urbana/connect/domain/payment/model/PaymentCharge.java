package br.com.urbana.connect.domain.payment.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * One server-owned unit charge, either Pix or a hosted card checkout. A charge
 * is current while it is the only charge for a contracting unit; a new terms
 * acceptance supersedes it.
 */
public record PaymentCharge(
        String id,
        String provider,
        String providerChargeId,
        String conversationId,
        String contactId,
        String contractingUnitId,
        String serviceType,
        String termsPresentationId,
        String termsResource,
        BigDecimal expectedAmount,
        String billingType,
        PaymentChargeStatus status,
        boolean current,
        String externalReference,
        String idempotencyKey,
        String invoiceUrl,
        String pixPayload,
        String pixEncodedImage,
        Instant pixExpiresAt,
        String providerStatus,
        String briefingTokenHash,
        boolean requiresHumanReview,
        String reviewReason,
        String supersededByChargeId,
        Instant createdAt,
        Instant updatedAt,
        Instant releasedAt,
        long version) {

    public PaymentCharge {
        id = require(id, "id");
        provider = require(provider, "provider");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        serviceType = require(serviceType, "serviceType");
        termsPresentationId = require(termsPresentationId, "termsPresentationId");
        termsResource = require(termsResource, "termsResource");
        expectedAmount = Objects.requireNonNull(expectedAmount, "expectedAmount");
        if (expectedAmount.signum() <= 0) {
            throw new IllegalArgumentException("expectedAmount must be positive");
        }
        billingType = require(billingType, "billingType");
        status = Objects.requireNonNull(status, "status");
        externalReference = require(externalReference, "externalReference");
        idempotencyKey = require(idempotencyKey, "idempotencyKey");
        briefingTokenHash = require(briefingTokenHash, "briefingTokenHash");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        if (version < 0) {
            throw new IllegalArgumentException("version must be non-negative");
        }
        if (status == PaymentChargeStatus.RELEASED && releasedAt == null) {
            throw new IllegalArgumentException("released charge must carry releasedAt");
        }
    }

    public static PaymentCharge pendingCreation(String id, String conversationId, String contactId,
                                                String contractingUnitId, String serviceType,
                                                String termsPresentationId, String termsResource,
                                                BigDecimal amount, String briefingTokenHash,
                                                String idempotencyKey, Instant now) {
        return pendingCreation(id, conversationId, contactId, contractingUnitId, serviceType,
                termsPresentationId, termsResource, amount, briefingTokenHash, idempotencyKey, true, now);
    }

    public static PaymentCharge pendingCreation(String id, String conversationId, String contactId,
                                                String contractingUnitId, String serviceType,
                                                String termsPresentationId, String termsResource,
                                                BigDecimal amount, String briefingTokenHash,
                                                String idempotencyKey, boolean current, Instant now) {
        return pendingCreation(id, conversationId, contactId, contractingUnitId, serviceType,
                termsPresentationId, termsResource, amount, PaymentMethod.PIX.providerBillingType(),
                briefingTokenHash, idempotencyKey, current, now);
    }

    public static PaymentCharge pendingCreation(String id, String conversationId, String contactId,
                                                String contractingUnitId, String serviceType,
                                                String termsPresentationId, String termsResource,
                                                BigDecimal amount, String billingType,
                                                String briefingTokenHash, String idempotencyKey,
                                                boolean current, Instant now) {
        return new PaymentCharge(id, "ASAAS", null, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, amount, billingType,
                PaymentChargeStatus.PENDING_CREATION, current, id, idempotencyKey, null, null,
                null, null, "PENDING", briefingTokenHash, false, null, null, now, now, null, 0);
    }

    public PaymentCharge activate(AsaasPixCharge providerCharge, Instant now) {
        return withProviderDetails(providerCharge, PaymentChargeStatus.AWAITING_PAYMENT, now);
    }

    /** Activates a provider-hosted card checkout; no card data exists in this record. */
    public PaymentCharge activate(AsaasHostedCheckout checkout, Instant now) {
        return withProviderDetails(checkout, PaymentChargeStatus.AWAITING_PAYMENT, now);
    }

    public PaymentCharge stageActivation(AsaasPixCharge providerCharge, Instant now) {
        return withProviderDetails(providerCharge, PaymentChargeStatus.PENDING_CREATION, now);
    }

    public PaymentCharge stageActivation(AsaasHostedCheckout checkout, Instant now) {
        return withProviderDetails(checkout, PaymentChargeStatus.PENDING_CREATION, now);
    }

    private PaymentCharge withProviderDetails(AsaasPixCharge providerCharge, PaymentChargeStatus next, Instant now) {
        return withProviderDetails(providerCharge.providerChargeId(), providerCharge.invoiceUrl(),
                providerCharge.pixPayload(), providerCharge.pixEncodedImage(), providerCharge.pixExpiresAt(),
                providerCharge.providerStatus(), next, now);
    }

    private PaymentCharge withProviderDetails(AsaasHostedCheckout checkout, PaymentChargeStatus next, Instant now) {
        return withProviderDetails(checkout.checkoutId(), checkout.checkoutUrl(), null, null, null,
                checkout.providerStatus(), next, now);
    }

    public PaymentCharge publishActivation(Instant now) {
        return withProviderDetails(providerChargeId, invoiceUrl, pixPayload, pixEncodedImage, pixExpiresAt,
                providerStatus, PaymentChargeStatus.AWAITING_PAYMENT, now);
    }

    private PaymentCharge withProviderDetails(String chargeId, String url, String payload, String encodedImage,
                                              Instant expiresAt, String nextProviderStatus, PaymentChargeStatus next,
                                              Instant now) {
        if (status != PaymentChargeStatus.PENDING_CREATION) {
            throw new IllegalStateException("only a pending charge can be activated");
        }
        return new PaymentCharge(id, provider, require(chargeId, "providerChargeId"), conversationId, contactId,
                contractingUnitId, serviceType, termsPresentationId, termsResource, expectedAmount, billingType,
                next, current, externalReference, idempotencyKey, url, payload, encodedImage, expiresAt,
                nextProviderStatus, briefingTokenHash,
                requiresHumanReview, reviewReason, supersededByChargeId, createdAt, now, releasedAt, version + 1);
    }

    public PaymentCharge failCreation(String reason, Instant now) {
        if (status != PaymentChargeStatus.PENDING_CREATION) {
            return this;
        }
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType,
                PaymentChargeStatus.CREATION_FAILED, current, externalReference, idempotencyKey, invoiceUrl,
                pixPayload, pixEncodedImage, pixExpiresAt, providerStatus, briefingTokenHash,
                requiresHumanReview, reason, supersededByChargeId, createdAt, now, releasedAt, version + 1);
    }

    /** Records provider identity and blocks an activation that was not persisted from pending. */
    public PaymentCharge reviewUnpersistedActivation(String reason, Instant now) {
        if (status != PaymentChargeStatus.PENDING_CREATION || providerChargeId == null) {
            throw new IllegalStateException("an unpersisted activation requires a provider charge");
        }
        return markReview(reason, providerStatus, now, version);
    }

    public PaymentCharge supersede(String nextChargeId, Instant now) {
        if (status == PaymentChargeStatus.RELEASED) {
            throw new IllegalStateException("a released charge cannot be superseded");
        }
        require(nextChargeId, "nextChargeId");
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType,
                PaymentChargeStatus.SUPERSEDED, false, externalReference, idempotencyKey, invoiceUrl,
                pixPayload, pixEncodedImage, pixExpiresAt, providerStatus, briefingTokenHash,
                false, null, nextChargeId, createdAt, now, releasedAt, version + 1);
    }

    public PaymentCharge markPaidOnSuperseded(String providerStatus, Instant now) {
        if (status != PaymentChargeStatus.SUPERSEDED && status != PaymentChargeStatus.PAID_ON_SUPERSEDED) {
            throw new IllegalStateException("only a superseded charge can record a late payment");
        }
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType,
                PaymentChargeStatus.PAID_ON_SUPERSEDED, false, externalReference, idempotencyKey, invoiceUrl,
                pixPayload, pixEncodedImage, pixExpiresAt, providerStatus, briefingTokenHash, true,
                "PAYMENT_ON_SUPERSEDED_CHARGE", supersededByChargeId, createdAt, now, releasedAt, version + 1);
    }

    public PaymentCharge markReview(String reason, String providerStatus, Instant now) {
        return markReview(reason, providerStatus, now, version + 1);
    }

    private PaymentCharge markReview(String reason, String providerStatus, Instant now, long nextVersion) {
        if (status == PaymentChargeStatus.RELEASED) {
            return this;
        }
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType,
                PaymentChargeStatus.PAID_REVIEW_REQUIRED, current, externalReference, idempotencyKey, invoiceUrl,
                pixPayload, pixEncodedImage, pixExpiresAt, providerStatus, briefingTokenHash, true,
                require(reason, "reason"), supersededByChargeId, createdAt, now, releasedAt, nextVersion);
    }

    /**
     * Leaves the charge non-current after a failed replacement. The provider
     * charge must already have been removed or be explicitly blocked; the
     * caller never assumes an abandoned charge is still payable.
     */
    public PaymentCharge abandon(String reason, Instant now) {
        if (status == PaymentChargeStatus.RELEASED) {
            throw new IllegalStateException("a released charge cannot be abandoned");
        }
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType,
                PaymentChargeStatus.CREATION_FAILED, false, externalReference, idempotencyKey, invoiceUrl,
                pixPayload, pixEncodedImage, pixExpiresAt, providerStatus, briefingTokenHash, true,
                require(reason, "reason"), supersededByChargeId, createdAt, now, releasedAt, version + 1);
    }

    public PaymentCharge recordProviderStatus(String providerStatus, Instant now) {
        if (status != PaymentChargeStatus.AWAITING_PAYMENT) {
            return this;
        }
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType, status, current,
                externalReference, idempotencyKey, invoiceUrl, pixPayload, pixEncodedImage, pixExpiresAt,
                providerStatus, briefingTokenHash, requiresHumanReview, reviewReason, supersededByChargeId,
                createdAt, now, releasedAt, version + 1);
    }

    public PaymentCharge release(String providerStatus, Instant now) {
        if (status != PaymentChargeStatus.AWAITING_PAYMENT || !current) {
            throw new IllegalStateException("only the current awaiting charge can be released");
        }
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType,
                PaymentChargeStatus.RELEASED, current, externalReference, idempotencyKey, invoiceUrl,
                pixPayload, pixEncodedImage, pixExpiresAt, providerStatus, briefingTokenHash, false, null,
                supersededByChargeId, createdAt, now, now, version + 1);
    }

    /**
     * Replaces the locator hash after a verified customer asks for the link
     * again. The locator remains a locator: the page still requires the
     * WhatsApp challenge. The previous link stops resolving immediately.
     */
    public PaymentCharge rotateBriefingToken(String nextBriefingTokenHash, Instant now) {
        if (!released()) {
            throw new IllegalStateException("only a released charge can rotate its briefing locator");
        }
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType, status, current,
                externalReference, idempotencyKey, invoiceUrl, pixPayload, pixEncodedImage, pixExpiresAt,
                providerStatus, require(nextBriefingTokenHash, "briefingTokenHash"), requiresHumanReview,
                reviewReason, supersededByChargeId, createdAt, now, releasedAt, version + 1);
    }

    public PaymentCharge makeCurrent(Instant now) {
        if (status != PaymentChargeStatus.AWAITING_PAYMENT || current) {
            throw new IllegalStateException("only an awaiting replacement charge can become current");
        }
        return new PaymentCharge(id, provider, providerChargeId, conversationId, contactId, contractingUnitId,
                serviceType, termsPresentationId, termsResource, expectedAmount, billingType, status, true,
                externalReference, idempotencyKey, invoiceUrl, pixPayload, pixEncodedImage, pixExpiresAt,
                providerStatus, briefingTokenHash, requiresHumanReview, reviewReason, supersededByChargeId,
                createdAt, now, releasedAt, version + 1);
    }

    public boolean released() {
        return status == PaymentChargeStatus.RELEASED;
    }

    public boolean awaitingPayment() {
        return status == PaymentChargeStatus.AWAITING_PAYMENT && current;
    }

    public boolean uses(PaymentMethod method) {
        return method != null && method.matchesProviderBillingType(billingType);
    }

    public boolean sameTerms(String presentationId, String resource) {
        return Objects.equals(termsPresentationId, presentationId)
                && Objects.equals(termsResource, resource);
    }

    public boolean matchesAcceptedAmount(BigDecimal providerValue) {
        return providerValue != null && expectedAmount.compareTo(providerValue) == 0;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
