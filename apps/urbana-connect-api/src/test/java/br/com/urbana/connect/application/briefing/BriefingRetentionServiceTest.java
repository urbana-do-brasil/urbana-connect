package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingFileStorage;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit guards for the retention lifecycle. The integration suite exercises the
 * happy paths through HTTP; these tests pin the fail-closed branches that are
 * hard to reach there: ineligible deliveries, unknown records, disposed
 * tombstones, unsupported decisions and holds without an active state.
 */
@ExtendWith(MockitoExtension.class)
class BriefingRetentionServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 20);
    private static final String BRIEFING_ID = "briefing-1";
    private static final String ARCHITECT_ID = "architect-1";
    private static final String OPERATIONS_ACTOR = "retention-operations";
    private static final BriefingArchitectPrincipal ARCHITECT =
            new BriefingArchitectPrincipal(ARCHITECT_ID, "Architect One");

    @Mock
    private BriefingDraftGateway drafts;
    @Mock
    private BriefingAttachmentGateway attachments;
    @Mock
    private BriefingRetentionGateway retentions;
    @Mock
    private BriefingFileStorage storage;
    @Mock
    private BriefingProperties properties;

    private BriefingRetentionService service;

    @BeforeEach
    void setUp() {
        service = new BriefingRetentionService(drafts, attachments, retentions, storage, properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void recordDeliveryRejectsFutureDeliveryDate() {
        assertBriefingFailure(
                () -> service.recordDelivery(ARCHITECT, BRIEFING_ID, "2026-11-21"),
                BriefingException.Code.RETENTION_INVALID,
                "delivery date cannot be in the future");

        verifyNoInteractions(drafts, retentions);
    }

    @Test
    void recordDeliveryRejectsUnknownBriefingAndForeignArchitect() {
        when(drafts.findById("missing")).thenReturn(Optional.empty());
        assertBriefingFailure(
                () -> service.recordDelivery(ARCHITECT, "missing", TODAY.toString()),
                BriefingException.Code.NOT_FOUND, "Briefing was not found");

        when(drafts.findById(BRIEFING_ID)).thenReturn(Optional.of(
                approvedDraft(BRIEFING_ID, "another-architect", TODAY.minusDays(5))));
        assertBriefingFailure(
                () -> service.recordDelivery(ARCHITECT, BRIEFING_ID, TODAY.toString()),
                BriefingException.Code.NOT_FOUND, "Briefing was not found");
    }

    @Test
    void recordDeliveryRejectsBriefingThatIsNotApproved() {
        when(drafts.findById(BRIEFING_ID)).thenReturn(Optional.of(draftWithoutApproval()));

        assertRetentionNotEligible(
                () -> service.recordDelivery(ARCHITECT, BRIEFING_ID, TODAY.toString()),
                "BRIEFING_NOT_APPROVED");
    }

    @Test
    void recordDeliveryRejectsDateBeforeHumanApproval() {
        when(drafts.findById(BRIEFING_ID)).thenReturn(Optional.of(approvedDraft(TODAY)));

        assertBriefingFailure(
                () -> service.recordDelivery(ARCHITECT, BRIEFING_ID, "2026-11-19"),
                BriefingException.Code.RETENTION_INVALID,
                "delivery date cannot precede the human approval");
    }

    @Test
    void recordDeliveryIsIdempotentForTheSameDeliveryDate() {
        BriefingRetention current = deliveredRetention();
        when(drafts.findById(BRIEFING_ID)).thenReturn(Optional.of(
                approvedDraft(BRIEFING_ID, ARCHITECT_ID, TODAY.minusDays(5))));
        when(retentions.findByBriefingId(BRIEFING_ID)).thenReturn(Optional.of(current));

        BriefingRetentionService.DeliveryResult result = service.recordDelivery(
                ARCHITECT, BRIEFING_ID, TODAY.toString());

        assertThat(result.duplicate()).isTrue();
        assertThat(result.retention()).isSameAs(current);
        verify(retentions, never()).update(any(BriefingRetention.class), anyLong());
    }

    @Test
    void recordDeliveryRejectsConflictingDeliveryDate() {
        when(drafts.findById(BRIEFING_ID)).thenReturn(Optional.of(
                approvedDraft(BRIEFING_ID, ARCHITECT_ID, TODAY.minusDays(5))));
        when(retentions.findByBriefingId(BRIEFING_ID)).thenReturn(Optional.of(deliveredRetention()));

        assertBriefingFailure(
                () -> service.recordDelivery(ARCHITECT, BRIEFING_ID, "2026-11-19"),
                BriefingException.Code.RETENTION_DELIVERY_CONFLICT,
                "A different actual delivery date is already recorded");
    }

    @Test
    void recordDeliveryRejectsRetentionWithOpenOrDefinitiveCancellation() {
        when(drafts.findById(BRIEFING_ID)).thenReturn(Optional.of(
                approvedDraft(BRIEFING_ID, ARCHITECT_ID, TODAY.minusDays(5))));
        when(retentions.findByBriefingId(BRIEFING_ID)).thenReturn(
                Optional.of(underReviewRetention()), Optional.of(definitiveCancellationRetention()));

        assertRetentionNotEligible(
                () -> service.recordDelivery(ARCHITECT, BRIEFING_ID, TODAY.toString()),
                "CANCELLATION_UNDER_REVIEW");
        assertRetentionNotEligible(
                () -> service.recordDelivery(ARCHITECT, BRIEFING_ID, TODAY.toString()),
                "CANCELLATION_DEFINITIVE");
    }

    @Test
    void requestCancellationRejectsUnknownBriefing() {
        when(retentions.findByBriefingId("missing")).thenReturn(Optional.empty());
        when(drafts.findById("missing")).thenReturn(Optional.empty());

        assertBriefingFailure(
                () -> service.requestCancellation("missing", "Customer requested cancellation",
                        OPERATIONS_ACTOR),
                BriefingException.Code.NOT_FOUND, "Briefing was not found");
    }

    @Test
    void requestCancellationRejectsDisposedAndDeliveredBriefings() {
        when(retentions.findByBriefingId(BRIEFING_ID)).thenReturn(
                Optional.of(disposedRetention()), Optional.of(deliveredRetention()));

        assertBriefingFailure(
                () -> service.requestCancellation(BRIEFING_ID, "Customer requested cancellation",
                        OPERATIONS_ACTOR),
                BriefingException.Code.NOT_FOUND, "Briefing was not found");
        assertRetentionNotEligible(
                () -> service.requestCancellation(BRIEFING_ID, "Customer requested cancellation",
                        OPERATIONS_ACTOR),
                "DELIVERY_ALREADY_RECORDED");
    }

    @Test
    void decideCancellationRejectsUnsupportedDecisionAndMissingOpenRequest() {
        assertBriefingFailure(
                () -> service.decideCancellation(BRIEFING_ID, "MAYBE", "Reviewed by operations",
                        OPERATIONS_ACTOR),
                BriefingException.Code.RETENTION_INVALID, "unsupported cancellation decision");
        verifyNoInteractions(retentions);

        when(retentions.findByBriefingId(BRIEFING_ID)).thenReturn(Optional.of(retention()));
        assertBriefingFailure(
                () -> service.decideCancellation(BRIEFING_ID, "REJECTED", "Reviewed by operations",
                        OPERATIONS_ACTOR),
                BriefingException.Code.RETENTION_INVALID, "cancellation is not under review");
    }

    @Test
    void placeHoldRejectsDisposedOrDisposingRetention() {
        when(retentions.findByBriefingId(BRIEFING_ID)).thenReturn(
                Optional.of(disposedRetention()), Optional.of(disposingRetention()));

        assertRetentionNotEligible(
                () -> service.placeHold(BRIEFING_ID, "Legal dispute", OPERATIONS_ACTOR),
                BriefingRetention.BLOCK_ALREADY_DISPOSED);
        assertRetentionNotEligible(
                () -> service.placeHold(BRIEFING_ID, "Legal dispute", OPERATIONS_ACTOR),
                BriefingRetention.BLOCK_DISPOSAL_PENDING_RETRY);
    }

    @Test
    void releaseHoldWithoutActiveHoldReturnsTheSameRecord() {
        BriefingRetention current = retention();
        when(retentions.findByBriefingId(BRIEFING_ID)).thenReturn(Optional.of(current));

        BriefingRetention released = service.releaseHold(BRIEFING_ID, OPERATIONS_ACTOR);

        assertThat(released).isSameAs(current);
        verify(retentions, never()).update(any(BriefingRetention.class), anyLong());
    }

    @Test
    void purgeRejectsRetentionThatIsNotEligible() {
        when(retentions.findByBriefingId(BRIEFING_ID)).thenReturn(Optional.of(retention()));

        assertRetentionNotEligible(
                () -> service.purge(BRIEFING_ID, "Support period ended", OPERATIONS_ACTOR),
                BriefingRetention.BLOCK_NO_DELIVERY_OR_DEFINITIVE_CANCELLATION);

        verifyNoInteractions(drafts, attachments, storage);
    }

    @Test
    void operationsExposePolicyAndOperationViews() {
        BriefingRetention active = retentionFor("briefing-active");
        BriefingRetention delivered = deliveredRetentionFor("briefing-delivered");
        when(retentions.findAll()).thenReturn(List.of(active, delivered));
        BriefingProperties.Retention policy = new BriefingProperties.Retention();
        policy.setSchedulerEnabled(true);
        when(properties.getRetention()).thenReturn(policy);

        BriefingRetentionService.OperationsReport report = service.operations();

        assertThat(report.policy().supportMonths()).isEqualTo(BriefingRetention.SUPPORT_MONTHS);
        assertThat(report.policy().automaticSchedulerEnabled()).isTrue();
        assertThat(report.operations()).hasSize(2);

        BriefingRetentionService.OperationView activeView = report.operations().get(0);
        assertThat(activeView.status()).isEqualTo(BriefingRetention.ACTIVE);
        assertThat(activeView.deliveryDate()).isNull();
        assertThat(activeView.eligibleNow()).isFalse();
        assertThat(activeView.blockingReasons())
                .containsExactly(BriefingRetention.BLOCK_NO_DELIVERY_OR_DEFINITIVE_CANCELLATION);

        BriefingRetentionService.OperationView deliveredView = report.operations().get(1);
        assertThat(deliveredView.deliveryDate()).isEqualTo(TODAY.toString());
        assertThat(deliveredView.supportEndsOn()).isEqualTo("2027-02-20");
        assertThat(deliveredView.blockingReasons())
                .containsExactly(BriefingRetention.BLOCK_SUPPORT_PERIOD_NOT_FINISHED);
    }

    private static BriefingDraft approvedDraft(String briefingId, String architectId,
                                               LocalDate reviewedOn) {
        return BriefingDraft.empty(briefingId, "charge-" + briefingId, "unit-" + briefingId,
                        "conversation-" + briefingId, "contact-" + briefingId, "DECOR_INTERIORES",
                        "v1", architectId, "Sala", NOW)
                .submitted(NOW)
                .reviewed(BriefingDraft.APPROVED, "reviewer-1", List.of(), List.of(), List.of(),
                        reviewedOn.atStartOfDay(ZoneOffset.UTC).toInstant());
    }

    private static BriefingDraft approvedDraft(LocalDate reviewedOn) {
        return approvedDraft(BRIEFING_ID, ARCHITECT_ID, reviewedOn);
    }

    private static BriefingDraft draftWithoutApproval() {
        return BriefingDraft.empty(BRIEFING_ID, "charge-1", "unit-1", "conversation-1",
                "contact-1", "DECOR_INTERIORES", "v1", ARCHITECT_ID, "Sala", NOW);
    }

    private static BriefingRetention retentionFor(String briefingId) {
        return BriefingRetention.newFor(
                approvedDraft(briefingId, ARCHITECT_ID, TODAY.minusDays(5)), NOW);
    }

    private static BriefingRetention retention() {
        return retentionFor(BRIEFING_ID);
    }

    private static BriefingRetention deliveredRetentionFor(String briefingId) {
        return retentionFor(briefingId).recordDelivery(TODAY, ARCHITECT_ID, NOW, TODAY);
    }

    private static BriefingRetention deliveredRetention() {
        return deliveredRetentionFor(BRIEFING_ID);
    }

    private static BriefingRetention underReviewRetention() {
        return retention().requestCancellation("Customer requested cancellation",
                OPERATIONS_ACTOR, NOW);
    }

    private static BriefingRetention definitiveCancellationRetention() {
        return underReviewRetention().decideCancellation("DEFINITIVE",
                "Cancellation authorized by operations", OPERATIONS_ACTOR, NOW);
    }

    private static BriefingRetention disposingRetention() {
        return definitiveCancellationRetention().beginDisposal(OPERATIONS_ACTOR,
                "Definitive cancellation authorized", NOW, TODAY);
    }

    private static BriefingRetention disposedRetention() {
        return disposingRetention().disposed(OPERATIONS_ACTOR, NOW, 1, 1);
    }

    private static void assertBriefingFailure(ThrowingCallable call,
                                              BriefingException.Code code, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BriefingException.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure.getMessage()).isEqualTo(message);
        });
    }

    private static void assertRetentionNotEligible(ThrowingCallable call, String... details) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BriefingException.class, failure -> {
            assertThat(failure.code()).isEqualTo(BriefingException.Code.RETENTION_NOT_ELIGIBLE);
            assertThat(failure.getMessage())
                    .isEqualTo("The briefing retention operation is not eligible");
            assertThat(failure.details()).containsExactly(details);
        });
    }
}
