package br.com.urbana.connect.application.briefing;

import java.time.Instant;

/**
 * Internal, privacy-preserving notice for one submitted briefing. It carries
 * only an opaque internal reference, the catalog service name and the
 * submission time; never customer content, measures, files or the customer
 * token.
 */
public record BriefingReviewNotice(String briefingId, String serviceName, Instant submittedAt) {
    public BriefingReviewNotice {
        if (briefingId == null || briefingId.isBlank()) {
            throw new IllegalArgumentException("briefingId must not be blank");
        }
        if (submittedAt == null) {
            throw new IllegalArgumentException("submittedAt is required");
        }
        serviceName = serviceName == null || serviceName.isBlank() ? "Serviço" : serviceName.trim();
    }
}
