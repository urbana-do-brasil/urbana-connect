package br.com.urbana.connect.application.briefing;

import java.time.Instant;
import java.util.List;

/**
 * Customer-facing correction guidance request. It intentionally carries only
 * the opaque briefing reference, the new revision, the explicitly released
 * fields and the decision time. It never carries answers, measurements, file
 * names, attachment bytes or the WhatsApp address.
 *
 * <p>The notice dispatch ticket owns resolving the customer's already
 * authorized conversation and original link. This slice deliberately does not
 * persist or reconstruct the private locator, whose stored form is only a
 * hash. The only implementation here records the request locally for
 * demonstration; it is not dispatched to the customer.</p>
 */
public record BriefingCorrectionNotice(String briefingId, long revision,
                                       List<String> correctionFields, Instant requestedAt) {
    public BriefingCorrectionNotice {
        if (briefingId == null || briefingId.isBlank()) {
            throw new IllegalArgumentException("briefingId must not be blank");
        }
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be positive");
        }
        if (requestedAt == null) {
            throw new IllegalArgumentException("requestedAt is required");
        }
        correctionFields = correctionFields == null ? List.of() : List.copyOf(correctionFields);
        if (correctionFields.isEmpty()) {
            throw new IllegalArgumentException("a correction notice requires at least one field");
        }
    }
}
