package br.com.urbana.connect.domain.payment.model;

import java.math.BigDecimal;

/**
 * Provider-authoritative payment snapshot used to verify a hosted checkout.
 * The status is the provider status (for example CONFIRMED or RECEIVED), not a
 * browser redirect or a checkout-level flag.
 */
public record AsaasProviderPayment(
        String paymentId,
        String checkoutSessionId,
        String providerStatus,
        String billingType,
        BigDecimal value,
        String externalReference,
        boolean deleted) {

    public AsaasProviderPayment {
        if (paymentId == null || paymentId.isBlank()) {
            throw new IllegalArgumentException("paymentId must not be blank");
        }
    }
}
