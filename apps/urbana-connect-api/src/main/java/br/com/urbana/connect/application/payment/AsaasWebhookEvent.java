package br.com.urbana.connect.application.payment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/** Minimal Asaas event contract; unknown provider fields stay ignored. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AsaasWebhookEvent(String id, String event, Payment payment, Checkout checkout) {

    /** Compatibility constructor for payment-only events. */
    public AsaasWebhookEvent(String id, String event, Payment payment) {
        this(id, event, payment, null);
    }

    public boolean checkoutEvent() {
        return event != null && event.startsWith("CHECKOUT_");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Payment(String id, String customer, BigDecimal value, String billingType, String status,
                          String externalReference, Boolean deleted, String checkoutSession) {

        /** Compatibility constructor for payment events without checkout context. */
        public Payment(String id, String customer, BigDecimal value, String billingType, String status,
                       String externalReference, Boolean deleted) {
            this(id, customer, value, billingType, status, externalReference, deleted, null);
        }
    }

    /**
     * Checkout events carry the checkout object, not the payment. The payment
     * linked to it is read from the provider before any release.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Checkout(String id, String status, String externalReference,
                           List<String> billingTypes, List<String> chargeTypes, String customer) {
    }
}
