package br.com.urbana.connect.domain.payment.model;

import java.util.Locale;

/**
 * Payment methods approved for the MVP: Pix or a single-payment credit card.
 * Card data never crosses this boundary; only the provider-hosted URL and the
 * provider payment id are stored.
 */
public enum PaymentMethod {
    PIX("PIX"),
    CREDIT_CARD("CREDIT_CARD");

    private final String providerBillingType;

    PaymentMethod(String providerBillingType) {
        this.providerBillingType = providerBillingType;
    }

    public String providerBillingType() {
        return providerBillingType;
    }

    public boolean matchesProviderBillingType(String billingType) {
        return billingType != null && providerBillingType.equalsIgnoreCase(billingType.trim());
    }

    /**
     * Accepts the canonical API names and the conversational alias already
     * used by the reception tool. Installments, boleto and other methods are
     * deliberately rejected.
     */
    public static PaymentMethod from(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("payment method must not be blank");
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        return switch (normalized) {
            case "PIX" -> PIX;
            case "CREDIT_CARD", "CARD" -> CREDIT_CARD;
            default -> throw new IllegalArgumentException(
                    "only PIX or single-payment credit card is supported");
        };
    }
}
