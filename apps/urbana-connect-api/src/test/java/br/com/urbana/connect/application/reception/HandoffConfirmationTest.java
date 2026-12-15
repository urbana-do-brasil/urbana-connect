package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.funds.AiFundsHandoff;
import br.com.urbana.connect.application.reception.tools.StatefulDomainToolService;
import br.com.urbana.connect.domain.reception.model.AgentSessionLink;
import br.com.urbana.connect.domain.reception.model.CommercialStage;
import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ReceptionTurn;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTurnGateway;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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

        HandoffConfirmation first = orchestrator.claimHandoffConfirmation("poc:ana").orElseThrow();
        assertThat(first.text()).isEqualTo(StatefulDomainToolService.HUMAN_HANDOFF_ACK);
        assertThat(first.delivered()).isFalse();
        assertThat(orchestrator.claimHandoffConfirmation("poc:ana")).isEmpty();

        orchestrator.markHandoffConfirmationFailed(first, new IllegalStateException("provider down"));
        HandoffConfirmation retried = orchestrator.claimHandoffConfirmation("poc:ana").orElseThrow();
        assertThat(retried.attempts()).isEqualTo(1);
        assertThat(retried.delivered()).isFalse();

        orchestrator.markHandoffConfirmationSent(retried);
        assertThat(orchestrator.claimHandoffConfirmation("poc:ana")).isEmpty();
        assertThat(orchestrator.pendingHandoffConfirmation("poc:ana")).isEmpty();
        assertThat(confirmations.findById(first.id()).orElseThrow().attempts()).isEqualTo(2);
        assertThat(confirmations.findById(first.id()).orElseThrow().delivered()).isTrue();
    }

    @Test
    void freeTextReasonMentioningComprovanteKeepsTheGeneralConfirmation() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionConversation human = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .requestHumanHandoff("cliente não conseguiu enviar o comprovante", NOW.plusSeconds(1));
        when(conversations.findByContactId("poc:ana")).thenReturn(Optional.of(human));
        ReceptionOrchestrator orchestrator = orchestrator(conversations, new InMemoryHandoffConfirmationGateway());
        orchestrator.ensureHandoffConfirmation(human);

        HandoffConfirmation confirmation = orchestrator.claimHandoffConfirmation("poc:ana").orElseThrow();

        assertThat(confirmation.text()).isEqualTo(StatefulDomainToolService.HUMAN_HANDOFF_ACK)
                .doesNotContain("Recebi o comprovante");
    }

    @Test
    void proofHandoffUsesTheSpecificTextOnlyWhenTheReceiptEventIsProcessed() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        CustomerFactGateway facts = mock(CustomerFactGateway.class);
        ReceptionTranscriptGateway transcript = mock(ReceptionTranscriptGateway.class);
        ReceptionTurnGateway turns = mock(ReceptionTurnGateway.class);
        HermesSessionService hermes = mock(HermesSessionService.class);
        ReceptionConversation prepared = new ReceptionConversation("conversation-proof", "poc:ana",
                ReceptionMode.AI, CommercialStage.PAYMENT, "DECOR_INTERIORES", TermsStatus.ACCEPTED,
                PaymentStatus.PREPARED, null, NOW, NOW, 4);
        ReceptionConversation human = prepared.requestHumanHandoff(
                "comprovante de pagamento aguardando validação da arquiteta", NOW);
        java.util.concurrent.atomic.AtomicReference<ReceptionConversation> stored =
                new java.util.concurrent.atomic.AtomicReference<>(prepared);
        when(conversations.findByContactId("poc:ana"))
                .thenAnswer(call -> Optional.of(stored.get()));
        when(conversations.save(any(ReceptionConversation.class))).thenAnswer(call -> {
            ReceptionConversation saved = call.getArgument(0);
            stored.set(saved);
            return saved;
        });
        when(facts.findCurrentByContactId(any(), any())).thenReturn(List.of());
        when(transcript.findByEventId("proof-event")).thenReturn(Optional.empty());
        when(transcript.appendIfAbsent(any())).thenReturn(true);
        when(turns.save(any(ReceptionTurn.class))).thenAnswer(call -> call.getArgument(0));
        when(hermes.resolve("poc:ana")).thenReturn(new HermesSessionService.SessionResolution(
                "session-1", false, false, AgentSessionLink.active("poc:ana", "session-1", NOW)));
        InMemoryHandoffConfirmationGateway confirmations = new InMemoryHandoffConfirmationGateway();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(hermes, conversations, facts, transcript,
                turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setHandoffConfirmationGateway(confirmations);

        orchestrator.process(new InboundConversationEvent("proof-event", "poc:ana",
                ReceptionMessageType.PAYMENT_PROOF, null, null, "poc/comprovante.png", null, NOW, "wamid-proof"));

        HandoffConfirmation confirmation = orchestrator.claimHandoffConfirmation("poc:ana").orElseThrow();
        assertThat(confirmation.text())
                .isEqualTo(StatefulDomainToolService.PAYMENT_PROOF_HANDOFF_ACK)
                .contains("Recebi o comprovante", "arquiteta", "neste mesmo WhatsApp",
                        "pedido segue como estava", "nenhuma nova cobrança");
    }

    @Test
    void concurrentClaimAttemptsLetOnlyOneSenderWin() throws Exception {
        InMemoryHandoffConfirmationGateway confirmations = new InMemoryHandoffConfirmationGateway();
        confirmations.createIfAbsent(HandoffConfirmation.pending(
                "ack", "handoff", "conversation", "contact", "Mensagem", NOW));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Optional<HandoffConfirmation>>> futures = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                futures.add(pool.submit(() -> {
                    start.await(2, TimeUnit.SECONDS);
                    return confirmations.claimIfPending("ack", NOW.plusSeconds(1));
                }));
            }
            start.countDown();
            long winners = futures.stream().map(HandoffConfirmationTest::result).filter(Optional::isPresent).count();
            assertThat(winners).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void gatewayIgnoresSentOrUnclaimedTransitionsAndUnknownIdentifiers() {
        InMemoryHandoffConfirmationGateway confirmations = new InMemoryHandoffConfirmationGateway();
        assertThat(confirmations.findById("missing")).isEmpty();
        assertThat(confirmations.claimIfPending("missing", NOW)).isEmpty();
        assertThat(confirmations.markSentIfClaimed("missing", NOW)).isEmpty();
        assertThat(confirmations.markAttemptFailedIfClaimed("missing", NOW)).isEmpty();

        HandoffConfirmation pending = HandoffConfirmation.pending(
                "ack", "handoff", "conversation", "contact", "Mensagem", NOW);
        confirmations.createIfAbsent(pending);
        assertThat(confirmations.markSentIfClaimed("ack", NOW)).isEmpty()
                .as("an unclaimed confirmation cannot be marked sent by a different sender");
        assertThat(confirmations.markAttemptFailedIfClaimed("ack", NOW)).isEmpty();

        HandoffConfirmation sent = confirmations.markSentIfClaimed(
                confirmations.claimIfPending("ack", NOW).orElseThrow().id(), NOW.plusSeconds(1)).orElseThrow();
        assertThat(sent.delivered()).isTrue();
        assertThat(confirmations.markAttemptFailedIfClaimed("ack", NOW.plusSeconds(2))).isEmpty();
        assertThat(confirmations.markSentIfClaimed("ack", NOW.plusSeconds(3))).contains(sent);
        assertThat(confirmations.claimIfPending("ack", NOW.plusSeconds(4))).isEmpty();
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
        assertThat(orchestrator.claimHandoffConfirmation("poc:ana")).isEmpty();
    }

    @Test
    void preexistingHumanConversationWithoutATransitionRecordStaysSilent() {
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        ReceptionConversation human = ReceptionConversation.start("conversation-old", "poc:ana", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW.plusSeconds(1));
        when(conversations.findByContactId("poc:ana")).thenReturn(Optional.of(human));
        ReceptionOrchestrator orchestrator = orchestrator(conversations, new InMemoryHandoffConfirmationGateway());

        assertThat(orchestrator.pendingHandoffConfirmation("poc:ana")).isEmpty();
        assertThat(orchestrator.claimHandoffConfirmation("poc:ana")).isEmpty();
    }

    private static Optional<HandoffConfirmation> result(
            Future<Optional<HandoffConfirmation>> future) {
        try {
            return future.get(2, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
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
