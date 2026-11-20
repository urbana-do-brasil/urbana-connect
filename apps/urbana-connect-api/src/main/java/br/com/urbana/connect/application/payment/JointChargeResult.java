package br.com.urbana.connect.application.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Operator/demo projection for one itemized charge. Raw briefing tokens are
 * returned only when the charge is first created; every unit still has its own
 * release state and evidence snapshot.
 */
public record JointChargeResult(
        String chargeId,
        String providerChargeId,
        String status,
        BigDecimal totalAmount,
        String itemizedSummary,
        String invoiceUrl,
        String pixPayload,
        Instant pixExpiresAt,
        boolean duplicate,
        boolean current,
        boolean released,
        boolean requiresHumanReview,
        String reviewReason,
        BigDecimal paidAmount,
        Instant paidAt,
        String supersededByChargeId,
        Instant createdAt,
        Instant updatedAt,
        Instant releasedAt,
        List<Item> items) {

    public record Item(
            String itemId,
            String contractingUnitId,
            String serviceType,
            String serviceName,
            String environmentLabel,
            BigDecimal amount,
            String status,
            boolean released,
            boolean requiresHumanReview,
            String reviewReason,
            Instant releasedAt,
            String briefingUrl,
            Evidence evidence) {
    }

    public record Evidence(
            String termsPresentationId,
            String termsResource,
            String termsVersion,
            String acceptanceMessageId,
            String acceptanceEventId,
            String acceptanceTextExact,
            Instant acceptedAt) {
    }
}
