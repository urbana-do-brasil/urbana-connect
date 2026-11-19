package br.com.urbana.connect.application.payment;

import java.math.BigDecimal;
import java.time.Instant;

/** Demarcates one server-owned Pix charge for the conversational/demo boundary. */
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
        boolean requiresHumanReview) {
}
