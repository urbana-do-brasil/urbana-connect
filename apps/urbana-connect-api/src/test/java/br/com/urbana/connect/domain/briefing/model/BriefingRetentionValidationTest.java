package br.com.urbana.connect.domain.briefing.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The retention record is the durable guard for private briefing content, so
 * every inconsistent state must fail closed at construction time.
 */
class BriefingRetentionValidationTest {

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-11-29");
    private static final LocalDate DELIVERY = TODAY.minusMonths(1);

    @Test
    void rejectsAnUnknownStatus() {
        assertThatThrownBy(() -> retention("UNKNOWN", BriefingRetention.BASIS_NONE, null, null, null,
                BriefingRetention.Cancellation.none(), BriefingRetention.Disposal.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unsupported retention status");
    }

    @Test
    void rejectsAnUnknownBasis() {
        assertThatThrownBy(() -> retention("ACTIVE", "UNKNOWN", null, null, null,
                BriefingRetention.Cancellation.none(), BriefingRetention.Disposal.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unsupported retention basis");
    }

    @Test
    void rejectsANegativeVersion() {
        assertThatThrownBy(() -> new BriefingRetention("retention-1", "briefing-1", "charge-1", "unit-1",
                BriefingRetention.ACTIVE, BriefingRetention.BASIS_NONE, null, null, null, null,
                BriefingRetention.Cancellation.none(), BriefingRetention.Hold.none(),
                BriefingRetention.Disposal.none(), NOW, NOW, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("version must be non-negative");
    }

    @Test
    void rejectsSupportThatIsNotExactlyThreeCalendarMonths() {
        assertThatThrownBy(() -> retention("ACTIVE", BriefingRetention.BASIS_DELIVERY, DELIVERY,
                DELIVERY.plusMonths(4), "architect-1", BriefingRetention.Cancellation.none(),
                BriefingRetention.Disposal.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("support must end exactly three calendar months after delivery");
    }

    @Test
    void rejectsDeliveryWithAnOpenCancellation() {
        BriefingRetention.Cancellation underReview =
                BriefingRetention.Cancellation.underReview("cliente desistiu", "operator-1", NOW);
        assertThatThrownBy(() -> retention("ACTIVE", BriefingRetention.BASIS_DELIVERY, DELIVERY,
                DELIVERY.plusMonths(3), "architect-1", underReview,
                BriefingRetention.Disposal.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a delivered briefing cannot carry an open cancellation");
    }

    @Test
    void rejectsDeliveryFieldsOnANonDeliveryBasis() {
        assertThatThrownBy(() -> retention("ACTIVE", BriefingRetention.BASIS_NONE, DELIVERY,
                DELIVERY.plusMonths(3), "architect-1", BriefingRetention.Cancellation.none(),
                BriefingRetention.Disposal.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a non-delivery retention cannot carry delivery fields");
    }

    @Test
    void rejectsACancellationBasisWithoutADefinitiveCancellation() {
        assertThatThrownBy(() -> retention("ACTIVE", BriefingRetention.BASIS_CANCELLATION, null, null,
                null, BriefingRetention.Cancellation.none(), BriefingRetention.Disposal.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a cancellation retention requires a definitive cancellation");
    }

    @Test
    void rejectsADefinitiveCancellationWithoutTheCancellationBasis() {
        BriefingRetention.Cancellation definitive = new BriefingRetention.Cancellation(
                BriefingRetention.CANCELLATION_DEFINITIVE, "desistiu", "operator-1", NOW,
                "confirmado", "supervisor-1", NOW.plusSeconds(60));
        assertThatThrownBy(() -> retention("ACTIVE", BriefingRetention.BASIS_NONE, null, null, null,
                definitive, BriefingRetention.Disposal.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a definitive cancellation requires the cancellation retention basis");
    }

    @Test
    void rejectsAnActiveRetentionThatAlreadyCarriesADisposal() {
        assertThatThrownBy(() -> retention("ACTIVE", BriefingRetention.BASIS_NONE, null, null, null,
                BriefingRetention.Cancellation.none(),
                BriefingRetention.Disposal.started("operator-1", NOW, "SUPPORT_ENDED")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("an active retention cannot carry a disposal");
    }

    @Test
    void rejectsADisposingRetentionWithoutAStart() {
        assertThatThrownBy(() -> retention("DISPOSING", BriefingRetention.BASIS_NONE, null, null, null,
                BriefingRetention.Cancellation.none(), BriefingRetention.Disposal.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a disposing retention requires a start and no disposal time");
    }

    @Test
    void rejectsADisposingRetentionWithAnActiveHold() {
        assertThatThrownBy(() -> retention("DISPOSING", BriefingRetention.BASIS_NONE, null, null, null,
                BriefingRetention.Cancellation.none(),
                BriefingRetention.Disposal.started("operator-1", NOW, "SUPPORT_ENDED"),
                BriefingRetention.Hold.active("jurídico", "operator-1", NOW)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a held retention cannot start disposal");
    }

    @Test
    void rejectsADisposingRetentionWithAnOpenCancellation() {
        assertThatThrownBy(() -> retention("DISPOSING", BriefingRetention.BASIS_NONE, null, null, null,
                BriefingRetention.Cancellation.underReview("desistiu", "operator-1", NOW),
                BriefingRetention.Disposal.started("operator-1", NOW, "SUPPORT_ENDED")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("an under-review cancellation cannot start disposal");
    }

    @Test
    void rejectsADisposedRetentionWithoutACompleteDisposal() {
        assertThatThrownBy(() -> retention("DISPOSED", BriefingRetention.BASIS_NONE, null, null, null,
                BriefingRetention.Cancellation.none(),
                BriefingRetention.Disposal.started("operator-1", NOW, "SUPPORT_ENDED")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a disposed retention requires a complete disposal");
    }

    @Test
    void rejectsADeliveryDateInTheFuture() {
        assertThatThrownBy(() -> active().recordDelivery(TODAY.plusDays(1), "architect-1", NOW, TODAY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("delivery date cannot be in the future");
    }

    @Test
    void rejectsDeliveryWhileACancellationIsOpen() {
        BriefingRetention requested = active().requestCancellation("cliente desistiu", "operator-1", NOW);
        assertThatThrownBy(() -> requested.recordDelivery(DELIVERY, "architect-1", NOW, TODAY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a cancellation prevents recording delivery");
    }

    @Test
    void keepsTheSameRecordWhenTheSameDeliveryIsRegisteredAgain() {
        BriefingRetention delivered = active().recordDelivery(DELIVERY, "architect-1", NOW, TODAY);
        assertThat(delivered.recordDelivery(DELIVERY, "architect-1", NOW, TODAY)).isSameAs(delivered);
    }

    @Test
    void rejectsADifferentDeliveryDate() {
        BriefingRetention delivered = active().recordDelivery(DELIVERY, "architect-1", NOW, TODAY);
        assertThatThrownBy(() -> delivered.recordDelivery(DELIVERY.minusDays(1), "architect-1", NOW, TODAY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("delivery date is already recorded");
    }

    @Test
    void rejectsCancellationAfterDelivery() {
        BriefingRetention delivered = active().recordDelivery(DELIVERY, "architect-1", NOW, TODAY);
        assertThatThrownBy(() -> delivered.requestCancellation("desistiu", "operator-1", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a delivered briefing cannot request cancellation");
    }

    @Test
    void rejectsCancellationWhenItIsAlreadyDefinitive() {
        BriefingRetention definitive = active()
                .requestCancellation("desistiu", "operator-1", NOW)
                .decideCancellation("DEFINITIVE", "confirmado", "supervisor-1", NOW.plusSeconds(60));
        assertThatThrownBy(() -> definitive.requestCancellation("outro motivo", "operator-1", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cancellation is already definitive");
    }

    @Test
    void keepsTheSameRecordForTheSameCancellationRequest() {
        BriefingRetention requested = active().requestCancellation("desistiu", "operator-1", NOW);
        assertThat(requested.requestCancellation("desistiu", "operator-1", NOW)).isSameAs(requested);
    }

    @Test
    void rejectsADifferentCancellationReasonWhileUnderReview() {
        BriefingRetention requested = active().requestCancellation("desistiu", "operator-1", NOW);
        assertThatThrownBy(() -> requested.requestCancellation("outro motivo", "operator-1", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cancellation is already under review");
    }

    @Test
    void rejectsACancellationDecisionWithoutARequest() {
        assertThatThrownBy(() -> active().decideCancellation("DEFINITIVE", "confirmado", "supervisor-1", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cancellation is not under review");
    }

    @Test
    void rejectsAnUnsupportedCancellationDecision() {
        BriefingRetention requested = active().requestCancellation("desistiu", "operator-1", NOW);
        assertThatThrownBy(() -> requested.decideCancellation("MAYBE", "talvez", "supervisor-1", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unsupported cancellation decision");
    }

    @Test
    void rejectsAHoldAfterDisposal() {
        BriefingRetention disposed = active()
                .recordDelivery(DELIVERY, "architect-1", NOW, TODAY)
                .beginDisposal("operator-1", "SUPPORT_ENDED", NOW, DELIVERY.plusMonths(3))
                .disposed("operator-1", NOW, 0, 0);
        assertThatThrownBy(() -> disposed.placeHold("jurídico", "operator-1", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a disposed briefing cannot be held");
    }

    @Test
    void keepsTheSameHoldWhenTheReasonDoesNotChange() {
        BriefingRetention held = active().placeHold("jurídico", "operator-1", NOW);
        assertThat(held.placeHold("jurídico", "operator-1", NOW)).isSameAs(held);
    }

    @Test
    void rejectsADifferentHoldReasonWhileHeld() {
        BriefingRetention held = active().placeHold("jurídico", "operator-1", NOW);
        assertThatThrownBy(() -> held.placeHold("outro motivo", "operator-1", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a justified hold is already active");
    }

    @Test
    void releasingAnInactiveHoldIsANoOp() {
        BriefingRetention active = active();
        assertThat(active.releaseHold("operator-1", NOW)).isSameAs(active);
    }

    @Test
    void rejectsNegativePurgedCounts() {
        BriefingRetention disposing = active()
                .recordDelivery(DELIVERY, "architect-1", NOW, TODAY)
                .beginDisposal("operator-1", "SUPPORT_ENDED", NOW, DELIVERY.plusMonths(3));
        assertThatThrownBy(() -> disposing.disposed("operator-1", NOW, -1, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("purged counts must not be negative");
    }

    @Test
    void aDisposalFailureOnAnActiveRetentionIsANoOp() {
        BriefingRetention active = active();
        assertThat(active.disposalFailed("falha", NOW)).isSameAs(active);
    }

    @Test
    void movesThroughTheDeliveryAndDisposalLifecycle() {
        BriefingRetention delivered = active().recordDelivery(DELIVERY, "architect-1", NOW, TODAY);
        assertThat(delivered.eligibleForDisposal(TODAY)).isFalse();

        BriefingRetention disposing = delivered.beginDisposal("operator-1", "SUPPORT_ENDED", NOW,
                DELIVERY.plusMonths(3));
        assertThat(disposing.isDisposing()).isTrue();
        assertThat(disposing.blocksContentAccess()).isTrue();

        BriefingRetention disposed = disposing.disposed("operator-1", NOW, 2, 1);
        assertThat(disposed.isDisposed()).isTrue();
        assertThat(disposed.eligibleForDisposal(TODAY)).isFalse();
    }

    private static BriefingRetention active() {
        return retention("ACTIVE", BriefingRetention.BASIS_NONE, null, null, null,
                BriefingRetention.Cancellation.none(), BriefingRetention.Disposal.none());
    }

    private static BriefingRetention retention(String status, String basis, LocalDate delivery,
                                               LocalDate supportEnds, String registeredBy,
                                               BriefingRetention.Cancellation cancellation,
                                               BriefingRetention.Disposal disposal) {
        return retention(status, basis, delivery, supportEnds, registeredBy, cancellation, disposal,
                BriefingRetention.Hold.none());
    }

    private static BriefingRetention retention(String status, String basis, LocalDate delivery,
                                               LocalDate supportEnds, String registeredBy,
                                               BriefingRetention.Cancellation cancellation,
                                               BriefingRetention.Disposal disposal,
                                               BriefingRetention.Hold hold) {
        return new BriefingRetention("retention-1", "briefing-1", "charge-1", "unit-1", status, basis,
                delivery, supportEnds, registeredBy, delivery == null ? null : NOW, cancellation, hold,
                disposal, NOW, NOW, 0);
    }

    @Test
    void reportsEveryBlockingReason() {
        BriefingRetention held = active().placeHold("jurídico", "operator-1", NOW);
        assertThat(held.blockingReasons(TODAY))
                .contains(BriefingRetention.BLOCK_ACTIVE_HOLD,
                        BriefingRetention.BLOCK_NO_DELIVERY_OR_DEFINITIVE_CANCELLATION);
        assertThat(List.copyOf(held.blockingReasons(TODAY))).isNotEmpty();
    }
}
