package br.com.urbana.connect.application.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Provider-owned payment outcome for the route that the open order selected:
 * the existing single-unit checkout for one item, or the itemized joint charge
 * for two or more items.
 */
public record OrderPaymentResult(
        String mode,
        String status,
        String chargeId,
        String providerChargeId,
        BigDecimal amount,
        String billingType,
        String invoiceUrl,
        String pixPayload,
        Instant pixExpiresAt,
        String summary,
        boolean duplicate,
        boolean released,
        boolean requiresHumanReview,
        String reviewReason,
        List<Item> items) {

    public record Item(
            int number,
            String serviceType,
            String serviceName,
            String environmentLabel,
            BigDecimal amount,
            String briefingUrl,
            boolean released) {
    }
}
