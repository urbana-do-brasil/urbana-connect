package br.com.urbana.connect.domain.briefing.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Lifecycle and fail-closed validation of the private briefing draft. */
class BriefingDraftTest {

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    @Test
    void anEmptyDraftIsEditableAndHasNoContent() {
        BriefingDraft draft = draft();

        assertThat(draft.isEditable()).isTrue();
        assertThat(draft.status()).isEqualTo(BriefingDraft.DRAFT);
        assertThat(draft.answers()).isEmpty();
        assertThat(draft.version()).isZero();
    }

    @Test
    void contentCanOnlyBeWrittenWhileTheDraftIsEditable() {
        BriefingDraft submitted = draft().withContent("Sala", BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.ONE, null, Map.of(), NOW).submitted(NOW);

        assertThatThrownBy(() -> submitted.withContent("Sala", BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.ONE, null, Map.of(), NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only a draft can be edited");
    }

    @Test
    void onlyADraftCanBeSubmitted() {
        BriefingDraft submitted = draft().submitted(NOW);

        assertThatThrownBy(() -> submitted.submitted(NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only a draft can be submitted");
    }

    @Test
    void onlyAChangesRequestedBriefingCanBeCorrected() {
        BriefingDraft submitted = draft().submitted(NOW);

        assertThatThrownBy(() -> submitted.corrected("Sala", null, null, null, null, Map.of(), NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only a changes-requested briefing can be corrected");
    }

    @Test
    void rejectsAnEnvironmentChangeThatWasNotRequested() {
        BriefingDraft changesRequested = changesRequested(List.of("MEASUREMENTS"));

        assertThatThrownBy(() -> changesRequested.corrected("Quarto", null, null, null, null,
                Map.of(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("environmentName was not requested");
    }

    @Test
    void rejectsANotesChangeThatWasNotRequested() {
        BriefingDraft changesRequested = changesRequested(List.of("MEASUREMENTS"));

        assertThatThrownBy(() -> changesRequested.corrected("Sala", null, null, null, "outro texto",
                Map.of(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("notes were not requested");
    }

    @Test
    void aCorrectionWithoutReleasedFieldsCannotBeResubmitted() {
        BriefingDraft changesRequested = changesRequested(List.of());

        assertThatThrownBy(() -> changesRequested.resubmitted(NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a correction without released fields cannot be resubmitted");
    }

    @Test
    void onlyAnAwaitingReviewBriefingCanBeDecided() {
        assertThatThrownBy(() -> draft().reviewed("APPROVED", "architect-1", List.of(), List.of(),
                List.of(), NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("only an awaiting-review briefing can be decided");
    }

    @Test
    void rejectsAnUnsupportedReviewDecision() {
        BriefingDraft submitted = draft().submitted(NOW);

        assertThatThrownBy(() -> submitted.reviewed("MAYBE", "architect-1", List.of(), List.of(),
                List.of(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unsupported review decision");
    }

    @Test
    void anApprovedReviewCarriesTheArchitectDecision() {
        BriefingDraft approved = draft().submitted(NOW)
                .reviewed("APPROVED", "architect-1", List.of(), List.of(), List.of(), NOW);

        assertThat(approved.isApproved()).isTrue();
        assertThat(approved.reviewedBy()).isEqualTo("architect-1");
        assertThat(approved.version()).isEqualTo(2);
    }

    @Test
    void rejectsAnUnknownStatus() {
        assertThatThrownBy(() -> new BriefingDraft("briefing-1", "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", null, null, null, null, null, null, null, Map.of(),
                "UNKNOWN", null, null, null, List.of(), List.of(), List.of(), 0, NOW, NOW, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unsupported briefing status");
    }

    @Test
    void aDraftCannotCarryAReviewDecision() {
        assertThatThrownBy(() -> new BriefingDraft("briefing-1", "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", null, "architect-1", null, null, null, null, null,
                Map.of(), BriefingDraft.DRAFT, null, NOW, "architect-1", List.of(), List.of(),
                List.of(), 0, NOW, NOW, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a draft cannot carry a review decision");
    }

    @Test
    void anAwaitingReviewBriefingRequiresASubmission() {
        assertThatThrownBy(() -> new BriefingDraft("briefing-1", "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", null, null, null, null, null, null, null, Map.of(),
                BriefingDraft.AWAITING_REVIEW, null, null, null, List.of(), List.of(), List.of(),
                0, NOW, NOW, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("an awaiting-review briefing must have a submission");
    }

    @Test
    void anApprovedBriefingRequiresAHumanApproval() {
        assertThatThrownBy(() -> new BriefingDraft("briefing-1", "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", null, null, null, null, null, null, null, Map.of(),
                BriefingDraft.APPROVED, NOW, null, null, List.of(), List.of(), List.of(), 0, NOW, NOW, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("an approved briefing must have a human approval");
    }

    @Test
    void changesRequestedRequireListedMissingItems() {
        assertThatThrownBy(() -> new BriefingDraft("briefing-1", "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", null, "architect-1", null, null, null, null, null,
                Map.of(), BriefingDraft.CHANGES_REQUESTED, NOW, NOW, "architect-1", List.of(),
                List.of(), List.of(), 0, NOW, NOW, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("changes requested require listed missing items");
    }

    @Test
    void rejectsBlankRequiredFields() {
        assertThatThrownBy(() -> BriefingDraft.empty("", "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", null, null, null, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("id must not be blank");
    }

    @Test
    void rejectsANegativeVersion() {
        assertThatThrownBy(() -> new BriefingDraft("briefing-1", "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", null, null, null, null, null, null, null, Map.of(),
                BriefingDraft.DRAFT, null, null, null, List.of(), List.of(), List.of(), 0, NOW, NOW, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("version and revision must be non-negative");
    }

    @Test
    void rejectsAnUnknownCorrectionField() {
        assertThatThrownBy(() -> new BriefingDraft("briefing-1", "charge-1", "unit-1",
                "conversation-1", "contact-1", "DECOR_INTERIORES", null, "architect-1", "Sala",
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, null, Map.of(),
                BriefingDraft.CHANGES_REQUESTED, NOW, NOW, "architect-1", List.of("Ajustar"),
                List.of("BOGUS"), List.of(), 0, NOW, NOW, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unsupported correction field");
    }

    @Test
    void trimsQuestionIdsSoReleaseMatchingIsStable() {
        BriefingDraft changesRequested = new BriefingDraft("briefing-1", "charge-1", "unit-1",
                "conversation-1", "contact-1", "DECOR_INTERIORES", null, "architect-1", "Sala",
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, null, Map.of(),
                BriefingDraft.CHANGES_REQUESTED, NOW, NOW, "architect-1", List.of("Ajustar"),
                List.of("MEASUREMENTS"), List.of(" s1-q1 "), 0, NOW, NOW, 0);

        assertThat(changesRequested.correctionFields()).containsExactly("MEASUREMENTS");
        assertThat(changesRequested.correctionQuestionIds()).containsExactly("s1-q1");
        assertThat(changesRequested.allowsQuestion("s1-q1")).isTrue();
    }

    private static BriefingDraft draft() {
        return BriefingDraft.empty("briefing-1", "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", "decor-interiores@2026-11-01", "architect-1",
                "Sala", NOW);
    }

    private static BriefingDraft changesRequested(List<String> releasedFields) {
        return new BriefingDraft("briefing-1", "charge-1", "unit-1", "conversation-1", "contact-1",
                "DECOR_INTERIORES", "decor-interiores@2026-11-01", "architect-1", "Sala",
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, null, Map.of(),
                BriefingDraft.CHANGES_REQUESTED, NOW, NOW, "architect-1", List.of("Ajustar"),
                releasedFields, List.of(), 0, NOW, NOW, 0);
    }
}
