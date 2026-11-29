package br.com.urbana.connect.domain.briefing.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T06 compares released measurements by numeric value, not by the scale the
 * client happened to send. "3.5" and "3.50" are the same measurement.
 */
class BriefingDraftMeasurementTest {

    private static final Instant SUBMITTED = Instant.parse("2026-11-28T10:00:00Z");
    private static final Instant REVIEWED = Instant.parse("2026-11-28T11:00:00Z");
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    @Test
    void acceptsTheSameMeasurementWrittenWithADifferentScale() {
        BriefingDraft draft = changesRequested(List.of("MEASUREMENTS"));

        BriefingDraft corrected = draft.corrected("Sala",
                new BigDecimal("3.50"), new BigDecimal("2.00"), new BigDecimal("2.80"),
                "Observações", Map.of("s1-q1", List.of("Sim")), NOW);

        assertThat(corrected.widthMeters()).isEqualByComparingTo("3.5");
        assertThat(corrected.lengthMeters()).isEqualByComparingTo("2");
        assertThat(corrected.ceilingMeters()).isEqualByComparingTo("2.8");
        assertThat(corrected.version()).isEqualTo(draft.version() + 1);
    }

    @Test
    void rejectsANumericChangeWhenMeasurementsWereNotReleased() {
        BriefingDraft draft = changesRequested(List.of());

        assertThatThrownBy(() -> draft.corrected("Sala",
                new BigDecimal("4.00"), new BigDecimal("2"), new BigDecimal("2.8"),
                "Observações", Map.of("s1-q1", List.of("Sim")), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("measurements were not requested");
    }

    private static BriefingDraft changesRequested(List<String> correctionFields) {
        return new BriefingDraft("briefing-1", "charge-1", "unit-1", "conversation-1", "contact-1",
                "DECOR_INTERIORES", "decor-interiores@2026-11-01", "architect-1", "Sala",
                new BigDecimal("3.5"), new BigDecimal("2"), new BigDecimal("2.8"), "Observações",
                Map.of("s1-q1", List.of("Sim")), BriefingDraft.CHANGES_REQUESTED, SUBMITTED, REVIEWED,
                "architect-1", List.of("Ajustar medidas"), correctionFields, List.of(),
                1, SUBMITTED, REVIEWED, 1);
    }
}
