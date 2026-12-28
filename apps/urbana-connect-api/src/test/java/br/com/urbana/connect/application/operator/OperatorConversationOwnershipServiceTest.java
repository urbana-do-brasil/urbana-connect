package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.reception.model.CommercialStage;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OperatorConversationOwnershipServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final OperatorIdentity.Principal ACTOR =
            new OperatorIdentity.Principal("operator-a", "Atendente A", "a@example.test", "ATTENDANT");

    @Test
    void rejectsBlankActorAndContact() {
        OperatorConversationOwnershipService service = new OperatorConversationOwnershipService(
                mock(ReceptionConversationGateway.class), mock(HumanAttendanceGateway.class), null);

        assertThatThrownBy(() -> service.assume("contact-1",
                new OperatorIdentity.Principal(" ", "Sem id", "x@example.test", "ATTENDANT")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.assume(" ", ACTOR))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rethrowsLookupClaimAndReadFailuresWithAudit() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationOwnershipService service =
                new OperatorConversationOwnershipService(conversations, attendance, CLOCK);

        doThrow(new IllegalStateException("lookup down")).when(conversations).findByContactId("contact-1");
        assertThatThrownBy(() -> service.assume("contact-1", ACTOR))
                .isInstanceOf(IllegalStateException.class);

        doReturn(Optional.of(humanConversation())).when(conversations).findByContactId("contact-1");
        when(attendance.claim(any())).thenThrow(new IllegalStateException("claim down"));
        assertThatThrownBy(() -> service.assume("contact-1", ACTOR))
                .isInstanceOf(IllegalStateException.class);

        doReturn(false).when(attendance).claim(any());
        doThrow(new IllegalStateException("read down")).when(attendance).findByConversationId("conv-1");
        assertThatThrownBy(() -> service.assume("contact-1", ACTOR))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void returnsIdempotentReceiptForTheSameOperatorAndConflictsForAnyOtherState() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        HumanAttendanceGateway attendance = mock(HumanAttendanceGateway.class);
        OperatorConversationOwnershipService service =
                new OperatorConversationOwnershipService(conversations, attendance, CLOCK);
        when(conversations.findByContactId("contact-1")).thenReturn(Optional.of(humanConversation()));
        when(attendance.claim(any())).thenReturn(false);
        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", ACTOR.id(), NOW)));

        var duplicate = service.assume("contact-1", ACTOR);
        assertThat(duplicate.duplicate()).isTrue();
        assertThat(duplicate.assumedAt()).isEqualTo(NOW);

        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.of(
                HumanAttendance.assumedBy("conv-1", "operator-b", NOW)));
        assertThatThrownBy(() -> service.assume("contact-1", ACTOR))
                .isInstanceOfSatisfying(OperatorPanelException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorPanelException.Code.ALREADY_ASSUMED));

        when(attendance.findByConversationId("conv-1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.assume("contact-1", ACTOR))
                .isInstanceOfSatisfying(OperatorPanelException.class, failure ->
                        assertThat(failure.code()).isEqualTo(OperatorPanelException.Code.ALREADY_ASSUMED));
    }

    private static ReceptionConversation humanConversation() {
        return new ReceptionConversation("conv-1", "contact-1", ReceptionMode.HUMAN,
                CommercialStage.ICP, "DECOR", TermsStatus.NOT_PRESENTED, PaymentStatus.NOT_STARTED,
                "handoff", NOW, NOW, 1);
    }
}
