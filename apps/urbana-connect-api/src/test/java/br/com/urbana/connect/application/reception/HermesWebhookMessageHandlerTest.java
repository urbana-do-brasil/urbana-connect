package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.conversation.InboundWhatsAppMessage;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.AgentNextAction;
import br.com.urbana.connect.domain.reception.model.AgentOutput;
import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HermesWebhookMessageHandlerTest {
    private static final Instant RECEIVED_AT = Instant.parse("2026-08-11T12:00:00Z");

    @Mock
    private ReceptionOrchestrator orchestrator;

    @Mock
    private WhatsAppMessageGateway whatsapp;

    @Mock
    private ChannelAddressGateway addresses;

    private HermesWebhookMessageHandler handler;

    @BeforeEach
    void setUp() {
        handler = new HermesWebhookMessageHandler(orchestrator, whatsapp);
    }

    @Test
    void sendsTheExactHermesTextThroughWhatsAppAfterCanonicalProcessing() {
        String exactReply = "  Retorno do Hermes: acentuação, pontuação!\nsegunda linha  ";
        InboundWhatsAppMessage message = new InboundWhatsAppMessage(
                "5511999999999", "Quero conhecer os serviços", "", "", "text", "wamid-1");
        AgentOutput output = new AgentOutput(exactReply, AgentNextAction.NONE);
        when(orchestrator.process(any())).thenReturn(receipt(
                "wamid-1", "correlation-1", ReceptionOrchestrator.TurnStatus.COMPLETED, output));

        handler.handle(message, RECEIVED_AT);

        ArgumentCaptor<InboundConversationEvent> eventCaptor =
                ArgumentCaptor.forClass(InboundConversationEvent.class);
        verify(orchestrator).process(eventCaptor.capture());
        InboundConversationEvent event = eventCaptor.getValue();
        assertThat(event.eventId()).isEqualTo("wamid-1");
        assertThat(event.contactId()).startsWith("wa:").doesNotContain("5511999999999");
        assertThat(event.type()).isEqualTo(ReceptionMessageType.TEXT);
        assertThat(event.text()).isEqualTo("Quero conhecer os serviços");
        assertThat(event.providerMessageId()).isEqualTo("wamid-1");
        verify(whatsapp).sendTextMessage("5511999999999", exactReply);
    }

    @Test
    void remembersTheOriginatingChannelAddressForTheAuthorizedOperatorTransport() {
        InboundWhatsAppMessage message = new InboundWhatsAppMessage(
                "5511999999999", "Quero falar com a arquiteta", "", "", "text", "wamid-address");
        when(orchestrator.process(any())).thenReturn(receipt(
                "wamid-address", "correlation-address", ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN, null));
        handler = new HermesWebhookMessageHandler(orchestrator, whatsapp, addresses);

        handler.handle(message, RECEIVED_AT);

        ArgumentCaptor<InboundConversationEvent> eventCaptor =
                ArgumentCaptor.forClass(InboundConversationEvent.class);
        verify(orchestrator).process(eventCaptor.capture());
        verify(addresses).remember(eventCaptor.getValue().contactId(), "5511999999999");
        verify(whatsapp, never()).sendTextMessage(any(), any());
    }

    @Test
    void doesNotSendWhenTheTurnIsDuplicate() {
        AgentOutput output = new AgentOutput("resposta já persistida", AgentNextAction.NONE);
        when(orchestrator.process(any())).thenReturn(receipt(
                "wamid-2", "correlation-2", ReceptionOrchestrator.TurnStatus.DUPLICATE, output));

        handler.handle(new InboundWhatsAppMessage(
                "5511888888888", "mensagem repetida", "", "", "text", "wamid-2"), RECEIVED_AT);

        verify(whatsapp, never()).sendTextMessage(any(), any());
    }

    @Test
    void doesNotSendWhenTheTurnIsInconclusiveOrFailed() {
        when(orchestrator.process(any())).thenReturn(receipt(
                "wamid-3", "correlation-3", ReceptionOrchestrator.TurnStatus.RECONCILING, null));

        handler.handle(new InboundWhatsAppMessage(
                "5511777777777", "mensagem ambígua", "", "", "text", "wamid-3"), RECEIVED_AT);

        verify(whatsapp, never()).sendTextMessage(any(), any());
    }

    @Test
    void sendsTheHandoffConfirmationOnceAndMarksTheSeparateDeliveryState() {
        InboundWhatsAppMessage message = new InboundWhatsAppMessage(
                "5511999999999", "quero falar com a arquiteta", "", "", "text", "wamid-handoff");
        HandoffConfirmation confirmation = confirmation("handoff-a");
        when(orchestrator.process(any())).thenReturn(
                receipt("wamid-handoff", "correlation-handoff",
                        ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN, null),
                receipt("wamid-handoff", "correlation-handoff",
                        ReceptionOrchestrator.TurnStatus.DUPLICATE, null));
        when(orchestrator.claimHandoffConfirmation(anyString()))
                .thenReturn(Optional.of(confirmation), Optional.empty());

        handler.handle(message, RECEIVED_AT);
        handler.handle(message, RECEIVED_AT);

        verify(whatsapp).sendTextMessage("5511999999999", confirmation.text());
        verify(orchestrator).markHandoffConfirmationSent(confirmation);
        verify(orchestrator, never()).markHandoffConfirmationFailed(any(), any());
    }

    @Test
    void doesNotSendWhenAnotherWebhookAlreadyClaimedTheConfirmation() {
        InboundWhatsAppMessage message = new InboundWhatsAppMessage(
                "5511999999999", "quero falar com a arquiteta", "", "", "text", "wamid-claimed");
        when(orchestrator.process(any())).thenReturn(
                receipt("wamid-claimed", "correlation-claimed",
                        ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN, null));
        when(orchestrator.claimHandoffConfirmation(anyString())).thenReturn(Optional.empty());

        handler.handle(message, RECEIVED_AT);

        verify(whatsapp, never()).sendTextMessage(any(), any());
        verify(orchestrator, never()).markHandoffConfirmationSent(any());
        verify(orchestrator, never()).markHandoffConfirmationFailed(any(), any());
    }

    @Test
    void aFailedHandoffConfirmationCanBeRetriedWithoutDuplicatingTheSuccessfulSend() {
        InboundWhatsAppMessage message = new InboundWhatsAppMessage(
                "5511999999999", "quero falar com a arquiteta", "", "", "text", "wamid-fail");
        HandoffConfirmation confirmation = confirmation("handoff-b");
        when(orchestrator.process(any())).thenReturn(
                receipt("wamid-fail", "correlation-fail",
                        ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN, null),
                receipt("wamid-fail", "correlation-fail",
                        ReceptionOrchestrator.TurnStatus.DUPLICATE, null));
        when(orchestrator.claimHandoffConfirmation(anyString()))
                .thenReturn(Optional.of(confirmation), Optional.of(confirmation), Optional.empty());
        doThrow(new IllegalStateException("provider unavailable"))
                .doNothing()
                .when(whatsapp).sendTextMessage("5511999999999", confirmation.text());

        assertThatThrownBy(() -> handler.handle(message, RECEIVED_AT))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("provider");
        handler.handle(message, RECEIVED_AT);

        verify(orchestrator).markHandoffConfirmationFailed(any(HandoffConfirmation.class), any(RuntimeException.class));
        verify(orchestrator).markHandoffConfirmationSent(confirmation);
    }

    @Test
    void aPersistenceFailureAfterSendingRetriesOnlyTheWriteAndKeepsTheClaim() {
        InboundWhatsAppMessage message = new InboundWhatsAppMessage(
                "5511999999999", "quero falar com a arquiteta", "", "", "text", "wamid-write");
        HandoffConfirmation confirmation = confirmation("handoff-write");
        when(orchestrator.process(any())).thenReturn(
                receipt("wamid-write", "correlation-write",
                        ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN, null),
                receipt("wamid-write", "correlation-write",
                        ReceptionOrchestrator.TurnStatus.DUPLICATE, null));
        when(orchestrator.claimHandoffConfirmation(anyString()))
                .thenReturn(Optional.of(confirmation), Optional.empty());
        doThrow(new IllegalStateException("write failed"))
                .doNothing()
                .when(orchestrator).markHandoffConfirmationSent(confirmation);

        handler.handle(message, RECEIVED_AT);
        handler.handle(message, RECEIVED_AT);

        verify(whatsapp, times(1)).sendTextMessage("5511999999999", confirmation.text());
        verify(orchestrator, times(2)).markHandoffConfirmationSent(confirmation);
        verify(orchestrator, never()).markHandoffConfirmationFailed(any(), any());
    }

    @Test
    void aPermanentPersistenceFailureNeverReleasesTheClaimForAnotherSend() {
        InboundWhatsAppMessage message = new InboundWhatsAppMessage(
                "5511999999999", "quero falar com a arquiteta", "", "", "text", "wamid-permanent");
        HandoffConfirmation confirmation = confirmation("handoff-permanent");
        when(orchestrator.process(any())).thenReturn(
                receipt("wamid-permanent", "correlation-permanent",
                        ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN, null),
                receipt("wamid-permanent", "correlation-permanent",
                        ReceptionOrchestrator.TurnStatus.DUPLICATE, null));
        when(orchestrator.claimHandoffConfirmation(anyString()))
                .thenReturn(Optional.of(confirmation), Optional.empty());
        doThrow(new IllegalStateException("database unavailable"))
                .when(orchestrator).markHandoffConfirmationSent(confirmation);

        assertThatThrownBy(() -> handler.handle(message, RECEIVED_AT))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("database");
        handler.handle(message, RECEIVED_AT);

        verify(whatsapp, times(1)).sendTextMessage("5511999999999", confirmation.text());
        verify(orchestrator, times(2)).markHandoffConfirmationSent(confirmation);
        verify(orchestrator, never()).markHandoffConfirmationFailed(any(), any());
    }

    @Test
    void aPaymentProofWebhookIsProcessedAndReceivesTheSpecificConfirmation() {
        InboundWhatsAppMessage message = new InboundWhatsAppMessage(
                "5511999999999", "", "", "", "payment_proof", "wamid-proof");
        HandoffConfirmation confirmation = HandoffConfirmation.pending(
                "confirmation-proof", "handoff-proof", "conversation-1", "wa:5511999999999",
                "Recebi o comprovante. Encaminhei sua conversa para a arquiteta.", RECEIVED_AT);
        when(orchestrator.process(any())).thenReturn(
                receipt("wamid-proof", "correlation-proof",
                        ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN, null));
        when(orchestrator.claimHandoffConfirmation(anyString())).thenReturn(Optional.of(confirmation));

        handler.handle(message, RECEIVED_AT);

        ArgumentCaptor<InboundConversationEvent> eventCaptor =
                ArgumentCaptor.forClass(InboundConversationEvent.class);
        verify(orchestrator).process(eventCaptor.capture());
        assertThat(eventCaptor.getValue().type()).isEqualTo(ReceptionMessageType.PAYMENT_PROOF);
        assertThat(eventCaptor.getValue().isPaymentProof()).isTrue();
        verify(whatsapp).sendTextMessage("5511999999999", confirmation.text());
    }

    private static HandoffConfirmation confirmation(String handoffId) {
        return HandoffConfirmation.pending("confirmation-" + handoffId, handoffId,
                "conversation-1", "wa:5511999999999",
                "Encaminhei sua conversa para a arquiteta. Ela continua o atendimento por aqui, "
                        + "neste mesmo WhatsApp. O pedido segue como estava e nenhuma nova cobrança foi feita.",
                RECEIVED_AT);
    }

    private static ReceptionOrchestrator.TurnReceipt receipt(
            String eventId, String correlationId, ReceptionOrchestrator.TurnStatus status, AgentOutput output) {
        return new ReceptionOrchestrator.TurnReceipt(eventId, correlationId, status, output, null);
    }
}
