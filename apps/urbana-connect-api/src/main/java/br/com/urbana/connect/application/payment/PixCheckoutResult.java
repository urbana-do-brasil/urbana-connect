package br.com.urbana.connect.application.payment;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Demarcates one server-owned unit charge for the conversational/demo
 * boundary. Pix keeps its copy-and-paste payload; a hosted card checkout
 * carries only the provider URL and never card data.
 */
public record PixCheckoutResult(
        String chargeId,
        String providerChargeId,
        String status,
        BigDecimal amount,
        String invoiceUrl,
        String pixPayload,
        Instant pixExpiresAt,
        String briefingUrl,
        boolean duplicate,
        boolean requiresHumanReview,
        String billingType) {

    /** Compatibility constructor for callers compiled before the billing-type field. */
    public PixCheckoutResult(String chargeId, String providerChargeId, String status, BigDecimal amount,
                             String invoiceUrl, String pixPayload, Instant pixExpiresAt,
                             String briefingUrl, boolean duplicate, boolean requiresHumanReview) {
        this(chargeId, providerChargeId, status, amount, invoiceUrl, pixPayload, pixExpiresAt,
                briefingUrl, duplicate, requiresHumanReview, null);
    }
}
