package br.com.urbana.connect.domain.briefing.model;

import java.util.Locale;
import java.util.Optional;

/**
 * Explicit fields the architect may release for a correction. T06 does not
 * infer these from the free-text guidance in {@code missingItems}: a review
 * that does not name a field remains read-only for the customer.
 */
public enum BriefingCorrectionField {
    ENVIRONMENT_NAME,
    MEASUREMENTS,
    NOTES,
    PHOTOS,
    VIDEO,
    /** One or more official-form questions, listed in correctionQuestionIds. */
    FORM_ANSWERS;

    public static Optional<BriefingCorrectionField> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(value.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException unsupported) {
            return Optional.empty();
        }
    }
}
