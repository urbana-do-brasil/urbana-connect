package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.funds.AiFundsHandoff;
import br.com.urbana.connect.application.reception.tools.StatefulDomainToolService;
import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTurnGateway;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HandoffConfirmationTest {
    private static final Instant NOW = Instant.parse("2026-12-14T12:00:00Z");

    @Test
    void transcriptAcknowledgementIsSeparateFromDeliveredConfirmationAndFailureStaysRetryable() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionConversation human = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW.plusSeconds(1));
        when(conversations.findByContactId("poc:ana")).thenReturn(Optional.of(human));
        InMemoryHandoffConfirmationGateway confirmations = new InMemoryHandoffConfirmationGateway();
        ReceptionOrchestrator orchestrator = orchestrator(conversations, confirmations);
        orchestrator.ensureHandoffConfirmation(human);

        HandoffConfirmation first = orchestrator.pendingHandoffConfirmation("poc:ana").orElseThrow();
        assertThat(first.text()).isEqualTo(StatefulDomainToolService.HUMAN_HANDOFF_ACK);
        assertThat(first.delivered()).isFalse();
        assertThat(orchestrator.pendingHandoffConfirmation("poc:ana").orElseThrow().id())
                .isEqualTo(first.id());

        orchestrator.markHandoffConfirmationFailed(first, new IllegalStateException("provider down"));
        HandoffConfirmation retried = orchestrator.pendingHandoffConfirmation("poc:ana").orElseThrow();
        assertThat(retried.attempts()).isEqualTo(1);
        assertThat(retried.delivered()).isFalse();

        orchestrator.markHandoffConfirmationSent(retried);
        assertThat(orchestrator.pendingHandoffConfirmation("poc:ana")).isEmpty();
        assertThat(confirmations.findById(first.id()).orElseThrow().attempts()).isEqualTo(2);
        assertThat(confirmations.findById(first.id()).orElseThrow().delivered()).isTrue();
    }

    @Test
    void confirmationTextExplainsWhoRespondsChannelAndOrderStateWithoutDeadline() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionConversation human = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .requestHumanHandoff("comprovante de pagamento aguardando validação da arquiteta",
                        NOW.plusSeconds(1));
        when(conversations.findByContactId("poc:ana")).thenReturn(Optional.of(human));
        ReceptionOrchestrator orchestrator = orchestrator(conversations, new InMemoryHandoffConfirmationGateway());
        orchestrator.ensureHandoffConfirmation(human);

        HandoffConfirmation confirmation = orchestrator.pendingHandoffConfirmation("poc:ana").orElseThrow();

        assertThat(confirmation.text())
                .isEqualTo(StatefulDomainToolService.PAYMENT_PROOF_HANDOFF_ACK)
                .contains("arquiteta", "neste mesmo WhatsApp", "pedido segue como estava",
                        "nenhuma nova cobrança");
    }

    @Test
    void missingBalanceHandoffPreservesCustomerSilence() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionConversation human = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .requestHumanHandoff(AiFundsHandoff.REASON, NOW.plusSeconds(1));
        when(conversations.findByContactId("poc:ana")).thenReturn(Optional.of(human));
        ReceptionOrchestrator orchestrator = orchestrator(conversations, new InMemoryHandoffConfirmationGateway());
        orchestrator.ensureHandoffConfirmation(human);

        assertThat(orchestrator.pendingHandoffConfirmation("poc:ana")).isEmpty();
    }

    @Test
    void preexistingHumanConversationWithoutATransitionRecordStaysSilent() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionConversation human = ReceptionConversation.start("conversation-old", "poc:ana", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW.plusSeconds(1));
        when(conversations.findByContactId("poc:ana")).thenReturn(Optional.of(human));
        ReceptionOrchestrator orchestrator = orchestrator(conversations, new InMemoryHandoffConfirmationGateway());

        assertThat(orchestrator.pendingHandoffConfirmation("poc:ana")).isEmpty();
    }

    private static ReceptionOrchestrator orchestrator(ReceptionConversationGateway conversations,
                                                       InMemoryHandoffConfirmationGateway confirmations) {
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                mock(HermesSessionService.class), conversations, mock(CustomerFactGateway.class),
                mock(ReceptionTranscriptGateway.class), mock(ReceptionTurnGateway.class),
                new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setHandoffConfirmationGateway(confirmations);
        return orchestrator;
    }
}
