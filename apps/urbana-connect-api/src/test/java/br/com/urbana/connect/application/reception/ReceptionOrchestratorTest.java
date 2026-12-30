package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesSessionsException;
import br.com.urbana.connect.domain.reception.model.AgentUsage;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLease;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLeaseStatus;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.DomainToolInvocation;
import br.com.urbana.connect.domain.reception.model.DomainToolInvocationStatus;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionTurn;
import br.com.urbana.connect.domain.reception.model.ReceptionTurnStatus;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionEventIds;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.model.CommercialStage;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.application.operator.WindowGuardedResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.AgentSessionLinkGateway;
import br.com.urbana.connect.domain.reception.port.out.ActiveTurnLeaseGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.model.AgentSessionLink;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.DomainToolInvocationGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway.HermesHistorySnapshot;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTurnGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.application.notice.NoticePreferenceService;
import br.com.urbana.connect.application.payment.BriefingLinkDeliveryService;
import br.com.urbana.connect.application.payment.PaymentProperties;
import br.com.urbana.connect.application.scheduling.SchedulingHandoffLookup;
import br.com.urbana.connect.application.scheduling.SchedulingHandoffService;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.funds.model.AiFundsState;
import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class ReceptionOrchestratorTest {
    private static final Instant NOW = Instant.parse("2026-08-05T12:00:00Z");

    @Test
    void retriesRejectedSessionCreationOnceAndProcessesConcurrentRedeliveryOnlyOnce() throws Exception {
        FakeSessions sessions = new FakeSessions("Vamos falar sobre a sala.") {
            @Override public String createSession(String contactId) {
                if (++createdSessions == 1) throw HermesSessionsException.fromStatus(409, "title occupied");
                return "new-session";
            }
            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                assertThat(sessionId).isEqualTo("new-session");
                assertThat(request.input()).isEqualTo("Quero pintar a sala");
                return super.chat(sessionId, request);
            }
        };
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionOrchestrator orchestrator = firstContact(sessions, new MemoryConversation(), transcript);
        InboundConversationEvent event = firstEvent();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> orchestrator.process(event));
            var b = executor.submit(() -> orchestrator.process(event));
            assertThat(List.of(a.get(5, TimeUnit.SECONDS).status(), b.get(5, TimeUnit.SECONDS).status()))
                    .containsExactlyInAnyOrder(ReceptionOrchestrator.TurnStatus.COMPLETED,
                            ReceptionOrchestrator.TurnStatus.DUPLICATE);
        }
        assertThat(sessions.createdSessions).isEqualTo(2);
        assertThat(sessions.chatCalls).isOne();
        assertThat(transcript.messages).hasSize(2);
    }

    @Test
    void uncertainSessionCreationGivesRecoveryAdviceWithoutReplayingOrReconcilingAnUnsentChat() {
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                throw HermesSessionsException.fromTransport(new java.net.SocketTimeoutException());
            }
        };
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionOrchestrator orchestrator = firstContact(sessions, new MemoryConversation(), transcript);
        var receipt = orchestrator.process(firstEvent());
        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message()).contains("reenvie", "aqui");
        assertThat(orchestrator.process(firstEvent()).status()).isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        assertThat(sessions.createdSessions).isOne();
        assertThat(sessions.chatCalls).isZero();
        assertThat(transcript.messages).hasSize(2);
    }

    @Test
    void humanTakeoverWhileCreatingSessionPreventsRetryAndAutomatedReply() {
        MemoryConversation conversations = new MemoryConversation();
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                conversations.save(conversations.value.requestHumanHandoff("ajuda", NOW));
                throw HermesSessionsException.preDispatch("unreachable");
            }
        };
        MemoryTranscript transcript = new MemoryTranscript();
        var receipt = firstContact(sessions, conversations, transcript).process(firstEvent());
        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(receipt.output()).isNull();
        assertThat(sessions.createdSessions).isOne();
        assertThat(sessions.chatCalls).isZero();
        assertThat(transcript.messages).hasSize(1);
    }

    @Test
    void exhaustedConnectionRetryPromptsOnceWithoutDispatch() {
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                throw HermesSessionsException.fromTransport(new java.net.ConnectException());
            }
        };
        var orchestrator = firstContact(sessions, new MemoryConversation(), new MemoryTranscript());
        assertThat(orchestrator.process(firstEvent()).output().message()).contains("reenvie");
        assertThat(orchestrator.process(firstEvent()).status()).isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        assertThat(sessions.createdSessions).isEqualTo(2);
        assertThat(sessions.chatCalls).isZero();
    }

    @Test
    void successfulRetryDoesNotDispatchIfHumanTookOverDuringSessionCreation() {
        MemoryConversation conversations = new MemoryConversation();
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                if (++createdSessions == 1) throw HermesSessionsException.preDispatch("unreachable");
                conversations.save(conversations.value.requestHumanHandoff("ajuda", NOW));
                return "session-1";
            }
        };
        var receipt = firstContact(sessions, conversations, new MemoryTranscript()).process(firstEvent());
        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(sessions.chatCalls).isZero();
    }

    private static ReceptionOrchestrator firstContact(FakeSessions sessions, MemoryConversation conversations,
                                                       MemoryTranscript transcript) {
        return new ReceptionOrchestrator(new HermesSessionService(sessions, new MemoryLinks()), conversations,
                new MemoryFacts(), transcript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
    }

    private static InboundConversationEvent firstEvent() {
        return new InboundConversationEvent("first", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT, "Quero pintar a sala", NOW);
    }

    @Test
    void retriesTitleConflictRejectedBeforeDispatchOnceAndKeepsTheOriginalTurn() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                if (++createdSessions == 1) {
                    throw HermesSessionsException.fromStatus(400, "invalid_title");
                }
                return "new-session";
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                assertThat(sessionId).isEqualTo("new-session");
                assertThat(request.input()).isEqualTo("Quero pintar a sala");
                return new HermesChatResult(sessionId, sessionId,
                        "{\"message\":\"atendida\",\"nextAction\":\"AWAIT_CUSTOMER\"}", AgentUsage.empty(), Map.of());
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(sessions.createdSessions).isEqualTo(2);
        assertThat(sessions.chatCalls).isOne();
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(message -> assertThat(message.text()).contains("atendida"));
    }

    @Test
    void guidesWhenLostSessionReplacementCannotBeCreatedInsteadOfReconcilingAnUnsentChat() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLinks links = new MemoryLinks();
        links.value = AgentSessionLink.active("poc:ana", "lost-session", NOW);
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                throw HermesSessionsException.fromTransport(new java.net.SocketTimeoutException());
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                assertThat(sessionId).isEqualTo("lost-session");
                throw HermesSessionsException.fromStatus(404, "session missing");
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, links), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message()).contains("reenvie");
        assertThat(sessions.chatCalls).isOne();
        assertThat(sessions.createdSessions).isOne();
        assertThat(transcript.messages).extracting(ReceptionMessage::direction)
                .containsExactlyInAnyOrder(ReceptionMessageDirection.INBOUND, ReceptionMessageDirection.OUTBOUND);
        assertThat(turns.values.values()).singleElement().satisfies(turn -> {
            assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.COMPLETED);
            assertThat(turn.hermesSessionId()).isEqualTo("lost-session");
        });
        assertThat(orchestrator.process(firstEvent()).status())
                .isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        assertThat(sessions.chatCalls).isOne();
    }

    @Test
    void replaysOriginalTurnOnceOnReplacementSessionAndKeepsActiveLinkConsistent() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLinks links = new MemoryLinks();
        links.value = AgentSessionLink.active("poc:ana", "lost-session", NOW);
        List<String> chatSessions = new ArrayList<>();
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                return "replacement-session";
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                chatSessions.add(sessionId);
                if ("lost-session".equals(sessionId)) {
                    throw HermesSessionsException.fromStatus(404, "session missing");
                }
                assertThat(sessionId).isEqualTo("replacement-session");
                assertThat(request.input()).isEqualTo("Quero pintar a sala");
                return new HermesChatResult("replacement-session", "replacement-session",
                        "{\"message\":\"retomada\",\"nextAction\":\"AWAIT_CUSTOMER\"}", AgentUsage.empty(), Map.of());
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, links), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(chatSessions).containsExactly("lost-session", "replacement-session");
        assertThat(links.value.hermesSessionId()).isEqualTo("replacement-session");
        assertThat(turns.values.values()).singleElement().satisfies(turn -> {
            assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.COMPLETED);
            assertThat(turn.hermesSessionId()).isEqualTo("replacement-session");
        });
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(message -> assertThat(message.text()).contains("retomada"));
    }

    @Test
    void ambiguousChatAfterLostSessionRecoveryRebindsAndReconcilesOnReplacementSession() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLinks links = new MemoryLinks();
        links.value = AgentSessionLink.active("poc:ana", "lost-session", NOW);
        FakeSessions sessions = new FakeSessions("unused") {
            int replacementSnapshots;

            @Override public String createSession(String contactId) {
                createdSessions++;
                return "replacement-session";
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                if ("lost-session".equals(sessionId)) {
                    throw HermesSessionsException.fromStatus(404, "session missing");
                }
                assertThat(sessionId).isEqualTo("replacement-session");
                throw HermesSessionsException.ambiguous("timeout after dispatch");
            }

            @Override public HermesHistorySnapshot historySnapshot(String sessionId) {
                if ("lost-session".equals(sessionId)) {
                    return new HermesHistorySnapshot("old-before", List.of(
                            new HermesHistoryMessage("user", "histórico antigo")));
                }
                if (replacementSnapshots++ == 0) {
                    return new HermesHistorySnapshot("replacement-before", List.of());
                }
                return new HermesHistorySnapshot("replacement-after", List.of(
                        new HermesHistoryMessage("user", "Quero pintar a sala"),
                        new HermesHistoryMessage("assistant",
                                "{\"message\":\"resposta recuperada\",\"nextAction\":\"AWAIT_CUSTOMER\"}")));
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, links), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
        assertThat(receipt.output()).isNull();
        assertThat(sessions.chatCalls).isEqualTo(2);
        ReceptionTurn pending = turns.values.values().stream().findFirst().orElseThrow();
        assertThat(pending.status()).isEqualTo(ReceptionTurnStatus.RECONCILING);
        assertThat(pending.hermesSessionId()).isEqualTo("replacement-session");
        assertThat(pending.historyCheckpoint()).isEqualTo("replacement-before|0");
        assertThat(links.value.hermesSessionId()).isEqualTo("replacement-session");
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND).isEmpty();

        ReceptionTurnReconciliationService reconciliation = new ReceptionTurnReconciliationService(
                new HermesSessionService(sessions, links), conversations, transcript, turns,
                java.time.Clock.fixed(NOW.plusSeconds(5), java.time.ZoneOffset.UTC));

        assertThat(reconciliation.reconcile(pending.id())).hasValueSatisfying(text ->
                assertThat(text).contains("resposta recuperada"));
        assertThat(turns.values.values()).singleElement().satisfies(turn ->
                assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.COMPLETED));
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(message -> assertThat(message.text()).contains("resposta recuperada"));
    }

    @Test
    void ambiguousReplacementChatTransfersRealLeaseAndLeavesNoRetainedLeaseAfterReconciliation() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLinks links = new MemoryLinks();
        links.value = AgentSessionLink.active("poc:ana", "lost-session", NOW);
        MemoryLeaseGateway leaseGateway = new MemoryLeaseGateway();
        ActiveTurnLeaseService leases = new ActiveTurnLeaseService(leaseGateway,
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(30));
        FakeSessions sessions = new FakeSessions("unused") {
            int replacementSnapshots;

            @Override public String createSession(String contactId) {
                createdSessions++;
                return "replacement-session";
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                if ("lost-session".equals(sessionId)) {
                    throw HermesSessionsException.fromStatus(404, "session missing");
                }
                throw HermesSessionsException.ambiguous("timeout after replacement dispatch");
            }

            @Override public HermesHistorySnapshot historySnapshot(String sessionId) {
                if ("lost-session".equals(sessionId)) {
                    return new HermesHistorySnapshot("old-before", List.of(
                            new HermesHistoryMessage("user", "histórico antigo")));
                }
                if (replacementSnapshots++ == 0) {
                    return new HermesHistorySnapshot("replacement-before", List.of());
                }
                return new HermesHistorySnapshot("replacement-after", List.of(
                        new HermesHistoryMessage("user", "Quero pintar a sala"),
                        new HermesHistoryMessage("assistant",
                                "{\"message\":\"resposta recuperada\",\"nextAction\":\"AWAIT_CUSTOMER\"}")));
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, links), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                leases, null, Clock.fixed(NOW, ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
        ReceptionTurn pending = turns.values.values().stream().findFirst().orElseThrow();
        assertThat(pending.hermesSessionId()).isEqualTo("replacement-session");
        assertThat(leaseGateway.current("lost-session")).isNull();
        assertThat(leaseGateway.current("replacement-session")).isNotNull();
        assertThat(leaseGateway.current("replacement-session").turnId()).isEqualTo(pending.id());
        assertThat(leaseGateway.current("replacement-session").status())
                .isEqualTo(ActiveTurnLeaseStatus.RECONCILING);

        ReceptionTurnReconciliationService reconciliation = new ReceptionTurnReconciliationService(
                new HermesSessionService(sessions, links), conversations, transcript, turns,
                Clock.fixed(NOW.plusSeconds(5), ZoneOffset.UTC), leases);

        assertThat(reconciliation.reconcile(pending.id())).hasValueSatisfying(text ->
                assertThat(text).contains("resposta recuperada"));
        assertThat(leaseGateway.findBlocking("lost-session", NOW.plusSeconds(6))).isEmpty();
        assertThat(leaseGateway.findBlocking("replacement-session", NOW.plusSeconds(6))).isEmpty();
        assertThat(leaseGateway.current("lost-session")).isNull();
        assertThat(leaseGateway.current("replacement-session").status())
                .isEqualTo(ActiveTurnLeaseStatus.REVOKED);
    }

    @Test
    void humanTakeoverDuringLostSessionRecoveryDoesNotDispatchReplacementChat() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLinks links = new MemoryLinks();
        links.value = AgentSessionLink.active("poc:ana", "lost-session", NOW);
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                conversations.value = conversations.value.requestHumanHandoff("arquiteta assumiu", NOW);
                return "replacement-session";
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                if ("lost-session".equals(sessionId)) {
                    throw HermesSessionsException.fromStatus(404, "session missing");
                }
                throw new AssertionError("replacement chat must not dispatch in human mode");
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, links), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(receipt.output()).isNull();
        assertThat(sessions.chatCalls).isOne();
        assertThat(transcript.messages).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND);
        assertThat(turns.values.values()).singleElement().satisfies(turn ->
                assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.BLOCKED_BY_HUMAN));
    }

    @Test
    void humanTakeoverDuringRecoveryHistoryReadDoesNotDispatchReplacementChat() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLinks links = new MemoryLinks();
        links.value = AgentSessionLink.active("poc:ana", "lost-session", NOW);
        FakeSessions sessions = new FakeSessions("{\"message\":\"resposta\",\"nextAction\":\"AWAIT_CUSTOMER\"}") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                return "replacement-session";
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                if ("lost-session".equals(sessionId)) {
                    throw HermesSessionsException.fromStatus(404, "session missing");
                }
                return new HermesChatResult("replacement-session", "replacement-session",
                        response, AgentUsage.empty(), Map.of());
            }

            @Override public HermesHistorySnapshot historySnapshot(String sessionId) {
                if ("replacement-session".equals(sessionId)) {
                    conversations.value = conversations.value.requestHumanHandoff("arquiteta assumiu", NOW);
                }
                return new HermesHistorySnapshot("checkpoint-" + sessionId, List.of());
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, links), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(receipt.output()).isNull();
        assertThat(sessions.chatCalls).isOne();
        assertThat(transcript.messages).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND);
        assertThat(turns.values.values()).singleElement().satisfies(turn ->
                assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.BLOCKED_BY_HUMAN));
    }

    @Test
    void fundsPauseDuringRecoveryHistoryReadDoesNotDispatchReplacementChat() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLinks links = new MemoryLinks();
        links.value = AgentSessionLink.active("poc:ana", "lost-session", NOW);
        MutableFundsState fundsState = new MutableFundsState();
        FakeSessions sessions = new FakeSessions("{\"message\":\"resposta\",\"nextAction\":\"AWAIT_CUSTOMER\"}") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                return "replacement-session";
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                if ("lost-session".equals(sessionId)) {
                    throw HermesSessionsException.fromStatus(404, "session missing");
                }
                return new HermesChatResult("replacement-session", "replacement-session",
                        response, AgentUsage.empty(), Map.of());
            }

            @Override public HermesHistorySnapshot historySnapshot(String sessionId) {
                if ("replacement-session".equals(sessionId)) {
                    fundsState.exhausted = true;
                }
                return new HermesHistorySnapshot("checkpoint-" + sessionId, List.of());
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, links), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
        orchestrator.setAiFundsGate(new AiFundsGate(fundsState));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(receipt.output()).isNull();
        assertThat(sessions.chatCalls).isOne();
        assertThat(conversations.value.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(conversations.value.handoffReason())
                .isEqualTo(br.com.urbana.connect.application.funds.AiFundsHandoff.REASON);
        assertThat(transcript.messages).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND);
        assertThat(turns.values.values()).singleElement().satisfies(turn ->
                assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.BLOCKED_BY_HUMAN));
    }

    @Test
    void preDispatchFailureAfterLostSessionRecoveryGuidesWithoutLeakingHermesText() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLinks links = new MemoryLinks();
        links.value = AgentSessionLink.active("poc:ana", "lost-session", NOW);
        FakeSessions sessions = new FakeSessions("unused") {
            @Override public String createSession(String contactId) {
                createdSessions++;
                return "replacement-session";
            }

            @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                if ("lost-session".equals(sessionId)) {
                    throw HermesSessionsException.fromStatus(404, "session missing");
                }
                throw HermesSessionsException.preDispatch("secret=provider-token");
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, links), conversations, new MemoryFacts(),
                transcript, turns, new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(firstEvent());

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message()).contains("reenvie").doesNotContain("secret", "provider-token");
        assertThat(sessions.chatCalls).isEqualTo(2);
        assertThat(links.value.hermesSessionId()).isEqualTo("replacement-session");
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(message -> assertThat(message.text())
                        .contains("reenvie").doesNotContain("secret", "provider-token"));
        assertThat(turns.values.values()).singleElement().satisfies(turn ->
                assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.COMPLETED));
    }

    @Test
    void resumeChecksumUsesUtf8ForSupplementaryUnicodeInsteadOfEscapedSurrogates() throws Exception {
        Method checksum = ReceptionOrchestrator.class.getDeclaredMethod("resumeChecksum", List.class);
        checksum.setAccessible(true);
        @SuppressWarnings("unchecked")
        String actual = (String) checksum.invoke(null, List.of(
                new HermesResumeGateway.ContextMessage(1, "m-1", "CONTACT", "user", "🦕")));

        assertThat(actual).isEqualTo("sha256:109629377e6112df724faa31ac7d0a57771f88fc18ef448ba8da4da6b610436d");
    }

    @Test
    void persistsInboundBeforeDispatchAndAddsIdentityOnlyToTheFirstHermesResponse() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        String hermesText = "  Resposta do Hermes — exata!  \n";
        String inboundText = "  oi  com  espaços consecutivos  \n  e margem  ";
        CapturingSessions sessions = new CapturingSessions(hermesText);
        sessions.beforeResponse = () -> assertThat(transcript.messages)
                .extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "event-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                inboundText, NOW));

        String expectedFirstResponse = "Olá! Sou a Urba, assistente virtual da Urbana do Brasil. " + hermesText;
        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message()).isEqualTo(expectedFirstResponse);
        assertThat(transcript.messages).extracting(ReceptionMessage::direction)
                .containsExactlyInAnyOrder(ReceptionMessageDirection.INBOUND, ReceptionMessageDirection.OUTBOUND);
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().extracting(ReceptionMessage::text).isEqualTo(expectedFirstResponse);
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.INBOUND)
                .singleElement().extracting(ReceptionMessage::text).isEqualTo(inboundText);
        assertThat(sessions.lastInput).isEqualTo(inboundText);
        @SuppressWarnings("unchecked")
        List<ReceptionMessage> projectedMessages = (List<ReceptionMessage>) orchestrator
                .projection("poc:ana").get("messages");
        assertThat(projectedMessages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().extracting(ReceptionMessage::text).isEqualTo(expectedFirstResponse);
        assertThat(sessions.chatCalls).isEqualTo(1);
    }

    @Test
    void identifiesUrbaAndUrbanaDoBrasilInTheFirstOutboundWhenHermesOmitsTheIntroduction() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("Olá, Emanuel! Como posso ajudar?"), new MemoryLinks()),
                conversations, new MemoryFacts(), transcript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "first-message", "poc:emanuel", ReceptionMessageType.TEXT, "Olá", NOW));

        assertThat(receipt.output().message())
                .contains("Urba")
                .contains("Urbana do Brasil")
                .endsWith("Olá, Emanuel! Como posso ajudar?");
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().extracting(ReceptionMessage::text)
                .isEqualTo(receipt.output().message());
    }

    @Test
    void doesNotDuplicateTheFirstIntroductionWhenHermesAlreadyIdentifiesUrbaAndUrbanaDoBrasil() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        String hermesText = "Olá! Sou a Urba, assistente virtual da Urbana do Brasil. Como posso ajudar?";
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions(hermesText), new MemoryLinks()), conversations,
                new MemoryFacts(), transcript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "first-message-already-identified", "poc:emanuel", ReceptionMessageType.TEXT, "Olá", NOW));

        assertThat(receipt.output().message()).isEqualTo(hermesText);
    }

    @Test
    void keepsLiteralHermesTextAcrossThreeSequentialTurnsWithoutLocalPrefixOrFallback() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        FakeSessions sessions = new FakeSessions("Resposta textual do Hermes");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        orchestrator.process(new InboundConversationEvent(
                "sequence-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "primeiro", NOW));
        orchestrator.process(new InboundConversationEvent(
                "sequence-2", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "segundo", NOW.plusSeconds(1)));
        orchestrator.process(new InboundConversationEvent(
                "sequence-3", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "terceiro", NOW.plusSeconds(2)));

        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .extracting(ReceptionMessage::text)
                .containsExactly(
                        "Olá! Sou a Urba, assistente virtual da Urbana do Brasil. Resposta textual do Hermes",
                        "Resposta textual do Hermes",
                        "Resposta textual do Hermes");
        assertThat(sessions.chatCalls).isEqualTo(3);
    }

    @Test
    void doesNotApplyAcceptanceWhenHermesPresentsTermsDuringTheSameTurn() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        CommercialPolicyService policy = TestTermsDocuments.service();
        FakeSessions sessions = new FakeSessions("{\"message\":\"Termos registrados\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
        sessions.beforeResponse = () -> conversations.save(new ReceptionConversation(
                "conversation-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMode.AI,
                CommercialStage.TERMS, "DECOR", TermsStatus.PRESENTED, PaymentStatus.NOT_STARTED,
                null, NOW, NOW.plusSeconds(1), 1));
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, policy, new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "terms-acceptance", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "Aceito os termos", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
    }

    @Test
    void doesNotTreatBareAcceptanceAsAContractualTermsAcceptance() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = new ReceptionConversation("conversation-1", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMode.AI,
                CommercialStage.TERMS, "DECOR", TermsStatus.PRESENTED,
                PaymentStatus.NOT_STARTED, null, NOW, NOW, 1);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("Ainda preciso do aceite claro"), new MemoryLinks()),
                conversations, new MemoryFacts(), new MemoryTranscript(), new MemoryTurns(),
                TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        orchestrator.process(new InboundConversationEvent(
                "terms-ambiguous", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "Aceito", NOW));

        assertThat(conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        assertThat(conversations.value.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
    }

    @Test
    void neverPublishesPaymentApprovalAfterARejectedClaimWhenNoProofWasReceived() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = new ReceptionConversation("conversation-1", "poc:ana",
                ReceptionMode.AI, CommercialStage.PAYMENT, "DECOR", TermsStatus.ACCEPTED,
                PaymentStatus.NOT_STARTED, null, NOW, NOW, 1);
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("Pagamento confirmado."), new MemoryLinks()),
                conversations, new MemoryFacts(), transcript, new MemoryTurns(),
                TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "premature-payment", "poc:ana", ReceptionMessageType.TEXT,
                "Quero continuar", NOW));

        assertThat(receipt.output().nextAction())
                .isNotEqualTo(br.com.urbana.connect.domain.reception.model.AgentNextAction.AWAIT_PAYMENT_APPROVAL)
                .isEqualTo(br.com.urbana.connect.domain.reception.model.AgentNextAction.AWAIT_CUSTOMER);
        assertThat(receipt.output().message()).doesNotContainIgnoringCase(
                "aguardar a confirmação do pagamento", "sistema", "ferramenta", "loop", "código");
        assertThat(conversations.value.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().extracting(ReceptionMessage::text)
                .isEqualTo(receipt.output().message());
    }

    @Test
    void orientsTheCustomerToThePrivateFiscalFormAfterARejectedOutput() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = new ReceptionConversation("conversation-1", "poc:ana",
                ReceptionMode.AI, CommercialStage.PAYMENT, "DECOR", TermsStatus.ACCEPTED,
                PaymentStatus.NOT_STARTED, null, NOW, NOW, 1);
        MemoryInvocations invocations = new MemoryInvocations();
        invocations.values.add(new DomainToolInvocation("invocation-fiscal", "key-fiscal", "any-turn",
                "session-1", "poc:ana", DomainToolName.COLLECT_FISCAL_DATA, "hash",
                DomainToolInvocationStatus.SUCCEEDED, "OK", Map.of(), NOW, NOW.plusSeconds(1)));
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("Pagamento confirmado."), new MemoryLinks()),
                conversations, new MemoryFacts(), new MemoryTranscript(), new MemoryTurns(),
                TestTermsDocuments.service(), new ReceptionTurnCoordinator(), null, invocations,
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "fiscal-form-sent", "poc:ana", ReceptionMessageType.TEXT, "Quero pagar", NOW));

        assertThat(receipt.output().nextAction())
                .isEqualTo(br.com.urbana.connect.domain.reception.model.AgentNextAction.AWAIT_CUSTOMER);
        assertThat(receipt.output().message()).contains("formulário privado");
        assertThat(receipt.output().message()).doesNotContain("escolha uma forma de pagamento");
    }

    @Test
    void keepsTermsNotPresentedAfterAnInformativeTurnEvenWithASelectedService() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = new ReceptionConversation("conversation-1", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMode.AI, CommercialStage.ICP,
                "DECOR", TermsStatus.NOT_PRESENTED, PaymentStatus.NOT_STARTED, null, NOW, NOW, 1);
        List<CustomerFact> icp = List.of(
                CustomerFact.confirmed("poc:ana", "PRONOUN_PREFERENCE", "ELA_DELA", "m-1", NOW),
                CustomerFact.confirmed("poc:ana", "FIRST_TIME_HIRING", "YES", "m-2", NOW),
                CustomerFact.confirmed("poc:ana", "OCCUPATION", "DESIGNER", "m-3", NOW));
        CustomerFactGateway facts = mock(CustomerFactGateway.class);
        when(facts.findCurrentByContactId("poc:ana", NOW)).thenReturn(icp);
        when(facts.findByContactId("poc:ana")).thenReturn(icp);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("{\"message\":\"ok\",\"nextAction\":\"AWAIT_CUSTOMER\"}"),
                        new MemoryLinks()), conversations, facts, new MemoryTranscript(), new MemoryTurns(),
                TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "service-selected", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "Decor", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(conversations.value.termsStatus()).isEqualTo(TermsStatus.NOT_PRESENTED);
    }

    @Test
    void sendsIdentityQuestionsToHermesInsteadOfApplyingNonProspectPolicyLocally() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("Hermes handled the identity question");
        MemoryFacts facts = new MemoryFacts();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, facts,
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "non-prospect-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "Quem está respondendo por aqui?", NOW));

        String expectedFirstResponse =
                "Olá! Sou a Urba, assistente virtual da Urbana do Brasil. Hermes handled the identity question";
        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message()).isEqualTo(expectedFirstResponse);
        assertThat(sessions.chatCalls).isEqualTo(1);
        assertThat(sessions.createdSessions).isEqualTo(1);
        assertThat(facts.saveCalls).isZero();
        assertThat(conversations.value.selectedService()).isNull();
        assertThat(conversations.value.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
        assertThat(transcript.messages).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND, ReceptionMessageDirection.OUTBOUND);
    }

    @Test
    void doesNotInterceptGeneralOrInstitutionalMessagesBeforeHermes() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryFacts facts = new MemoryFacts();
        FakeSessions sessions = new FakeSessions("Hermes owns this conversation");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, facts,
                new MemoryTranscript(), new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt identity = orchestrator.process(new InboundConversationEvent(
                "non-prospect-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "Quem está respondendo por aqui?", NOW));
        ReceptionOrchestrator.TurnReceipt probe = orchestrator.process(new InboundConversationEvent(
                "non-prospect-2", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "Tenho uma dúvida geral; posso explicar o assunto?", NOW.plusSeconds(5)));
        ReceptionOrchestrator.TurnReceipt handoff = orchestrator.process(new InboundConversationEvent(
                "non-prospect-3", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "É uma parceria institucional.", NOW.plusSeconds(10)));

        assertThat(identity.output().message())
                .isEqualTo("Olá! Sou a Urba, assistente virtual da Urbana do Brasil. Hermes owns this conversation");
        assertThat(probe.output().message()).isEqualTo("Hermes owns this conversation");
        assertThat(handoff.output().message()).isEqualTo("Hermes owns this conversation");
        assertThat(sessions.chatCalls).isEqualTo(3);
        assertThat(sessions.createdSessions).isEqualTo(1);
        assertThat(facts.saveCalls).isZero();
        assertThat(conversations.value.mode()).isEqualTo(
                br.com.urbana.connect.domain.reception.model.ReceptionMode.AI);
        assertThat(conversations.value.selectedService()).isNull();
    }

    @Test
    void treatsPlainHermesTextAsConversationWithoutAFalseAssistantMessage() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        FakeSessions sessions = new FakeSessions("not-json");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "event-2", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .isEqualTo("Olá! Sou a Urba, assistente virtual da Urbana do Brasil. not-json");
        assertThat(conversations.value.mode()).isEqualTo(br.com.urbana.connect.domain.reception.model.ReceptionMode.AI);
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().extracting(ReceptionMessage::text)
                .isEqualTo("Olá! Sou a Urba, assistente virtual da Urbana do Brasil. not-json");
    }

    @Test
    void rejectsBlankHermesResponseAsATechnicalFailureWithoutOutboundMessage() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("  \n\t");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "empty-response-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.FAILED_TERMINAL);
        assertThat(receipt.output()).isNull();
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND).isEmpty();
        assertThat(turns.values.values()).singleElement()
                .extracting(ReceptionTurn::status)
                .isEqualTo(ReceptionTurnStatus.FAILED_TERMINAL);
    }

    @Test
    void proofTransfersToHumanAndOnlyApprovalRecordsThePaymentDecision() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = new ReceptionConversation("conversation-1", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMode.AI, CommercialStage.PAYMENT,
                "DECOR", TermsStatus.ACCEPTED, PaymentStatus.PREPARED, null, NOW, NOW, 0);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt proof = orchestrator.process(new InboundConversationEvent(
                "proof-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.PAYMENT_PROOF,
                null, null, "poc/payment-proof-fixture.png", null, NOW, null));

        assertThat(proof.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(proof.output()).isNull();
        assertThat(conversations.value.mode()).isEqualTo(br.com.urbana.connect.domain.reception.model.ReceptionMode.HUMAN);
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement()
                .extracting(ReceptionMessage::text)
                .asString()
                .contains("Recebi o comprovante", "arquiteta")
                .doesNotContainIgnoringCase("briefing")
                .doesNotContainIgnoringCase("sistema")
                .doesNotContainIgnoringCase("exception");

        ReceptionOrchestrator.TurnReceipt approval = orchestrator.approvePaymentProof("poc:ana");
        ReceptionOrchestrator.TurnReceipt replay = orchestrator.approvePaymentProof("poc:ana");

        assertThat(approval.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(approval.output()).isNull();
        assertThat(conversations.value.paymentStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(replay.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(replay.output()).isNull();
        assertThat(sessions.chatCalls).isEqualTo(0);
        assertThat(sessions.lastInput).isNull();
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .hasSize(2);
        assertThat(transcript.messages).filteredOn(message ->
                message.senderType() == ReceptionMessageSender.HUMAN)
                .singleElement()
                .extracting(ReceptionMessage::text)
                .isEqualTo("Pagamento confirmado pela arquiteta.");
    }

    @Test
    void recordsBackendControlledHumanMessagesExactlyOnceAndExposesSafeControls() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), conversations,
                new MemoryFacts(), transcript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));

        ReceptionOrchestrator.HumanMessageReceipt first = orchestrator.recordHumanMessage(
                "poc:ana", "operator-message-1", "Decisão da arquiteta", NOW);
        ReceptionOrchestrator.HumanMessageReceipt replay = orchestrator.recordHumanMessage(
                "poc:ana", "operator-message-1", "texto diferente não substitui o original", NOW.plusSeconds(1));

        assertThat(first.duplicate()).isFalse();
        assertThat(replay.duplicate()).isTrue();
        assertThat(transcript.messages).filteredOn(message -> message.senderType() == ReceptionMessageSender.HUMAN)
                .singleElement()
                .satisfies(message -> {
                    assertThat(message.text()).isEqualTo("Decisão da arquiteta");
                    assertThat(message.direction()).isEqualTo(ReceptionMessageDirection.OUTBOUND);
                });
        Map<String, Object> projection = orchestrator.projection("poc:ana");
        assertThat(projection).containsEntry("ownership", "HUMAN")
                .containsEntry("resumeStatus", ResumeStatus.NONE.name());
        Map<?, ?> controls = (Map<?, ?>) projection.get("controlAvailability");
        assertThat(controls.get("recordHumanMessage")).isEqualTo(true);
        assertThat(controls.get("returnToUrba")).isEqualTo(true);
    }

    @Test
    void synchronizesTheCompleteTypedBoundaryBeforeReturningToUrbaAndReplaysAsANoop() {
        MemoryConversation conversations = new MemoryConversation();
        ReceptionConversation human = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW);
        conversations.value = human;
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.messages.add(new ReceptionMessage("contact-message", "contact-event", "turn-1",
                human.id(), human.contactId(), ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "Olá", null, null, NOW));
        transcript.messages.add(new ReceptionMessage("urba-message", ReceptionEventIds.outbound("urba-1", "turn-1"),
                "turn-1", human.id(), human.contactId(), ReceptionMessageDirection.OUTBOUND,
                ReceptionMessageSender.URBA, ReceptionMessageType.TEXT, "Como posso ajudar?", null, null,
                NOW.plusSeconds(1)));
        transcript.messages.add(new ReceptionMessage("human-message", ReceptionEventIds.outbound("human-1", "operator-1"),
                "operator-1", human.id(), human.contactId(), ReceptionMessageDirection.OUTBOUND,
                ReceptionMessageSender.HUMAN, ReceptionMessageType.TEXT, "A arquiteta decidiu aguardar.", null, null,
                NOW.plusSeconds(2)));
        transcript.messages.add(new ReceptionMessage("system-message", ReceptionEventIds.outbound("system-1", "turn-1"),
                "turn-1", human.id(), human.contactId(), ReceptionMessageDirection.OUTBOUND,
                ReceptionMessageSender.SYSTEM, ReceptionMessageType.TEXT, "Decisão registrada.", null, null,
                NOW.plusSeconds(3)));
        MemoryFacts facts = new MemoryFacts();
        facts.values.add(CustomerFact.confirmed("poc:ana", "OCCUPATION", "DESIGNER",
                "contact-event", NOW));
        CapturingResumeGateway resume = new CapturingResumeGateway(HermesResumeGateway.Action.WAIT, null);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), conversations,
                facts, transcript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));

        ReceptionOrchestrator.ResumeReceipt first = orchestrator.returnToUrba(
                "poc:ana", "return-1", human.version(), resume);
        ReceptionOrchestrator.ResumeReceipt replay = orchestrator.returnToUrba(
                "poc:ana", "return-1", -1, resume);

        assertThat(first.status()).isEqualTo(ResumeStatus.COMPLETED);
        assertThat(first.ownership()).isEqualTo("URBA");
        assertThat(replay.duplicate()).isTrue();
        assertThat(replay.ownership()).isEqualTo("URBA");
        assertThat(resume.syncCalls).isEqualTo(1);
        assertThat(resume.decideCalls).isEqualTo(1);
        assertThat(resume.context.messages()).extracting(HermesResumeGateway.ContextMessage::senderType)
                .containsExactly("CONTACT", "URBA", "HUMAN", "SYSTEM");
        assertThat(resume.context.messages()).extracting(HermesResumeGateway.ContextMessage::sourceMessageId)
                .containsExactly("contact-event", transcript.messages.get(1).eventId(),
                        transcript.messages.get(2).eventId(), transcript.messages.get(3).eventId());
        assertThat(resume.context.facts()).singleElement().satisfies(fact -> {
            assertThat(fact.type()).isEqualTo("OCCUPATION");
            assertThat(fact.value()).isEqualTo("DESIGNER");
            assertThat(fact.confidence()).isEqualTo("CONFIRMED");
        });
        assertThat(resume.context.checksum())
                .isEqualTo("sha256:bd10553fa1a867f9461c8655037f8306e94845672e34a780c4696ae56d533416");
        assertThat(conversations.value.mode()).isEqualTo(br.com.urbana.connect.domain.reception.model.ReceptionMode.AI);
        assertThat(conversations.value.resumeStatus()).isEqualTo(ResumeStatus.COMPLETED);
        assertThat(transcript.messages).hasSize(4);
    }

    @Test
    void persistsResumeDecisionBeforeProactiveMessageAndFailsClosedOnGatewayError() {
        MemoryConversation conversations = new MemoryConversation();
        ReceptionConversation human = new ReceptionConversation("conversation-1", "poc:ana", ReceptionMode.HUMAN,
                CommercialStage.BRIEFING, "DECOR_INTERIORES", TermsStatus.ACCEPTED,
                PaymentStatus.CONFIRMED, "cliente pediu uma pessoa", NOW, NOW, 0);
        conversations.value = human;
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.messages.add(new ReceptionMessage("contact-message", "contact-event", "turn-1",
                human.id(), human.contactId(), ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "Olá", null, null, NOW));
        transcript.beforeAppend = () -> assertThat(conversations.value.resumeStatus())
                .isEqualTo(ResumeStatus.COMPLETED);
        CapturingResumeGateway send = new CapturingResumeGateway(
                HermesResumeGateway.Action.SEND_MESSAGE, "Retomamos o atendimento por aqui.");
        send.nextStep = "BRIEFING";
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), conversations,
                new MemoryFacts(), transcript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));

        ReceptionOrchestrator.ResumeReceipt sent = orchestrator.returnToUrba(
                "poc:ana", "return-send", human.version(), send);

        assertThat(sent.ownership()).isEqualTo("URBA");
        assertThat(transcript.messages).filteredOn(message -> message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().extracting(ReceptionMessage::text)
                .isEqualTo("Retomamos o atendimento por aqui.");

        MemoryConversation failedConversations = new MemoryConversation();
        ReceptionConversation failedHuman = ReceptionConversation.start("conversation-2", "poc:bia", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW);
        failedConversations.value = failedHuman;
        MemoryTranscript failedTranscript = new MemoryTranscript();
        failedTranscript.messages.add(new ReceptionMessage("contact-message-2", "contact-event-2", "turn-2",
                failedHuman.id(), failedHuman.contactId(), ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "Olá", null, null, NOW));
        ReceptionOrchestrator failedOrchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), failedConversations,
                new MemoryFacts(), failedTranscript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));
        CapturingResumeGateway unavailable = new CapturingResumeGateway(HermesResumeGateway.Action.WAIT, null);
        unavailable.failSync = true;

        ReceptionOrchestrator.ResumeReceipt safe = failedOrchestrator.returnToUrba(
                "poc:bia", "return-fail", failedHuman.version(), unavailable);

        assertThat(safe.ownership()).isEqualTo("HUMAN");
        assertThat(safe.status()).isEqualTo(ResumeStatus.FAILED_SAFE);
        assertThat(failedConversations.value.mode()).isEqualTo(
                br.com.urbana.connect.domain.reception.model.ReceptionMode.HUMAN);
        assertThat(failedTranscript.messages).hasSize(1);
    }

    @Test
    void closedCustomerWindowSuppressesTheProactiveMessageWithoutFabricatingAnOutboundRecord() {
        MemoryConversation conversations = new MemoryConversation();
        ReceptionConversation human = new ReceptionConversation("conversation-window", "poc:ana",
                ReceptionMode.HUMAN, CommercialStage.BRIEFING, "DECOR_INTERIORES", TermsStatus.ACCEPTED,
                PaymentStatus.CONFIRMED, "cliente pediu uma pessoa", NOW, NOW, 0);
        conversations.value = human;
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.messages.add(new ReceptionMessage("contact-message", "contact-event", "turn-1",
                human.id(), human.contactId(), ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "Olá", null, null,
                NOW.minus(Duration.ofHours(25))));
        CapturingResumeGateway send = new CapturingResumeGateway(
                HermesResumeGateway.Action.SEND_MESSAGE, "Retomamos o atendimento por aqui.");
        send.nextStep = "BRIEFING";
        WindowGuardedResumeGateway guarded = new WindowGuardedResumeGateway(send, () -> false);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), conversations,
                new MemoryFacts(), transcript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));

        ReceptionOrchestrator.ResumeReceipt receipt = orchestrator.returnToUrba(
                "poc:ana", "return-window", human.version(), guarded);

        assertThat(receipt.ownership()).isEqualTo("URBA");
        assertThat(receipt.status()).isEqualTo(ResumeStatus.COMPLETED);
        assertThat(receipt.customerMessage()).isNull();
        assertThat(conversations.value.mode()).isEqualTo(ReceptionMode.AI);
        assertThat(transcript.messages).hasSize(1);
        assertThat(transcript.messages).noneMatch(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND);
    }

    @Test
    void keepsHumanOwnershipWhenHermesDoesNotAcknowledgeTheCompleteContext() {
        MemoryConversation conversations = new MemoryConversation();
        ReceptionConversation human = ReceptionConversation.start("conversation-incomplete", "poc:bia", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW);
        conversations.value = human;
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.messages.add(new ReceptionMessage("contact-message-incomplete", "contact-event-incomplete",
                "turn-incomplete", human.id(), human.contactId(), ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "Olá", null, null, NOW));
        CapturingResumeGateway incomplete = new CapturingResumeGateway(HermesResumeGateway.Action.WAIT, null);
        incomplete.incompleteReceipt = true;
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), conversations,
                new MemoryFacts(), transcript, new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));

        ReceptionOrchestrator.ResumeReceipt receipt = orchestrator.returnToUrba(
                "poc:bia", "return-incomplete", human.version(), incomplete);

        assertThat(receipt.ownership()).isEqualTo("HUMAN");
        assertThat(receipt.status()).isEqualTo(ResumeStatus.FAILED_SAFE);
        assertThat(incomplete.decideCalls).isZero();
        assertThat(conversations.value.mode()).isEqualTo(ReceptionMode.HUMAN);
    }

    @Test
    void sendsOnlyTheCurrentMessageWhenInteractiveSelectionWasNotStoredAsAFact() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = new ReceptionConversation("conversation-1", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMode.AI, CommercialStage.PAYMENT,
                "DECOR", TermsStatus.ACCEPTED, PaymentStatus.NOT_STARTED, null, NOW, NOW, 1);
        CapturingSessions sessions = new CapturingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                new MemoryTranscript(), new MemoryTurns(), TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        orchestrator.process(new InboundConversationEvent(
                "payment-method", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "PIX", NOW));

        assertThat(sessions.lastInput).isEqualTo("PIX");
    }

    @Test
    void persistsInteractiveServiceSelectionAsAConfirmedVersionedFact() {
        MemoryConversation conversations = new MemoryConversation();
        CustomerFactGateway facts = mock(CustomerFactGateway.class);
        when(facts.findCurrentByContactId("poc:ana", NOW)).thenReturn(List.of());
        when(facts.findByContactId("poc:ana")).thenReturn(List.of());
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("{\"message\":\"ok\",\"nextAction\":\"AWAIT_CUSTOMER\"}"),
                        new MemoryLinks()), conversations, facts, new MemoryTranscript(), new MemoryTurns(),
                TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        orchestrator.process(new InboundConversationEvent(
                "service-choice", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.INTERACTIVE,
                "Decor", null, null, "service.decor", NOW, null));

        verify(facts).save(argThat(fact -> fact.type().equals("SELECTED_SERVICE")
                && fact.value().equals("DECOR_INTERIORES")
                && fact.confidence() == br.com.urbana.connect.domain.reception.model.FactConfidence.CONFIRMED
                && fact.sourceMessageId().equals("service-choice")));
    }

    @Test
    void duplicateCanonicalEventReturnsAnExplicitDuplicateWithoutFabricatingAnAction() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("{\"message\":\"ok\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()),
                conversations, new MemoryFacts(), transcript, turns, TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
        InboundConversationEvent event = new InboundConversationEvent("duplicate-1", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT, "oi", NOW);

        orchestrator.process(event);
        ReceptionOrchestrator restarted = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
        // Reuse the persisted transcript/turn stores; the process-local
        // coordinator is intentionally empty after the simulated restart.
        ReceptionOrchestrator.TurnReceipt duplicate = restarted.process(event);

        assertThat(duplicate.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        assertThat(duplicate.output().message())
                .isEqualTo("Olá! Sou a Urba, assistente virtual da Urbana do Brasil. ok");
    }

    @Test
    void deduplicatesRepeatedEventIdsInsideOneReleasedBatchBeforeChat() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        CapturingSessions sessions = new CapturingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
        InboundConversationEvent event = new InboundConversationEvent("batch-duplicate", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT, "oi", NOW);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.processBatch(List.of(event, event));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(sessions.lastInput).isEqualTo("oi");
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.INBOUND).hasSize(1);
        assertThat(turns.values.values()).singleElement().satisfies(turn ->
                assertThat(turn.inboundMessageIds()).hasSize(1));
    }

    @Test
    void recoversPersistedInboundWhenTheProcessCrashedBeforeSavingItsTurn() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.messages.add(new ReceptionMessage("message-crashed", "crashed-inbound", "corr-crashed",
                "conversation-1", "poc:ana", ReceptionMessageDirection.INBOUND,
                br.com.urbana.connect.domain.reception.model.ReceptionMessageSender.CONTACT,
                br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", null, null, NOW));
        MemoryTurns turns = new MemoryTurns();
        CapturingSessions sessions = new CapturingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "crashed-inbound", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .isEqualTo("Olá! Sou a Urba, assistente virtual da Urbana do Brasil. recovered");
        assertThat(sessions.chatCalls).isEqualTo(1);
        assertThat(transcript.messages).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND, ReceptionMessageDirection.OUTBOUND);
        assertThat(turns.values.values()).singleElement()
                .extracting(ReceptionTurn::status)
                .isEqualTo(ReceptionTurnStatus.COMPLETED);
    }

    @Test
    void allowsOperatorPaymentApprovalAfterHumanHandoffWithoutReactivatingAutomation() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = new ReceptionConversation("conversation-human-payment", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMode.HUMAN,
                CommercialStage.PAYMENT, "DECOR", TermsStatus.ACCEPTED, PaymentStatus.PROOF_RECEIVED,
                "cliente pediu atendimento humano", NOW, NOW, 0);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), conversations,
                new MemoryFacts(), new MemoryTranscript(), new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.approvePaymentProof("poc:ana");

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(receipt.output()).isNull();
        assertThat(conversations.value.mode()).isEqualTo(
                br.com.urbana.connect.domain.reception.model.ReceptionMode.HUMAN);
        assertThat(conversations.value.paymentStatus()).isEqualTo(PaymentStatus.CONFIRMED);
    }

    @Test
    void rejectsAnEventIdCollisionAcrossContactsWithoutLeakingThePriorOutput() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("{\"message\":\"private response\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        orchestrator.process(new InboundConversationEvent("shared-event", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT, "segredo", NOW));

        assertThatThrownBy(() -> orchestrator.process(new InboundConversationEvent("shared-event", "poc:bia",
                br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT, "oi", NOW)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("another contact");
        assertThat(sessions.chatCalls).isEqualTo(1);
    }

    @Test
    void outboundReceiptNamespaceCannotConsumeAValidFutureInboundEventId() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("{\"message\":\"ok\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        orchestrator.process(new InboundConversationEvent("e", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT, "primeiro", NOW));
        ReceptionOrchestrator.TurnReceipt second = orchestrator.process(new InboundConversationEvent("e:outbound", "poc:ana",
                br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT, "segundo", NOW.plusSeconds(1)));

        assertThat(second.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(sessions.chatCalls).isEqualTo(2);
        assertThat(transcript.messages.stream()
                .filter(message -> message.direction() == ReceptionMessageDirection.INBOUND))
                .hasSize(2);
    }

    @Test
    void projectionExposesOnlySafeToolEvidenceAndPocCounters() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW);
        DomainToolInvocationGateway invocations = mock(DomainToolInvocationGateway.class);
        when(invocations.findByContactId("poc:ana")).thenReturn(List.of(new DomainToolInvocation(
                "invocation-1", "idempotency-1", "turn-1", "session-1", "poc:ana",
                DomainToolName.REQUEST_HUMAN_HANDOFF, "arguments-hash", DomainToolInvocationStatus.SUCCEEDED,
                "HANDOFF_REQUESTED", Map.of("reason", "sensitive"), NOW, NOW)));
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), conversations,
                new MemoryFacts(), new MemoryTranscript(), new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), null, invocations,
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC), new ReceptionMetrics(), null,
                new NonProspectPolicy());

        Map<String, Object> projection = orchestrator.projection("poc:ana");

        assertThat(projection).containsKeys("toolInvocations", "hermesChatCalls", "lightProbesUsed",
                "commercialOpportunityCreated");
        assertThat(projection.get("hermesChatCalls")).isEqualTo(0L);
        assertThat(projection.get("lightProbesUsed")).isEqualTo(0);
        assertThat(projection.get("commercialOpportunityCreated")).isEqualTo(false);
        Map<?, ?> tool = ((List<Map<?, ?>>) projection.get("toolInvocations")).getFirst();
        assertThat(tool.get("toolName")).isEqualTo("request_human_handoff");
        assertThat(tool.get("status")).isEqualTo("SUCCEEDED");
        assertThat(tool.get("resultCode")).isEqualTo("HANDOFF_REQUESTED");
        assertThat(tool.containsKey("contactId")).isFalse();
        assertThat(tool.containsKey("argumentsHash")).isFalse();
        assertThat(tool.containsKey("resultPayload")).isFalse();
    }

    @Test
    void projectionAddsOnlyTheSafeLatestTurnSummaryAndHandlesNoTurn() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW);
        MemoryTurns turns = new MemoryTurns();
        turns.save(ReceptionTurn.queued("turn-1", "corr-safe", "poc:ana", "session-secret",
                        List.of("message-1"), NOW, null)
                .start(NOW.plusSeconds(1))
                .reconcile("HERMES_TIMEOUT_AFTER_DISPATCH", NOW.plusSeconds(2)));
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), conversations,
                new MemoryFacts(), new MemoryTranscript(), turns, TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), null, java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        Map<String, Object> projection = orchestrator.projection("poc:ana");

        Map<?, ?> turn = (Map<?, ?>) projection.get("turn");
        assertThat(turn.get("status")).isEqualTo("RECONCILING");
        assertThat(turn.get("correlationId")).isEqualTo("corr-safe");
        assertThat(turn.get("attempt")).isEqualTo(1);
        assertThat(turn.get("retryAllowed")).isEqualTo(false);
        assertThat(turn.get("failureClass")).isEqualTo("HERMES_TIMEOUT_AFTER_DISPATCH");
        assertThat(turn.containsKey("acceptedAt")).isTrue();
        assertThat(turn.containsKey("startedAt")).isTrue();
        assertThat(turn.containsKey("finishedAt")).isTrue();
        assertThat(turn.containsKey("hermesSessionId")).isFalse();
        assertThat(turn.containsKey("output")).isFalse();
        assertThat(turn.containsKey("error")).isFalse();
        assertThat(turn.containsKey("failureCode")).isFalse();

        Map<String, Object> emptyProjection = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()),
                new MemoryConversation(), new MemoryFacts(), new MemoryTranscript(), new MemoryTurns(),
                TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC)).projection("poc:new");
        assertThat(emptyProjection).containsEntry("turn", null);
    }

    @Test
    void classifiesAmbiguousHermesFailureAsReconcilingWithoutFallbackOrRedispatch() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        MemoryLeaseGateway leaseGateway = new MemoryLeaseGateway();
        FakeSessions sessions = new FakeSessions("unused") {
            @Override
            public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                chatCalls++;
                throw br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesSessionsException
                        .ambiguous("Hermes read timeout after dispatch");
            }

            @Override
            public HermesHistorySnapshot historySnapshot(String sessionId) {
                return new HermesHistorySnapshot("before-1",
                        List.of(new HermesHistoryMessage("user", "oi")));
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                new ActiveTurnLeaseService(leaseGateway, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(30)),
                null, Clock.fixed(NOW, ZoneOffset.UTC), new ReceptionMetrics(), null, new NonProspectPolicy());

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "ambiguous-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
        assertThat(receipt.output()).isNull();
        assertThat(sessions.chatCalls).isEqualTo(1);
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND).isEmpty();
        assertThat(turns.values.values()).singleElement().satisfies(turn -> {
            assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.RECONCILING);
            assertThat(turn.retryAllowed()).isFalse();
            assertThat(turn.historyCheckpoint()).isEqualTo("before-1|1");
        });
        assertThat(leaseGateway.current("session-1").status()).isEqualTo(ActiveTurnLeaseStatus.RECONCILING);
    }

    @Test
    void persistsDelayedWhileBlockingChatRunsAndLeavesTheTurnCompletedAfterwards() throws Exception {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        BlockingSessions sessions = new BlockingSessions();
        ReceptionMetrics metrics = new ReceptionMetrics();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                null, null, java.time.Clock.systemUTC(), metrics, null, new NonProspectPolicy(),
                Duration.ofMillis(60));
        InboundConversationEvent event = new InboundConversationEvent(
                "slow-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", Instant.now());
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try {
            Future<ReceptionOrchestrator.TurnReceipt> result = executor.submit(() -> orchestrator.process(event));
            assertThat(sessions.chatStarted.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(awaitStatus(turns, ReceptionTurnStatus.DELAYED, 1_000)).isTrue();
            assertThat(awaitMetric(metrics, 1_000)).isTrue();

            sessions.releaseChat.countDown();
            assertThat(result.get(2, TimeUnit.SECONDS).status())
                    .isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
            assertThat(turns.values).hasSize(1);
            assertThat(turns.values.values()).singleElement()
                    .extracting(ReceptionTurn::status).isEqualTo(ReceptionTurnStatus.COMPLETED);
        } finally {
            sessions.releaseChat.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void doesNotOverwriteAConcurrentReconcilingTurnWhenTheBlockingChatReturns() throws Exception {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        BlockingSessions sessions = new BlockingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                null, null, java.time.Clock.systemUTC(), new ReceptionMetrics(), null,
                new NonProspectPolicy(), Duration.ofMillis(60));
        InboundConversationEvent event = new InboundConversationEvent(
                "reconciling-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", Instant.now());
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try {
            Future<ReceptionOrchestrator.TurnReceipt> result = executor.submit(() -> orchestrator.process(event));
            assertThat(sessions.chatStarted.await(1, TimeUnit.SECONDS)).isTrue();
            ReceptionTurn running = turns.values.values().stream().findFirst().orElseThrow();
            turns.save(running.reconcile("HERMES_TIMEOUT_AFTER_DISPATCH", Instant.now()));
            sessions.releaseChat.countDown();

            assertThat(result.get(2, TimeUnit.SECONDS).status())
                    .isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
            assertThat(turns.values.values()).singleElement()
                    .extracting(ReceptionTurn::status).isEqualTo(ReceptionTurnStatus.RECONCILING);
            assertThat(transcript.messages).filteredOn(message ->
                    message.direction() == ReceptionMessageDirection.OUTBOUND).isEmpty();
        } finally {
            sessions.releaseChat.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void returnsSanitizedTerminalTechnicalFailureWithoutConversationalOutput() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("unused") {
            @Override
            public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                throw new IllegalStateException("secret=provider-token customer prompt");
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "terminal-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.FAILED_TERMINAL);
        assertThat(receipt.output()).isNull();
        assertThat(receipt.error()).isEqualTo("APPLICATION_FAILURE");
        assertThat(receipt.error()).doesNotContain("secret", "provider-token", "customer prompt");
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND).isEmpty();
        assertThat(turns.values.values()).singleElement().satisfies(turn -> {
            assertThat(turn.status()).isEqualTo(ReceptionTurnStatus.FAILED_TERMINAL);
            assertThat(turn.retryAllowed()).isFalse();
            assertThat(turn.failureClass()).isEqualTo("APPLICATION_FAILURE");
        });
    }

    @Test
    void keepsPreDispatchFailureRetryableWithoutReturningTheRawHermesMessage() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("unused") {
            @Override
            public HermesChatResult chat(String sessionId, HermesChatRequest request) {
                throw br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesSessionsException
                        .preDispatch("secret=provider-token");
            }
        };
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "retry-safe-1", "poc:ana", br.com.urbana.connect.domain.reception.model.ReceptionMessageType.TEXT,
                "oi", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.FAILED_SAFE_TO_RETRY);
        assertThat(receipt.output()).isNull();
        assertThat(receipt.error()).isEqualTo("HERMES_REJECTED_BEFORE_DISPATCH");
        assertThat(receipt.error()).doesNotContain("secret", "provider-token");
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND).isEmpty();
        assertThat(turns.values.values()).singleElement()
                .extracting(ReceptionTurn::retryAllowed).isEqualTo(true);
    }

    @ParameterizedTest
    @CsvSource({
            "Aceito os termos, '', false, OFFERED",
            "Aceito, AVISOS SIM, true, GRANTED",
            "Aceito, AVISOS NÃO, false, WITHDRAWN"
    })
    void acceptsAnExplicitInboundIndependentlyOfNoticeChoice(String text, String choice,
                                                            boolean choiceFirst, NoticePreferenceStatus expected) {
        CommercialPolicyService policy = TestTermsDocuments.service();
        MemoryConversation conversations = new MemoryConversation();
        ReceptionConversation presented = policy.presentTerms(
                policy.selectService(ReceptionConversation.start("conversation-1", "poc:ana", NOW), "DECOR", NOW),
                List.of(), NOW);
        presented = presented.bindContractingUnit("unit-1", "sala", "environment-event", NOW);
        presented = policy.presentTerms(policy.selectService(presented, "DECOR", NOW), List.of(), NOW);
        presented = presented.activateTermsConsent("presentation-1", NOW);
        conversations.value = presented;
        MemoryAudits audits = new MemoryAudits();
        audits.savePresentationIfAbsent(new TermsConsentAudit("presentation-1", presented.id(), presented.contactId(),
                "turn-presentation", presented.contractingUnitId(), presented.environmentLabel(),
                presented.environmentSourceMessageId(), presented.selectedService(), policy.termsUrl("DECOR"), "v1",
                "invocation-1", "terms-outbound", NOW, null, null, null, null, NOW,
                TermsConsentStatus.PRESENTED, presented.version(), null));
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("Obrigada!"), new MemoryLinks()), conversations,
                new MemoryFacts(), transcript, turns, policy, new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setTermsAcceptanceUseCase(new TermsAcceptanceUseCase(audits, conversations, policy.termsPolicy()));

        NoticePreferenceService notices = new NoticePreferenceService(new MemoryPreferences(), conversations);
        orchestrator.setNoticePreferenceService(notices);
        notices.offer("poc:ana", "unit-1", "conversation-1", "presentation-1", "terms-outbound", NOW);
        var acceptance = new InboundConversationEvent("acceptance-event", "poc:ana", ReceptionMessageType.TEXT,
                text, NOW.plusSeconds(2));
        List<InboundConversationEvent> events = new ArrayList<>();
        events.add(acceptance);
        if (!choice.isEmpty()) {
            events.add(choiceFirst ? 0 : 1, new InboundConversationEvent("choice-event", "poc:ana",
                    ReceptionMessageType.TEXT, choice, NOW.plusSeconds(choiceFirst ? 1 : 3)));
        }
        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.processBatch(events);

        assertThat(notices.find("poc:ana", "unit-1")).hasValueSatisfying(preference ->
                assertThat(preference.status()).isEqualTo(expected));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(conversations.value.termsStatus()).isEqualTo(TermsStatus.ACCEPTED);
        assertThat(audits.findByPresentationId("presentation-1")).hasValueSatisfying(audit -> {
            assertThat(audit.status()).isEqualTo(TermsConsentStatus.ACCEPTED);
            assertThat(audit.acceptanceEventId()).isEqualTo("acceptance-event");
            assertThat(audit.acceptanceTextExact()).isEqualTo(text);
        });
    }

    @ParameterizedTest
    @CsvSource({
            "PREPARE_TERMS, url, '', false",
            "PREPARE_TERMS, url, Quer avisos? Responda AVISOS SIM ou AVISOS NÃO., false",
            "PREPARE_ORDER_PAYMENT, termsUrl, '', false",
            "PREPARE_ORDER_PAYMENT, termsUrl, '', true",
            "PREPARE_TERMS, url, Quer avisos? Responda AVISOS SIM ou AVISOS NÃO., true"
    })
    void publishesTermsWithOneIndependentNoticeOffer(DomainToolName tool, String key, String agentOffer,
                                                    boolean alreadyOffered) {
        CommercialPolicyService policy = TestTermsDocuments.service();
        MemoryAudits audits = new MemoryAudits();
        MemoryInvocations invocations = new MemoryInvocations();
        DomainToolInvocation invocation = new DomainToolInvocation("invocation-1", "key-1", "any-turn", "session-1",
                "poc:ana", tool, "hash", DomainToolInvocationStatus.SUCCEEDED, "OK",
                Map.of(key, policy.termsUrl("DECOR")), NOW, NOW.plusSeconds(1));
        invocations.values.add(invocation);
        MemoryConversation conversations = new MemoryConversation();
        ReceptionConversation presented = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "environment-event", NOW)
                .selectService("DECOR_INTERIORES", NOW)
                .presentTerms(NOW.plusSeconds(1));
        conversations.value = presented;
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("Confira os termos: " + policy.termsUrl("DECOR") + " " + agentOffer),
                        new MemoryLinks()), conversations, new MemoryFacts(), transcript, new MemoryTurns(), policy,
                new ReceptionTurnCoordinator(), null, invocations, Clock.fixed(NOW.plusSeconds(2), ZoneOffset.UTC));
        orchestrator.setTermsAcceptanceUseCase(new TermsAcceptanceUseCase(audits, conversations, policy.termsPolicy()));

        MemoryPreferences preferences = new MemoryPreferences();
        var notices = new NoticePreferenceService(preferences, conversations);
        orchestrator.setNoticePreferenceService(notices);
        if (alreadyOffered) {
            notices.offer("poc:ana", "unit-1", "conversation-1", "first-terms", "first-message", NOW);
        }
        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "terms-event", "poc:ana", ReceptionMessageType.TEXT, "Quero ver os termos", NOW.plusSeconds(2)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        if (alreadyOffered) {
            assertThat(receipt.output().message())
                    .doesNotContain("AVISOS SIM", "AVISOS NÃO", "Quer avisos?");
        } else {
            assertThat(receipt.output().message())
                    .containsOnlyOnce("AVISOS SIM").containsOnlyOnce("AVISOS NÃO")
                    .doesNotContain("Quer avisos? Responda")
                    .contains("avisos opcionais", "não impede a contratação", "outra mensagem",
                            "antes ou depois de Aceito", "link de agendamento faz parte da contratação");
        }
        assertThat(preferences.find("poc:ana", "unit-1")).hasValueSatisfying(offer ->
                assertThat(offer.status()).isEqualTo(NoticePreferenceStatus.OFFERED));
        assertThat(conversations.value.activeTermsConsentId()).isNotBlank();
        assertThat(audits.findByPresentationId(conversations.value.activeTermsConsentId()))
                .hasValueSatisfying(value -> assertThat(value.status()).isEqualTo(TermsConsentStatus.PRESENTED));
    }

    @Test
    void repeatedTermsTurnRemovesBareNoticeQuestionWithExistingPreferenceAndPreservesTermsLink() {
        CommercialPolicyService policy = TestTermsDocuments.service();
        String termsUrl = policy.termsUrl("DECOR");
        MemoryAudits audits = new MemoryAudits();
        MemoryInvocations invocations = new MemoryInvocations();
        invocations.values.add(new DomainToolInvocation("invocation-bare-offer", "key-bare-offer",
                "any-turn", "session-1", "poc:ana", DomainToolName.PREPARE_TERMS, "hash",
                DomainToolInvocationStatus.SUCCEEDED, "OK", Map.of("url", termsUrl),
                NOW, NOW.plusSeconds(1)));
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "environment-event", NOW)
                .selectService("DECOR_INTERIORES", NOW)
                .presentTerms(NOW.plusSeconds(1));
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("Leia os termos em " + termsUrl
                        + " e responda Aceito. Quer receber avisos opcionais?"), new MemoryLinks()),
                conversations, new MemoryFacts(), transcript, new MemoryTurns(), policy,
                new ReceptionTurnCoordinator(), null, invocations,
                Clock.fixed(NOW.plusSeconds(2), ZoneOffset.UTC));
        orchestrator.setTermsAcceptanceUseCase(
                new TermsAcceptanceUseCase(audits, conversations, policy.termsPolicy()));
        MemoryPreferences preferences = new MemoryPreferences();
        orchestrator.setNoticePreferenceService(new NoticePreferenceService(preferences, conversations));
        preferences.granted("poc:ana", "unit-1");
        NoticePreference before = preferences.find("poc:ana", "unit-1").orElseThrow();

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "terms-bare-offer", "poc:ana", ReceptionMessageType.TEXT,
                "Quero ver os termos", NOW.plusSeconds(2)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains(termsUrl, "responda Aceito")
                .doesNotContain("Quer receber avisos opcionais", "Quer avisos", "AVISOS SIM", "AVISOS NÃO");
        assertThat(preferences.find("poc:ana", "unit-1")).contains(before);
        assertThat(conversations.value.activeTermsConsentId()).isNotBlank();
        assertThat(audits.values).hasSize(1);
    }

    @Test
    void presentsOneNoticeOfferForJointOrderAndAppliesChoiceToBothUnits() {
        CommercialPolicyService policy = TestTermsDocuments.service();
        String termsUrl = policy.termsUrl("DECOR_PINTURA");
        MemoryAudits audits = new MemoryAudits();
        MemoryInvocations invocations = new MemoryInvocations();
        invocations.values.add(new DomainToolInvocation("invocation-joint", "key-joint", "any-turn",
                "session-1", "poc:ana", DomainToolName.PREPARE_ORDER_PAYMENT, "hash",
                DomainToolInvocationStatus.SUCCEEDED, "OK", Map.of("termsUrl", termsUrl),
                NOW, NOW.plusSeconds(1)));
        MemoryOrders orders = new MemoryOrders();
        orders.value = ContractingOrder.open("order-conversation-1", "conversation-1", "poc:ana", NOW)
                .addItem("item-1", "DECOR_PINTURA", "Decor Pintura", "quarto", "env-1", "unit-1",
                        new java.math.BigDecimal("250.00"), NOW.plusSeconds(1))
                .addItem("item-2", "DECOR_PINTURA", "Decor Pintura", "sala", "env-2", "unit-2",
                        new java.math.BigDecimal("250.00"), NOW.plusSeconds(2));
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "quarto", "env-1", NOW.plusSeconds(1))
                .selectService("DECOR_PINTURA", NOW.plusSeconds(3))
                .presentTerms(NOW.plusSeconds(4));
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions(
                        "Leia os termos em " + termsUrl + ". Responda Aceito para este item."),
                        new MemoryLinks()), conversations, new MemoryFacts(), transcript,
                new MemoryTurns(), policy, new ReceptionTurnCoordinator(), null, invocations,
                Clock.fixed(NOW.plusSeconds(5), ZoneOffset.UTC));
        orchestrator.setTermsAcceptanceUseCase(new TermsAcceptanceUseCase(
                audits, conversations, policy.termsPolicy()));
        MemoryPreferences preferences = new MemoryPreferences();
        NoticePreferenceService notices = new NoticePreferenceService(preferences, conversations, orders);
        orchestrator.setNoticePreferenceService(notices);

        ReceptionOrchestrator.TurnReceipt first = orchestrator.process(new InboundConversationEvent(
                "joint-terms-1", "poc:ana", ReceptionMessageType.TEXT, "Quero pagar", NOW.plusSeconds(5)));

        assertThat(first.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(first.output().message())
                .containsOnlyOnce("AVISOS SIM").containsOnlyOnce("AVISOS NÃO")
                .contains("avisos opcionais", "antes ou depois de Aceito");
        assertThat(preferences.find("poc:ana", "unit-1")).hasValueSatisfying(value ->
                assertThat(value.status()).isEqualTo(NoticePreferenceStatus.OFFERED));
        assertThat(preferences.find("poc:ana", "unit-2")).hasValueSatisfying(value ->
                assertThat(value.status()).isEqualTo(NoticePreferenceStatus.OFFERED));

        conversations.value = conversations.value
                .resetForOrderItem("unit-2", "sala", "env-2", "DECOR_PINTURA", NOW.plusSeconds(6))
                .presentTerms(NOW.plusSeconds(7));
        ReceptionOrchestrator.TurnReceipt second = orchestrator.process(new InboundConversationEvent(
                "joint-terms-2", "poc:ana", ReceptionMessageType.TEXT, "Quero ver os termos do item 2",
                NOW.plusSeconds(8)));

        assertThat(second.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(second.output().message())
                .contains(termsUrl)
                .doesNotContain("AVISOS SIM", "AVISOS NÃO", "avisos opcionais");

        ReceptionOrchestrator.TurnReceipt choice = orchestrator.process(new InboundConversationEvent(
                "joint-notice-choice", "poc:ana", ReceptionMessageType.TEXT, "AVISOS SIM", NOW.plusSeconds(9)));

        assertThat(choice.output().message()).contains("receberá os avisos opcionais");
        assertThat(preferences.find("poc:ana", "unit-1")).hasValueSatisfying(value ->
                assertThat(value.status()).isEqualTo(NoticePreferenceStatus.GRANTED));
        assertThat(preferences.find("poc:ana", "unit-2")).hasValueSatisfying(value ->
                assertThat(value.status()).isEqualTo(NoticePreferenceStatus.GRANTED));
    }

    @Test
    void keepsTermsUnactivatedWhenInvocationIsMissingOrResourceIsNotVisible() {
        CommercialPolicyService policy = TestTermsDocuments.service();
        for (List<DomainToolInvocation> ledger : List.of(List.<DomainToolInvocation>of(), List.of(new DomainToolInvocation(
                "invocation-failed", "key-failed", "any-turn", "session-1", "poc:ana",
                DomainToolName.PREPARE_TERMS, "hash", DomainToolInvocationStatus.FAILED, "FAILED", Map.of(
                        "url", policy.termsUrl("DECOR")), NOW, NOW.plusSeconds(1))), List.of(new DomainToolInvocation(
                "invocation-no-url", "key-no-url", "any-turn", "session-1", "poc:ana",
                DomainToolName.PREPARE_TERMS, "hash", DomainToolInvocationStatus.SUCCEEDED, "OK", Map.of(), NOW,
                NOW.plusSeconds(1))))) {
            MemoryConversation conversations = new MemoryConversation();
            conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                    .bindContractingUnit("unit-1", "sala", "environment-event", NOW)
                    .selectService("DECOR_INTERIORES", NOW)
                    .presentTerms(NOW.plusSeconds(1));
            MemoryAudits audits = new MemoryAudits();
            MemoryInvocations invocations = new MemoryInvocations();
            invocations.values.addAll(ledger);
            String response = "Confira os termos, mas sem o endereço";
            MemoryTranscript transcript = new MemoryTranscript();
            ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                    new HermesSessionService(new FakeSessions(response), new MemoryLinks()), conversations,
                    new MemoryFacts(), transcript, new MemoryTurns(), policy, new ReceptionTurnCoordinator(), null,
                    invocations, Clock.fixed(NOW.plusSeconds(2), ZoneOffset.UTC));
            orchestrator.setTermsAcceptanceUseCase(new TermsAcceptanceUseCase(audits, conversations, policy.termsPolicy()));

            orchestrator.process(new InboundConversationEvent("terms-noop-" + ledger.size(), "poc:ana",
                    ReceptionMessageType.TEXT, "termos", NOW.plusSeconds(2)));

            assertThat(conversations.value.activeTermsConsentId()).isNull();
            assertThat(audits.values).isEmpty();
        }
    }

    @Test
    void fencesAnObsoleteInboundWhenANewerMessageArrivesBeforePublication() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryTurns turns = new MemoryTurns();
        FakeSessions sessions = new FakeSessions("Resposta tardia");
        sessions.beforeResponse = () -> transcript.messages.add(new ReceptionMessage("newer-message", "newer-event",
                "newer-correlation", "conversation-1", "poc:ana", ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "mensagem nova", null, null,
                NOW.plusSeconds(2)));
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(), transcript,
                turns, TestTermsDocuments.service(), new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "old-event", "poc:ana", ReceptionMessageType.TEXT, "oi", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.FAILED_SAFE_TO_RETRY);
        assertThat(receipt.error()).isEqualTo("STALE_INBOUND_BEFORE_PUBLICATION");
        assertThat(transcript.messages).filteredOn(message -> message.direction() == ReceptionMessageDirection.OUTBOUND)
                .isEmpty();
        assertThat(turns.values.values()).singleElement().extracting(ReceptionTurn::failureCode)
                .isEqualTo("STALE_INBOUND_BEFORE_PUBLICATION");
    }

    @Test
    void recordsNoticeWithdrawalWhileHumanOwnsConversationWithoutAnswering() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW);
        MemoryPreferences preferences = new MemoryPreferences();
        preferences.granted("poc:ana", "unit-1");
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setNoticePreferenceService(new NoticePreferenceService(preferences, conversations));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "withdraw-human", "poc:ana", ReceptionMessageType.TEXT, "AVISOS NÃO", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(receipt.output()).isNull();
        assertThat(preferences.find("poc:ana", "unit-1").orElseThrow().status())
                .isEqualTo(NoticePreferenceStatus.WITHDRAWN);
        assertThat(conversations.value.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(conversations.value.handoffReason()).isEqualTo("cliente pediu uma pessoa");
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND).isEmpty();
        assertThat(sessions.chatCalls).isZero();
    }

    @Test
    void recordsNoticeWithdrawalBeforeAiFundsGateWithoutAnswering() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryPreferences preferences = new MemoryPreferences();
        preferences.granted("poc:ana", "unit-1");
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setNoticePreferenceService(new NoticePreferenceService(preferences, conversations));
        orchestrator.setAiFundsGate(new AiFundsGate(new ExhaustedFundsState()));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "withdraw-funds", "poc:ana", ReceptionMessageType.TEXT, "AVISOS NÃO", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(receipt.output()).isNull();
        assertThat(preferences.find("poc:ana", "unit-1").orElseThrow().status())
                .isEqualTo(NoticePreferenceStatus.WITHDRAWN);
        assertThat(conversations.value.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(conversations.value.handoffReason())
                .isEqualTo(br.com.urbana.connect.application.funds.AiFundsHandoff.REASON);
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND).isEmpty();
        assertThat(sessions.chatCalls).isZero();
    }

    @Test
    void recordsNoticeWithdrawalInTheNormalFlowAndAcknowledgesWithoutCallingTheModel() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryPreferences preferences = new MemoryPreferences();
        preferences.granted("poc:ana", "unit-1");
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setNoticePreferenceService(new NoticePreferenceService(preferences, conversations));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "withdraw-normal", "poc:ana", ReceptionMessageType.TEXT, "AVISOS NÃO", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(preferences.find("poc:ana", "unit-1").orElseThrow().status())
                .isEqualTo(NoticePreferenceStatus.WITHDRAWN);
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement()
                .satisfies(message -> assertThat(message.text())
                        .contains("avisos opcionais", "link de agendamento faz parte da contratação"));
        assertThat(sessions.chatCalls).isZero();
    }

    @Test
    void reissuesTheReleasedBriefingLinkWithoutCallingTheModelOrStoringTheLocator() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge();
        PaymentProperties properties = new PaymentProperties();
        properties.setBriefingBaseUrl("https://briefing.urbana.test");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), TestTermsDocuments.service(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        BriefingLinkDeliveryService linkDelivery = new BriefingLinkDeliveryService(
                conversations, charges, new EmptyJointCharges(), properties);
        BriefingRetentionGateway retentions = mock(BriefingRetentionGateway.class);
        when(retentions.findByContractingUnitId("unit-1")).thenReturn(Optional.empty());
        linkDelivery.setBriefingRetentionGateway(retentions);
        orchestrator.setBriefingLinkDeliveryService(linkDelivery);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "briefing-link-1", "poc:ana", ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing?", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output()).isNotNull();
        assertThat(receipt.output().message())
                .contains("https://briefing.urbana.test/briefing/")
                .contains("ficha do ambiente (briefing)")
                .contains("confirmação pelo WhatsApp");
        assertThat(sessions.chatCalls).isZero();
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement()
                .satisfies(message -> assertThat(message.text())
                        .contains("Reenviei o link")
                        .doesNotContain("https://"));
        assertThat(charges.current.briefingTokenHash()).isNotEqualTo("old-hash");
    }

    @ParameterizedTest
    @ValueSource(strings = {"reenvie o link da ficha", "link da ficha da sala"})
    void fichaRequestReissuesSingleEligibleBriefingThroughOrchestrator(String message) {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge();
        PaymentProperties properties = new PaymentProperties();
        properties.setBriefingBaseUrl("https://briefing.urbana.test");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        BriefingLinkDeliveryService linkDelivery = new BriefingLinkDeliveryService(
                conversations, charges, new EmptyJointCharges(), properties);
        BriefingRetentionGateway retentions = mock(BriefingRetentionGateway.class);
        when(retentions.findByContractingUnitId(anyString())).thenReturn(Optional.empty());
        linkDelivery.setBriefingRetentionGateway(retentions);
        orchestrator.setBriefingLinkDeliveryService(linkDelivery);
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "ficha-link-1", "poc:ana", ReceptionMessageType.TEXT, message, NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output()).isNotNull();
        String firstLine = receipt.output().message().lines().findFirst().orElseThrow();
        String link = firstLine.substring(firstLine.indexOf("https://"));
        assertThat(receipt.output().message())
                .contains("ficha do ambiente (briefing) — sala",
                        "https://briefing.urbana.test/briefing/",
                        "confirmação pelo WhatsApp");
        assertThat(sessions.chatCalls).isZero();
        verify(privateLinks).showBriefingInSimulator(conversations.value, "unit-1", "sala", link);
        verifyNoMoreInteractions(privateLinks);
        assertThat(transcript.messages).filteredOn(outbound ->
                        outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement()
                .satisfies(outbound -> assertThat(outbound.text())
                        .contains("Reenviei o link da ficha do ambiente (briefing)")
                        .doesNotContain("https://"));
        assertThat(charges.current.briefingTokenHash()).isNotEqualTo("old-hash");
    }

    @Test
    void fichaRequestWithTwoEligibleBriefingsAsksClarificationAndHonorsEnvironment() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        MemoryCharges charges = new MemoryCharges();
        MemoryJointCharges joints = new MemoryJointCharges(releasedJointBriefing());
        PaymentProperties properties = new PaymentProperties();
        properties.setBriefingBaseUrl("https://briefing.urbana.test");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        BriefingLinkDeliveryService linkDelivery = new BriefingLinkDeliveryService(
                conversations, charges, joints, properties);
        BriefingRetentionGateway retentions = mock(BriefingRetentionGateway.class);
        when(retentions.findByContractingUnitId(anyString())).thenReturn(Optional.empty());
        linkDelivery.setBriefingRetentionGateway(retentions);
        orchestrator.setBriefingLinkDeliveryService(linkDelivery);
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        orchestrator.setPrivateLinkDelivery(privateLinks);
        String salaHash = joints.current.itemByContractingUnitId("unit-1").orElseThrow()
                .briefingTokenHash();
        String quartoHash = joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash();

        ReceptionOrchestrator.TurnReceipt ambiguous = orchestrator.process(new InboundConversationEvent(
                "ficha-ambiguo", "poc:ana", ReceptionMessageType.TEXT,
                "reenvie o link da ficha", NOW.plusSeconds(5)));
        assertThat(ambiguous.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(ambiguous.output().message())
                .contains("mais de uma ficha do ambiente (briefing)", "sala", "quarto",
                        "link da ficha do ambiente")
                .doesNotContain("https://");
        assertThat(sessions.chatCalls).isZero();
        verifyNoInteractions(privateLinks);
        assertThat(joints.current.itemByContractingUnitId("unit-1").orElseThrow()
                .briefingTokenHash()).isEqualTo(salaHash);
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo(quartoHash);

        ReceptionOrchestrator.TurnReceipt selected = orchestrator.process(new InboundConversationEvent(
                "ficha-sala", "poc:ana", ReceptionMessageType.TEXT,
                "link da ficha da sala", NOW.plusSeconds(6)));
        assertThat(selected.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        String selectedLine = selected.output().message().lines().findFirst().orElseThrow();
        String selectedLink = selectedLine.substring(selectedLine.indexOf("https://"));
        assertThat(selected.output().message())
                .contains("ficha do ambiente (briefing) — sala",
                        "https://briefing.urbana.test/briefing/")
                .doesNotContain("quarto");
        assertThat(sessions.chatCalls).isZero();
        verify(privateLinks).showBriefingInSimulator(
                conversations.value, "unit-1", "sala", selectedLink);
        assertThat(joints.current.itemByContractingUnitId("unit-1").orElseThrow()
                .briefingTokenHash()).isNotEqualTo(salaHash);
        assertThat(joints.current.itemByContractingUnitId("unit-quarto").orElseThrow()
                .briefingTokenHash()).isEqualTo(quartoHash);

        ReceptionOrchestrator.TurnReceipt unknown = orchestrator.process(new InboundConversationEvent(
                "ficha-cozinha", "poc:ana", ReceptionMessageType.TEXT,
                "link da ficha da cozinha", NOW.plusSeconds(7)));
        assertThat(unknown.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(unknown.output().message())
                .contains("Não encontrei uma ficha do ambiente (briefing)",
                        "sala", "quarto", "link da ficha do ambiente")
                .doesNotContain("https://", "cozinha (", "unit_", "joint-");
        assertThat(sessions.chatCalls).isZero();
        verifyNoMoreInteractions(privateLinks);
    }

    @Test
    void humanModeBlocksFichaLinkReissueWithoutLinkOrTokenChange() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge();
        String hashBefore = charges.current.briefingTokenHash();
        PaymentProperties properties = new PaymentProperties();
        properties.setBriefingBaseUrl("https://briefing.urbana.test");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        BriefingLinkDeliveryService linkDelivery = new BriefingLinkDeliveryService(
                conversations, charges, new EmptyJointCharges(), properties);
        BriefingRetentionGateway retentions = mock(BriefingRetentionGateway.class);
        when(retentions.findByContractingUnitId(anyString())).thenReturn(Optional.empty());
        linkDelivery.setBriefingRetentionGateway(retentions);
        orchestrator.setBriefingLinkDeliveryService(linkDelivery);
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt first = orchestrator.process(new InboundConversationEvent(
                "human-ficha-1", "poc:ana", ReceptionMessageType.TEXT,
                "reenvie o link da ficha", NOW.plusSeconds(5)));
        ReceptionOrchestrator.TurnReceipt second = orchestrator.process(new InboundConversationEvent(
                "human-ficha-2", "poc:ana", ReceptionMessageType.TEXT,
                "link da ficha da sala", NOW.plusSeconds(6)));

        assertThat(first.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(second.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(first.output()).isNull();
        assertThat(second.output()).isNull();
        assertThat(sessions.chatCalls).isZero();
        verifyNoInteractions(privateLinks);
        assertThat(charges.current.briefingTokenHash()).isEqualTo(hashBefore);
        assertThat(transcript.messages).filteredOn(message ->
                        message.direction() == ReceptionMessageDirection.OUTBOUND)
                .allSatisfy(outbound -> assertThat(outbound.text())
                        .doesNotContain("https://", "briefing", "ficha"));
        assertThat(transcript.messages).allSatisfy(message ->
                assertThat(message.text()).doesNotContain("https://", "ficha do ambiente (briefing)"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Pode reenviar o link da ficha fiscal?",
            "Pode reenviar o link de pagamento?",
            "Pode reenviar o link da agenda?"})
    void fichaFiscalPaymentLinkAndAgendaDoNotTriggerBriefingReissueThroughOrchestrator(String message) {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions(
                "{\"message\":\"resposta do modelo\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge();
        PaymentProperties properties = new PaymentProperties();
        properties.setBriefingBaseUrl("https://briefing.urbana.test");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        BriefingLinkDeliveryService linkDelivery = new BriefingLinkDeliveryService(
                conversations, charges, new EmptyJointCharges(), properties);
        BriefingRetentionGateway retentions = mock(BriefingRetentionGateway.class);
        when(retentions.findByContractingUnitId(anyString())).thenReturn(Optional.empty());
        linkDelivery.setBriefingRetentionGateway(retentions);
        orchestrator.setBriefingLinkDeliveryService(linkDelivery);
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "non-briefing-ficha", "poc:ana", ReceptionMessageType.TEXT, message, NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains("resposta do modelo")
                .doesNotContain("https://", "ficha do ambiente (briefing)");
        assertThat(sessions.chatCalls).isOne();
        verifyNoInteractions(privateLinks);
        assertThat(charges.current.briefingTokenHash()).isEqualTo("old-hash");
    }

    @Test
    void schedulingQueryReturnsTheReadyAgendaWithoutCallingHermesOrStoringTheLink() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "Sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        String booking = "https://calendar.app.google/fixture-booking";
        SchedulingHandoffLookup lookup = (contactId, conversationId) -> List.of(
                new SchedulingHandoffService.SchedulingHandoffView(
                        "handoff-1", "briefing-1", 1, "charge-1", "unit-1",
                        "DECOR_INTERIORES", "Decor Interiores", "Sala", booking,
                        UnitSchedulingHandoff.HANDOFF_READY, NOW.minusSeconds(60), NOW.minusSeconds(30),
                        NOW.minusSeconds(30), null, NOW.minusSeconds(30), 1, true));
        orchestrator.setSchedulingHandoffLookup(lookup);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "agenda-query-1", "poc:ana", ReceptionMessageType.TEXT,
                "Pode reenviar o link da agenda?", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains("Decor Interiores (Sala)", booking, "já foi encaminhado")
                .doesNotContain("briefing");
        assertThat(sessions.chatCalls).isZero();
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement()
                .satisfies(message -> assertThat(message.text())
                        .contains("Link da agenda")
                        .doesNotContain(booking, "https://"));
    }

    @Test
    void schedulingQueryAndHermesClaimNeverConfirmADeliveryWithoutChannelConfirmation() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "Sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("Enviei o link da agenda para você.");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        String booking = "https://calendar.app.google/fixture-booking";
        SchedulingHandoffLookup lookup = (contactId, conversationId) -> List.of(
                new SchedulingHandoffService.SchedulingHandoffView(
                        "handoff-1", "briefing-1", 1, "charge-1", "unit-1",
                        "DECOR_INTERIORES", "Decor Interiores", "Sala", booking,
                        UnitSchedulingHandoff.QUEUED, NOW.minusSeconds(60), null, null,
                        "RECIPIENT_UNAVAILABLE", NOW.minusSeconds(30), 1, false));
        orchestrator.setSchedulingHandoffLookup(lookup);

        ReceptionOrchestrator.TurnReceipt direct = orchestrator.process(new InboundConversationEvent(
                "agenda-blocked-1", "poc:ana", ReceptionMessageType.TEXT,
                "Qual é o link da agenda?", NOW.plusSeconds(5)));
        assertThat(direct.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(direct.output().message())
                .contains("ainda não foi enviado", "número", "arquiteta")
                .doesNotContain(booking, "já foi encaminhado");
        assertThat(sessions.chatCalls).isZero();

        ReceptionOrchestrator.TurnReceipt modelClaim = orchestrator.process(new InboundConversationEvent(
                "agenda-claim-2", "poc:ana", ReceptionMessageType.TEXT,
                "E aí, já mandou?", NOW.plusSeconds(10)));
        assertThat(modelClaim.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(sessions.chatCalls).isOne();
        assertThat(modelClaim.output().message())
                .contains("ainda não foi enviado")
                .doesNotContain("Enviei o link da agenda", booking, "https://");
    }

    @Test
    void prePurchaseScheduleQuestionsReachHermesAndPreserveThe106Explanation() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        String explanation = "A escolha do horário fica para depois do pagamento e da aprovação da ficha; "
                + "você ainda não possui reserva.";
        CapturingSessions sessions = new CapturingSessions(
                "{\"message\":\"" + explanation + "\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of());

        ReceptionOrchestrator.TurnReceipt hours = orchestrator.process(new InboundConversationEvent(
                "pre-purchase-hours", "poc:ana", ReceptionMessageType.TEXT,
                "Qual o horário de atendimento?", NOW.plusSeconds(5)));
        ReceptionOrchestrator.TurnReceipt timing = orchestrator.process(new InboundConversationEvent(
                "pre-purchase-timing", "poc:ana", ReceptionMessageType.TEXT,
                "Quando posso agendar?", NOW.plusSeconds(10)));

        assertThat(hours.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(hours.output().message())
                .contains(explanation)
                .doesNotContain("Ainda não há link da agenda confirmado");
        assertThat(timing.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(timing.output().message())
                .contains(explanation)
                .doesNotContain("Ainda não há link da agenda confirmado");
        assertThat(sessions.chatCalls).isEqualTo(2);
        assertThat(sessions.lastInput).isEqualTo("Quando posso agendar?");
        assertThat(transcript.messages).filteredOn(message ->
                message.direction() == ReceptionMessageDirection.OUTBOUND)
                .allSatisfy(message -> assertThat(message.text())
                        .doesNotContain("https://", "Link da agenda", "já foi encaminhado"));
    }

    @Test
    void purchaseOrHumanTransferIntentMixedWithAgendaIsNotDiscarded() {
        List<String> messages = List.of(
                "Quero comprar o Decor e receber o link da agenda?",
                "Quero falar com a arquiteta e saber o link da agenda.");
        String answer = "Perfeito, posso seguir com o seu pedido ou chamar a arquiteta.";
        for (String message : messages) {
            MemoryConversation conversations = new MemoryConversation();
            conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                    .selectService("DECOR_INTERIORES", NOW);
            MemoryTranscript transcript = new MemoryTranscript();
            CapturingSessions sessions = new CapturingSessions(
                    "{\"message\":\"" + answer + "\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
            ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                    new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                    transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                    Clock.fixed(NOW, ZoneOffset.UTC));
            String booking = "https://calendar.app.google/fixture-booking";
            orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                    handoffView("unit-1", "Sala", "HANDOFF_READY", booking, null, 1,
                            NOW.minusSeconds(60), NOW.minusSeconds(30))));

            ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                    "mixed-intent-" + Math.abs(message.hashCode()), "poc:ana",
                    ReceptionMessageType.TEXT, message, NOW.plusSeconds(5)));

            assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
            assertThat(receipt.output().message()).contains(answer)
                    .doesNotContain(booking, "já foi encaminhado", "Ainda não há link da agenda confirmado");
            assertThat(sessions.chatCalls).isOne();
            assertThat(sessions.lastInput).isEqualTo(message);
            assertThat(transcript.messages).filteredOn(outbound ->
                    outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                    .allSatisfy(outbound -> assertThat(outbound.text()).doesNotContain(booking, "https://"));
        }
    }

    @Test
    void pendingUnitQueryNeverExposesAnotherUnitOrPreviousPurchaseLinkInReplyOrSimulator() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-a", "Sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        String previous = "https://calendar.app.google/fixture-old-purchase";
        String sala = "https://calendar.app.google/fixture-booking-sala";
        String quarto = "https://calendar.app.google/fixture-booking-quarto";
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-old", "Varanda", "HANDOFF_READY", previous, null, 1,
                        NOW.minusSeconds(180), NOW.minusSeconds(150)),
                handoffView("unit-a", "Sala", "HANDOFF_READY", sala, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90)),
                handoffView("unit-b", "Quarto", "QUEUED", quarto, "RECIPIENT_UNAVAILABLE", 1,
                        NOW.minusSeconds(60), null)));
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(
                currentOrder("unit-a", "Sala", "unit-b", "Quarto")));
        orchestrator.setContractingOrderGateway(orders);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "unit-specific-pending", "poc:ana", ReceptionMessageType.TEXT,
                "Qual o link da agenda do Quarto?", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains("Decor Interiores (Quarto)", "ainda não foi enviado", "número", "arquiteta")
                .doesNotContain(sala, quarto, previous, "Decor Interiores (Sala)",
                        "Decor Interiores (Varanda)", "já foi encaminhado");
        assertThat(sessions.chatCalls).isZero();
        verifyNoInteractions(privateLinks);
        assertThat(transcript.messages).filteredOn(outbound ->
                outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(outbound -> assertThat(outbound.text())
                        .contains("link da agenda de Decor Interiores (Quarto)")
                        .doesNotContain(sala, quarto, previous, "https://", "Decor Interiores (Sala)"));
    }

    @Test
    void salaDeJantarQueryWhenOnlySalaHasLinkDoesNotReturnTheSalaLink() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-sala", "Sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        String sala = "https://calendar.app.google/fixture-booking-sala";
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-sala", "Sala", "HANDOFF_READY", sala, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90))));
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(
                currentOrder("unit-sala", "Sala", "unit-jantar", "Sala de jantar")));
        orchestrator.setContractingOrderGateway(orders);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "sala-jantar-only-sala", "poc:ana", ReceptionMessageType.TEXT,
                "Me envie o link da agenda da sala de jantar", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain(sala, "Decor Interiores (Sala)", "já foi encaminhado");
        assertThat(sessions.chatCalls).isZero();
        verifyNoInteractions(privateLinks);
        assertThat(transcript.messages).filteredOn(outbound ->
                outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(outbound -> assertThat(outbound.text())
                        .doesNotContain(sala, "https://", "Decor Interiores (Sala)"));
    }

    @Test
    void numberedSalaQueryWhenOnlySala1HasLinkDoesNotReturnSala1Link() {
        String sala1 = "https://calendar.app.google/fixture-booking-sala-1";
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-sala-1", "Sala 1", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-sala-1", "Sala 1", "HANDOFF_READY", sala1, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90))));
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(
                currentOrder("unit-sala-1", "Sala 1", "unit-sala-2", "Sala 2")));
        orchestrator.setContractingOrderGateway(orders);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "sala-2-only-sala-1", "poc:ana", ReceptionMessageType.TEXT,
                "Me envie o link da agenda da Sala 2", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain(sala1, "Decor Interiores (Sala 1)", "já foi encaminhado");
        assertThat(sessions.chatCalls).isZero();
        verifyNoInteractions(privateLinks);
        assertThat(transcript.messages).filteredOn(outbound ->
                outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(outbound -> assertThat(outbound.text())
                        .doesNotContain(sala1, "https://", "Decor Interiores (Sala 1)"));
    }

    @Test
    void numberedSalaBriefingRequestWhenOnlySala1IsReleasedDoesNotReturnSala1Link() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "Sala 1", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        MemoryCharges charges = new MemoryCharges();
        charges.current = releasedCharge();
        String hashBefore = charges.current.briefingTokenHash();
        PaymentProperties properties = new PaymentProperties();
        properties.setBriefingBaseUrl("https://briefing.urbana.test");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        BriefingLinkDeliveryService linkDelivery = new BriefingLinkDeliveryService(
                conversations, charges, new EmptyJointCharges(), properties);
        BriefingRetentionGateway retentions = mock(BriefingRetentionGateway.class);
        when(retentions.findByContractingUnitId(anyString())).thenReturn(Optional.empty());
        linkDelivery.setBriefingRetentionGateway(retentions);
        orchestrator.setBriefingLinkDeliveryService(linkDelivery);
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "briefing-sala-2-only-sala-1", "poc:ana", ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing da Sala 2?", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains("Não encontrei uma ficha do ambiente (briefing)", "Sala 1")
                .doesNotContain("https://", "briefing/");
        assertThat(sessions.chatCalls).isZero();
        verifyNoInteractions(privateLinks);
        assertThat(charges.current.briefingTokenHash()).isEqualTo(hashBefore);
    }

    @Test
    void salaAndSalaDeJantarCoexistingKeepExactQueryGenericAndSimulatorSeparation() {
        String sala = "https://calendar.app.google/fixture-booking-sala";
        String jantar = "https://calendar.app.google/fixture-booking-sala-jantar";
        List<SchedulingHandoffService.SchedulingHandoffView> handoffs = List.of(
                handoffView("unit-sala", "Sala", "HANDOFF_READY", sala, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90)),
                handoffView("unit-jantar", "Sala de jantar", "QUEUED", jantar,
                        "RECIPIENT_UNAVAILABLE", 1, NOW.minusSeconds(60), null));

        SalaScenario pending = salaSchedulingScenario(handoffs);
        ReceptionOrchestrator.TurnReceipt pendingReceipt = pending.orchestrator().process(
                new InboundConversationEvent("sala-jantar-coexisting-pending", "poc:ana",
                        ReceptionMessageType.TEXT,
                        "Me envie o link da agenda da sala de jantar", NOW.plusSeconds(5)));
        assertThat(pendingReceipt.output().message())
                .contains("Decor Interiores (Sala de jantar)", "ainda não foi enviado", "número")
                .doesNotContain("Decor Interiores (Sala)", sala, jantar, "já foi encaminhado");
        verifyNoInteractions(pending.privateLinks());

        SalaScenario exact = salaSchedulingScenario(handoffs);
        ReceptionOrchestrator.TurnReceipt exactReceipt = exact.orchestrator().process(
                new InboundConversationEvent("sala-exact-please", "poc:ana",
                        ReceptionMessageType.TEXT,
                        "Me envie o link da agenda da Sala, por favor", NOW.plusSeconds(5)));
        assertThat(exactReceipt.output().message())
                .contains("Decor Interiores (Sala)", sala, "já foi encaminhado")
                .doesNotContain("Sala de jantar", jantar);
        verify(exact.privateLinks()).showSchedulingInSimulator(
                exact.conversation(), "Decor Interiores (Sala)", sala);
        verifyNoMoreInteractions(exact.privateLinks());

        SalaScenario generic = salaSchedulingScenario(handoffs);
        ReceptionOrchestrator.TurnReceipt genericReceipt = generic.orchestrator().process(
                new InboundConversationEvent("sala-jantar-generic", "poc:ana",
                        ReceptionMessageType.TEXT,
                        "Pode reenviar o link da agenda?", NOW.plusSeconds(5)));
        assertThat(genericReceipt.output().message())
                .contains("Decor Interiores (Sala)", sala, "já foi encaminhado")
                .contains("Decor Interiores (Sala de jantar)", "ainda não foi enviado")
                .doesNotContain(jantar);
        verify(generic.privateLinks()).showSchedulingInSimulator(
                generic.conversation(), "Decor Interiores (Sala)", sala);
        verifyNoMoreInteractions(generic.privateLinks());

        SalaScenario service = salaSchedulingScenario(handoffs);
        ReceptionOrchestrator.TurnReceipt serviceReceipt = service.orchestrator().process(
                new InboundConversationEvent("sala-jantar-explicit-service", "poc:ana",
                        ReceptionMessageType.TEXT,
                        "Me envie o link da agenda do Decor Interiores", NOW.plusSeconds(5)));
        assertThat(serviceReceipt.output().message())
                .contains("Decor Interiores (Sala)", sala, "já foi encaminhado")
                .contains("Decor Interiores (Sala de jantar)", "ainda não foi enviado")
                .doesNotContain(jantar);
        verify(service.privateLinks()).showSchedulingInSimulator(
                service.conversation(), "Decor Interiores (Sala)", sala);
        verifyNoMoreInteractions(service.privateLinks());
    }

    @Test
    void explicitServiceQueryStillReturnsTheSingleConfirmedUnit() {
        String sala = "https://calendar.app.google/fixture-booking-sala";
        SalaScenario service = salaSchedulingScenario(List.of(
                handoffView("unit-sala", "Sala", "HANDOFF_READY", sala, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90))));

        ReceptionOrchestrator.TurnReceipt receipt = service.orchestrator().process(
                new InboundConversationEvent("explicit-service-query", "poc:ana",
                        ReceptionMessageType.TEXT,
                        "Me envie o link da agenda do Decor Interiores", NOW.plusSeconds(5)));

        assertThat(receipt.output().message())
                .contains("Decor Interiores (Sala)", sala, "já foi encaminhado")
                .doesNotContain("já foi encaminhado para outra unidade");
        verify(service.privateLinks()).showSchedulingInSimulator(
                service.conversation(), "Decor Interiores (Sala)", sala);
        verifyNoMoreInteractions(service.privateLinks());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Para a Sala 2, pode reenviar o link da agenda?",
            "Sala 2, pode reenviar o link da agenda?",
            "Da Sala 2, pode reenviar o link da agenda?",
            "Sobre a Sala 2, pode reenviar o link da agenda?",
            "Pode reenviar, por favor, para a Sala 2 o link da agenda?",
            "Pode reenviar o link da agenda? Sala 2, por favor."
    })
    void leadingEnvironmentMissingNeverReturnsSiblingLink(String query) {
        String link = "https://calendar.app.google/fixture-booking-sala-1";
        SalaScenario scenario = numberedSalaScenario("unit-sala-1", "Sala 1",
                "unit-sala-2", "Sala 2", List.of(
                        handoffView("unit-sala-1", "Sala 1", "HANDOFF_READY", link, null, 1,
                                NOW.minusSeconds(120), NOW.minusSeconds(90))));
        var receipt = scenario.orchestrator().process(new InboundConversationEvent(
                "leading-missing", "poc:ana", ReceptionMessageType.TEXT,
                query, NOW.plusSeconds(5)));
        assertThat(receipt.output().message()).contains("Ainda não há link da agenda confirmado")
                .doesNotContain(link);
        assertThat(scenario.sessions().chatCalls).isZero();
        verifyNoInteractions(scenario.privateLinks());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Para a Sala 2, pode reenviar o link da agenda?",
            "Sala 2, pode reenviar o link da agenda?",
            "Da Sala 2, pode reenviar o link da agenda?",
            "Sobre a Sala 2, pode reenviar o link da agenda?",
            "Pode reenviar, por favor, para a Sala 2 o link da agenda?",
            "Pode reenviar o link da agenda? Sala 2, por favor."
    })
    void leadingEnvironmentSelectsOnlyTheRequestedLink(String query) {
        String first = "https://calendar.app.google/fixture-booking-sala-1";
        String second = "https://calendar.app.google/fixture-booking-sala-2";
        SalaScenario scenario = numberedSalaScenario("unit-sala-1", "Sala 1",
                "unit-sala-2", "Sala 2", List.of(
                        handoffView("unit-sala-1", "Sala 1", "HANDOFF_READY", first, null, 1,
                                NOW.minusSeconds(120), NOW.minusSeconds(90)),
                        handoffView("unit-sala-2", "Sala 2", "HANDOFF_READY", second, null, 1,
                                NOW.minusSeconds(90), NOW.minusSeconds(60))));
        var receipt = scenario.orchestrator().process(new InboundConversationEvent(
                "leading-ready", "poc:ana", ReceptionMessageType.TEXT,
                query, NOW.plusSeconds(5)));
        assertThat(receipt.output().message()).contains(second).doesNotContain(first);
        verify(scenario.privateLinks()).showSchedulingInSimulator(
                scenario.conversation(), "Decor Interiores (Sala 2)", second);
        verifyNoMoreInteractions(scenario.privateLinks());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Oi, tudo bem? Me manda o link da agenda da Sala 1?",
            "Bom dia, pode mandar o link da agenda da Sala 1?"})
    void greetingSelectsOnlyTheRequestedLink(String query) {
        String first = "https://calendar.app.google/fixture-booking-sala-3";
        String second = "https://calendar.app.google/fixture-booking-sala-1";
        SalaScenario scenario = numberedSalaScenario("unit-sala-3", "Sala 3",
                "unit-sala-1", "Sala 1", List.of(
                        handoffView("unit-sala-3", "Sala 3", "HANDOFF_READY", first, null, 1,
                                NOW.minusSeconds(120), NOW.minusSeconds(90)),
                        handoffView("unit-sala-1", "Sala 1", "HANDOFF_READY", second, null, 1,
                                NOW.minusSeconds(90), NOW.minusSeconds(60))));
        var receipt = scenario.orchestrator().process(new InboundConversationEvent(
                "leading-ready", "poc:ana", ReceptionMessageType.TEXT,
                query, NOW.plusSeconds(5)));
        assertThat(receipt.output().message()).contains(second).doesNotContain(first);
        verify(scenario.privateLinks()).showSchedulingInSimulator(
                scenario.conversation(), "Decor Interiores (Sala 1)", second);
        verifyNoMoreInteractions(scenario.privateLinks());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Me envie o link da agenda da Sala A", "Para a Sala A, envie o link da agenda"})
    void letteredEnvironmentMissingNeverReturnsSiblingLink(String query) {
        String link = "https://calendar.app.google/fixture-booking-sala-1";
        SalaScenario scenario = numberedSalaScenario("unit-sala-1", "Sala",
                "unit-sala-2", "Sala A", List.of(
                        handoffView("unit-sala-1", "Sala", "HANDOFF_READY", link, null, 1,
                                NOW.minusSeconds(120), NOW.minusSeconds(90))));
        var receipt = scenario.orchestrator().process(new InboundConversationEvent(
                "leading-missing", "poc:ana", ReceptionMessageType.TEXT,
                query, NOW.plusSeconds(5)));
        assertThat(receipt.output().message()).contains("Ainda não há link da agenda confirmado")
                .doesNotContain(link);
        assertThat(scenario.sessions().chatCalls).isZero();
        verifyNoInteractions(scenario.privateLinks());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Me envie o link da agenda da Sala A", "Para a Sala A, envie o link da agenda"})
    void letteredEnvironmentSelectsOnlyTheRequestedLink(String query) {
        String first = "https://calendar.app.google/fixture-booking-sala-1";
        String second = "https://calendar.app.google/fixture-booking-sala-2";
        SalaScenario scenario = numberedSalaScenario("unit-sala-1", "Sala",
                "unit-sala-2", "Sala A", List.of(
                        handoffView("unit-sala-1", "Sala", "HANDOFF_READY", first, null, 1,
                                NOW.minusSeconds(120), NOW.minusSeconds(90)),
                        handoffView("unit-sala-2", "Sala A", "HANDOFF_READY", second, null, 1,
                                NOW.minusSeconds(90), NOW.minusSeconds(60))));
        var receipt = scenario.orchestrator().process(new InboundConversationEvent(
                "leading-ready", "poc:ana", ReceptionMessageType.TEXT,
                query, NOW.plusSeconds(5)));
        assertThat(receipt.output().message()).contains(second).doesNotContain(first);
        verify(scenario.privateLinks()).showSchedulingInSimulator(
                scenario.conversation(), "Decor Interiores (Sala A)", second);
        verifyNoMoreInteractions(scenario.privateLinks());
    }

    @Test
    void numberedSalaOnlySala1AvailableDoesNotReturnSala1Link() {
        String sala1 = "https://calendar.app.google/fixture-booking-sala-1";
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-sala-1", "Sala 1", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-sala-1", "Sala 1", "HANDOFF_READY", sala1, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90))));
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(
                currentOrder("unit-sala-1", "Sala 1", "unit-sala-2", "Sala 2")));
        orchestrator.setContractingOrderGateway(orders);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "sala-2-only-sala-1", "poc:ana", ReceptionMessageType.TEXT,
                "Me envie o link da agenda da Sala 2", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain(sala1, "Decor Interiores (Sala 1)", "já foi encaminhado");
        assertThat(sessions.chatCalls).isZero();
        verifyNoInteractions(privateLinks);
        assertThat(transcript.messages).filteredOn(outbound ->
                outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(outbound -> assertThat(outbound.text())
                        .doesNotContain(sala1, "https://", "Decor Interiores (Sala 1)"));
    }

    @Test
    void numberedSalaQueryWhenSala2IsAvailableReturnsSala2LinkOnly() {
        String sala1 = "https://calendar.app.google/fixture-booking-sala-1";
        String sala2 = "https://calendar.app.google/fixture-booking-sala-2";
        SalaScenario scenario = numberedSalaScenario("unit-sala-1", "Sala 1",
                "unit-sala-2", "Sala 2", List.of(
                        handoffView("unit-sala-1", "Sala 1", "HANDOFF_READY", sala1, null, 1,
                                NOW.minusSeconds(120), NOW.minusSeconds(90)),
                        handoffView("unit-sala-2", "Sala 2", "HANDOFF_READY", sala2, null, 1,
                                NOW.minusSeconds(90), NOW.minusSeconds(60))));

        ReceptionOrchestrator.TurnReceipt receipt = scenario.orchestrator().process(
                new InboundConversationEvent("numbered-sala-2-ready", "poc:ana",
                        ReceptionMessageType.TEXT,
                        "Me envie o link da agenda da Sala 2", NOW.plusSeconds(5)));

        assertThat(receipt.output().message())
                .contains("Decor Interiores (Sala 2)", sala2, "já foi encaminhado")
                .doesNotContain("Decor Interiores (Sala 1)", sala1, "Decor Interiores (Sala 10)");
        verify(scenario.privateLinks()).showSchedulingInSimulator(
                scenario.conversation(), "Decor Interiores (Sala 2)", sala2);
        verifyNoMoreInteractions(scenario.privateLinks());
    }

    @Test
    void numberedSala10KeepsExactPendingGenericAndServiceQueriesScoped() {
        String sala1 = "https://calendar.app.google/fixture-booking-sala-1";
        String sala10 = "https://calendar.app.google/fixture-booking-sala-10";
        List<SchedulingHandoffService.SchedulingHandoffView> handoffs = List.of(
                handoffView("unit-sala-1", "Sala 1", "HANDOFF_READY", sala1, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90)),
                handoffView("unit-sala-10", "Sala 10", "QUEUED", sala10,
                        "RECIPIENT_UNAVAILABLE", 1, NOW.minusSeconds(60), null));

        SalaScenario pending = numberedSalaScenario("unit-sala-1", "Sala 1",
                "unit-sala-10", "Sala 10", handoffs);
        ReceptionOrchestrator.TurnReceipt pendingReceipt = pending.orchestrator().process(
                new InboundConversationEvent("numbered-sala-10-pending", "poc:ana",
                        ReceptionMessageType.TEXT,
                        "Me envie o link da agenda da Sala 10", NOW.plusSeconds(5)));
        assertThat(pendingReceipt.output().message())
                .contains("Decor Interiores (Sala 10)", "ainda não foi enviado", "número")
                .doesNotContain("Decor Interiores (Sala 1)", sala1, sala10, "já foi encaminhado");
        verifyNoInteractions(pending.privateLinks());

        SalaScenario exact = numberedSalaScenario("unit-sala-1", "Sala 1",
                "unit-sala-10", "Sala 10", handoffs);
        ReceptionOrchestrator.TurnReceipt exactReceipt = exact.orchestrator().process(
                new InboundConversationEvent("numbered-sala-1-exact", "poc:ana",
                        ReceptionMessageType.TEXT,
                        "Me envie o link da agenda da Sala 1, por favor", NOW.plusSeconds(5)));
        assertThat(exactReceipt.output().message())
                .contains("Decor Interiores (Sala 1)", sala1, "já foi encaminhado")
                .doesNotContain("Decor Interiores (Sala 10)", sala10);
        verify(exact.privateLinks()).showSchedulingInSimulator(
                exact.conversation(), "Decor Interiores (Sala 1)", sala1);
        verifyNoMoreInteractions(exact.privateLinks());

        for (String query : List.of("Pode reenviar o link da agenda?",
                "Me envie o link da agenda do Decor Interiores")) {
            SalaScenario scenario = numberedSalaScenario("unit-sala-1", "Sala 1",
                    "unit-sala-10", "Sala 10", handoffs);
            ReceptionOrchestrator.TurnReceipt receipt = scenario.orchestrator().process(
                    new InboundConversationEvent("numbered-sala-" + Math.abs(query.hashCode()),
                            "poc:ana", ReceptionMessageType.TEXT, query, NOW.plusSeconds(5)));
            assertThat(receipt.output().message())
                    .contains("Decor Interiores (Sala 1)", sala1, "já foi encaminhado")
                    .contains("Decor Interiores (Sala 10)", "ainda não foi enviado")
                    .doesNotContain(sala10);
            verify(scenario.privateLinks()).showSchedulingInSimulator(
                    scenario.conversation(), "Decor Interiores (Sala 1)", sala1);
            verifyNoMoreInteractions(scenario.privateLinks());
        }
    }

    @Test
    void multiWordPendingUnitQueryNeverReturnsSiblingLinkInReplyOrSimulator() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-estar", "Sala de estar", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        String estar = "https://calendar.app.google/fixture-sala-estar";
        String jantar = "https://calendar.app.google/fixture-sala-jantar";
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-estar", "Sala de estar", "HANDOFF_READY", estar, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90)),
                handoffView("unit-jantar", "Sala de jantar", "QUEUED", jantar,
                        "RECIPIENT_UNAVAILABLE", 1, NOW.minusSeconds(60), null)));
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(
                currentOrder("unit-estar", "Sala de estar", "unit-jantar", "Sala de jantar")));
        orchestrator.setContractingOrderGateway(orders);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "multiword-pending", "poc:ana", ReceptionMessageType.TEXT,
                "Me envie o link da agenda da sala de jantar", NOW.plusSeconds(5)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(receipt.output().message())
                .contains("Decor Interiores (Sala de jantar)", "ainda não foi enviado", "número")
                .doesNotContain("Sala de estar", estar, jantar, "já foi encaminhado");
        assertThat(sessions.chatCalls).isZero();
        verifyNoInteractions(privateLinks);
        assertThat(transcript.messages).filteredOn(outbound ->
                outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(outbound -> assertThat(outbound.text())
                        .contains("Sala de jantar")
                        .doesNotContain("Sala de estar", estar, jantar, "https://"));
    }

    @Test
    void missingAndAmbiguousMultiWordUnitsNeverFallBackToSiblingLink() {
        String estar = "https://calendar.app.google/fixture-sala-estar";
        String jantar = "https://calendar.app.google/fixture-sala-jantar";
        List<SchedulingHandoffService.SchedulingHandoffView> estarOnly = List.of(
                handoffView("unit-estar", "Sala de estar", "HANDOFF_READY", estar, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90)));
        List<SchedulingHandoffService.SchedulingHandoffView> both = List.of(
                handoffView("unit-estar", "Sala de estar", "HANDOFF_READY", estar, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90)),
                handoffView("unit-jantar", "Sala de jantar", "QUEUED", jantar,
                        "RECIPIENT_UNAVAILABLE", 1, NOW.minusSeconds(60), null));

        for (var scenario : List.of(
                new MultiWordScenario(estarOnly, "Me envie o link da agenda da sala de jantar"),
                new MultiWordScenario(both, "Me envie o link da agenda da sala"))) {
            MemoryConversation conversations = new MemoryConversation();
            conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                    .bindContractingUnit("unit-estar", "Sala de estar", "message-environment", NOW)
                    .selectService("DECOR_INTERIORES", NOW);
            MemoryTranscript transcript = new MemoryTranscript();
            CapturingSessions sessions = new CapturingSessions("unused");
            PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
            ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                    new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                    transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                    Clock.fixed(NOW, ZoneOffset.UTC));
            orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> scenario.handoffs());
            ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
            when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(
                    currentOrder("unit-estar", "Sala de estar", "unit-jantar", "Sala de jantar")));
            orchestrator.setContractingOrderGateway(orders);
            orchestrator.setPrivateLinkDelivery(privateLinks);

            ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                    "multiword-" + Math.abs(scenario.query().hashCode()), "poc:ana",
                    ReceptionMessageType.TEXT, scenario.query(), NOW.plusSeconds(5)));

            assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
            assertThat(receipt.output().message())
                    .contains("Ainda não há link da agenda confirmado")
                    .doesNotContain("Sala de estar", "Sala de jantar", estar, jantar, "já foi encaminhado");
            assertThat(sessions.chatCalls).isZero();
            verifyNoInteractions(privateLinks);
            assertThat(transcript.messages).filteredOn(outbound ->
                    outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                    .singleElement().satisfies(outbound -> assertThat(outbound.text())
                            .doesNotContain("Sala de estar", "Sala de jantar", estar, jantar, "https://"));
        }
    }

    @Test
    void missingOrderUsesCurrentUnitIdentifierAndKeepsLegacyConversationFallback() {
        String oldLink = "https://calendar.app.google/fixture-previous-purchase";
        String currentLink = "https://calendar.app.google/fixture-current-pending";
        MemoryConversation current = new MemoryConversation();
        current.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-current", "Quarto", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript currentTranscript = new MemoryTranscript();
        ReceptionOrchestrator currentOrchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new CapturingSessions("unused"), new MemoryLinks()), current,
                new MemoryFacts(), currentTranscript, new MemoryTurns(), new CommercialPolicyService(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));
        currentOrchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-old", "Varanda", "HANDOFF_READY", oldLink, null, 1,
                        NOW.minusSeconds(180), NOW.minusSeconds(150)),
                handoffView("unit-current", "Quarto", "QUEUED", currentLink,
                        "RECIPIENT_UNAVAILABLE", 1, NOW.minusSeconds(60), null)));
        ContractingOrderGateway emptyOrders = mock(ContractingOrderGateway.class);
        when(emptyOrders.findByConversationId("conversation-1")).thenReturn(Optional.empty());
        currentOrchestrator.setContractingOrderGateway(emptyOrders);

        ReceptionOrchestrator.TurnReceipt currentReceipt = currentOrchestrator.process(
                new InboundConversationEvent("missing-order-current-unit", "poc:ana",
                        ReceptionMessageType.TEXT, "Pode reenviar o link da agenda?", NOW.plusSeconds(5)));

        assertThat(currentReceipt.output().message())
                .contains("Decor Interiores (Quarto)", "ainda não foi enviado")
                .doesNotContain("Decor Interiores (Varanda)", oldLink, currentLink, "já foi encaminhado");
        assertThat(currentTranscript.messages).filteredOn(outbound ->
                outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(outbound -> assertThat(outbound.text())
                        .doesNotContain(oldLink, currentLink, "https://"));

        String legacyLink = "https://calendar.app.google/fixture-legacy";
        MemoryConversation legacy = new MemoryConversation();
        legacy.value = ReceptionConversation.start("conversation-legacy", "poc:bia", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript legacyTranscript = new MemoryTranscript();
        PrivateLinkDelivery legacySimulator = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator legacyOrchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new CapturingSessions("unused"), new MemoryLinks()), legacy,
                new MemoryFacts(), legacyTranscript, new MemoryTurns(), new CommercialPolicyService(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));
        legacyOrchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-legacy", "Varanda", "HANDOFF_READY", legacyLink, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90))));
        ContractingOrderGateway legacyOrders = mock(ContractingOrderGateway.class);
        when(legacyOrders.findByConversationId("conversation-legacy")).thenReturn(Optional.empty());
        legacyOrchestrator.setContractingOrderGateway(legacyOrders);
        legacyOrchestrator.setPrivateLinkDelivery(legacySimulator);

        ReceptionOrchestrator.TurnReceipt legacyReceipt = legacyOrchestrator.process(
                new InboundConversationEvent("missing-order-legacy", "poc:bia",
                        ReceptionMessageType.TEXT, "Pode reenviar o link da agenda?", NOW.plusSeconds(5)));

        assertThat(legacyReceipt.output().message())
                .contains("Decor Interiores (Varanda)", legacyLink, "já foi encaminhado");
        verify(legacySimulator).showSchedulingInSimulator(
                legacy.value, "Decor Interiores (Varanda)", legacyLink);
        verifyNoMoreInteractions(legacySimulator);
    }

    @Test
    void genericQueryAndSimulatorUseOnlyTheCurrentPurchaseConfirmedLinks() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-a", "Sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        String previous = "https://calendar.app.google/fixture-old-purchase";
        String sala = "https://calendar.app.google/fixture-booking-sala";
        String quarto = "https://calendar.app.google/fixture-booking-quarto";
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-old", "Varanda", "HANDOFF_READY", previous, null, 1,
                        NOW.minusSeconds(180), NOW.minusSeconds(150)),
                handoffView("unit-a", "Sala", "HANDOFF_READY", sala, null, 1,
                        NOW.minusSeconds(120), NOW.minusSeconds(90)),
                handoffView("unit-b", "Quarto", "QUEUED", quarto, "RECIPIENT_UNAVAILABLE", 1,
                        NOW.minusSeconds(60), null)));
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(
                currentOrder("unit-a", "Sala", "unit-b", "Quarto")));
        orchestrator.setContractingOrderGateway(orders);
        orchestrator.setPrivateLinkDelivery(privateLinks);

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "generic-current-purchase", "poc:ana", ReceptionMessageType.TEXT,
                "Pode reenviar o link da agenda?", NOW.plusSeconds(5)));

        assertThat(receipt.output().message())
                .contains("Decor Interiores (Sala)", sala, "já foi encaminhado")
                .contains("Decor Interiores (Quarto)", "ainda não foi enviado")
                .doesNotContain(previous, quarto, "Decor Interiores (Varanda)");
        verify(privateLinks).showSchedulingInSimulator(
                conversations.value, "Decor Interiores (Sala)", sala);
        verifyNoMoreInteractions(privateLinks);
        assertThat(transcript.messages).filteredOn(outbound ->
                outbound.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(outbound -> assertThat(outbound.text())
                        .doesNotContain(sala, quarto, previous, "https://"));
    }

    @Test
    void latestHandoffRevisionFiltersBothChannelAndSimulatorLinks() {
        List<SchedulingHandoffService.SchedulingHandoffView> pendingLatest = List.of(
                handoffView("unit-1", "Sala", "HANDOFF_READY",
                        "https://calendar.app.google/fixture-old", null, 1, NOW, NOW),
                handoffView("unit-1", "Sala", "QUEUED",
                        "https://calendar.app.google/fixture-new", "RECIPIENT_UNAVAILABLE", 2, NOW, null));
        PendingSchedulingScenario pending = schedulingScenario(pendingLatest);
        ReceptionOrchestrator.TurnReceipt pendingReceipt = pending.orchestrator().process(
                new InboundConversationEvent("latest-pending", "poc:ana", ReceptionMessageType.TEXT,
                        "Pode reenviar o link da agenda?", NOW.plusSeconds(5)));
        assertThat(pendingReceipt.output().message())
                .contains("Decor Interiores (Sala)", "ainda não foi enviado")
                .doesNotContain("fixture-old", "fixture-new", "já foi encaminhado");
        verifyNoInteractions(pending.privateLinks());

        String oldLink = "https://calendar.app.google/fixture-old";
        String newLink = "https://calendar.app.google/fixture-new";
        List<SchedulingHandoffService.SchedulingHandoffView> readyLatest = List.of(
                handoffView("unit-1", "Sala", "HANDOFF_READY", oldLink, null, 1, NOW, NOW),
                handoffView("unit-1", "Sala", "HANDOFF_READY", newLink, null, 2, NOW, NOW));
        PendingSchedulingScenario ready = schedulingScenario(readyLatest);
        ReceptionOrchestrator.TurnReceipt readyReceipt = ready.orchestrator().process(
                new InboundConversationEvent("latest-ready", "poc:ana", ReceptionMessageType.TEXT,
                        "Pode reenviar o link da agenda?", NOW.plusSeconds(5)));
        assertThat(readyReceipt.output().message())
                .contains("Decor Interiores (Sala)", newLink, "já foi encaminhado")
                .doesNotContain(oldLink);
        verify(ready.privateLinks()).showSchedulingInSimulator(
                ready.conversation(), "Decor Interiores (Sala)", newLink);
        verifyNoMoreInteractions(ready.privateLinks());
    }

    @Test
    void humanModeKeepsAgendaQuerySilentAndStillAnswersThe118StatusQuery() {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .requestHumanHandoff("cliente pediu uma pessoa", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        String booking = "https://calendar.app.google/fixture-booking";
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> List.of(
                handoffView("unit-1", "Sala", "HANDOFF_READY", booking, null, 1,
                        NOW.minusSeconds(60), NOW.minusSeconds(30))));

        ReceptionOrchestrator.TurnReceipt agenda = orchestrator.process(new InboundConversationEvent(
                "human-agenda-query", "poc:ana", ReceptionMessageType.TEXT,
                "Pode reenviar o link da agenda?", NOW.plusSeconds(5)));
        ReceptionOrchestrator.TurnReceipt status = orchestrator.process(new InboundConversationEvent(
                "human-status-query", "poc:ana", ReceptionMessageType.TEXT,
                "Qual o status do atendimento?", NOW.plusSeconds(10)));

        assertThat(agenda.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(agenda.output()).isNull();
        assertThat(status.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(status.output().message())
                .contains("continua com a equipe neste WhatsApp", "Ainda não há previsão de resposta",
                        "Não precisa repetir seu pedido")
                .doesNotContain(booking, "link da agenda", "já foi encaminhado");
        assertThat(sessions.chatCalls).isZero();
        assertThat(transcript.messages).allSatisfy(message ->
                assertThat(message.text()).doesNotContain(booking, "https://", "já foi encaminhado"));
    }

    @Test
    void validatesBatchPresenceAndContactOwnershipBeforePersistingAnything() {
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new FakeSessions("unused"), new MemoryLinks()), new MemoryConversation(),
                new MemoryFacts(), new MemoryTranscript(), new MemoryTurns(), TestTermsDocuments.service(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));
        assertThatThrownBy(() -> orchestrator.processBatch(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> orchestrator.processBatch(List.of())).isInstanceOf(IllegalArgumentException.class);
        InboundConversationEvent first = new InboundConversationEvent("batch-a", "poc:ana", ReceptionMessageType.TEXT,
                "oi", NOW);
        InboundConversationEvent second = new InboundConversationEvent("batch-b", "poc:bia", ReceptionMessageType.TEXT,
                "oi", NOW);
        List<InboundConversationEvent> differentContacts = List.of(first, second);
        assertThatThrownBy(() -> orchestrator.processBatch(differentContacts))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("multiple contacts");
    }

    private static SchedulingHandoffService.SchedulingHandoffView handoffView(
            String unit, String environment, String status, String bookingUrl, String blockedReason,
            long revision, Instant queuedAt, Instant sentAt) {
        boolean ready = "HANDOFF_READY".equals(status);
        return new SchedulingHandoffService.SchedulingHandoffView(
                "handoff-" + unit + "-r" + revision, "briefing-" + unit, revision,
                "charge-" + unit, unit, "DECOR_INTERIORES", "Decor Interiores", environment,
                bookingUrl, status, queuedAt, sentAt, ready ? sentAt : null, blockedReason,
                sentAt, 1, ready);
    }

    private static ContractingOrder currentOrder(String firstUnit, String firstEnvironment,
                                                 String secondUnit, String secondEnvironment) {
        return ContractingOrder.open("order-current", "conversation-1", "poc:ana", NOW)
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", firstEnvironment,
                        "source-1", firstUnit, new java.math.BigDecimal("400.00"), NOW)
                .addItem("item-2", "DECOR_INTERIORES", "Decor Interiores", secondEnvironment,
                        "source-2", secondUnit, new java.math.BigDecimal("400.00"), NOW.plusSeconds(1));
    }

    private static PendingSchedulingScenario schedulingScenario(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs) {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit("unit-1", "Sala", "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(new CapturingSessions("unused"), new MemoryLinks()), conversations,
                new MemoryFacts(), transcript, new MemoryTurns(), new CommercialPolicyService(),
                new ReceptionTurnCoordinator(), Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> handoffs);
        orchestrator.setPrivateLinkDelivery(privateLinks);
        return new PendingSchedulingScenario(orchestrator, conversations.value, privateLinks);
    }

    private record PendingSchedulingScenario(ReceptionOrchestrator orchestrator,
                                             ReceptionConversation conversation,
                                             PrivateLinkDelivery privateLinks) {
    }

    private record MultiWordScenario(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs, String query) {
    }

    private record SalaScenario(ReceptionOrchestrator orchestrator,
                                ReceptionConversation conversation,
                                PrivateLinkDelivery privateLinks,
                                MemoryTranscript transcript,
                                CapturingSessions sessions) {
    }

    private static SalaScenario salaSchedulingScenario(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs) {
        return numberedSalaScenario("unit-sala", "Sala", "unit-jantar", "Sala de jantar", handoffs);
    }

    private static SalaScenario numberedSalaScenario(
            String firstUnit, String firstName, String secondUnit, String secondName,
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs) {
        MemoryConversation conversations = new MemoryConversation();
        conversations.value = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .bindContractingUnit(firstUnit, firstName, "message-environment", NOW)
                .selectService("DECOR_INTERIORES", NOW);
        MemoryTranscript transcript = new MemoryTranscript();
        CapturingSessions sessions = new CapturingSessions("unused");
        PrivateLinkDelivery privateLinks = mock(PrivateLinkDelivery.class);
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks()), conversations, new MemoryFacts(),
                transcript, new MemoryTurns(), new CommercialPolicyService(), new ReceptionTurnCoordinator(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        orchestrator.setSchedulingHandoffLookup((contactId, conversationId) -> handoffs);
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(
                currentOrder(firstUnit, firstName, secondUnit, secondName)));
        orchestrator.setContractingOrderGateway(orders);
        orchestrator.setPrivateLinkDelivery(privateLinks);
        return new SalaScenario(orchestrator, conversations.value, privateLinks, transcript, sessions);
    }

    private static boolean awaitStatus(MemoryTurns turns, ReceptionTurnStatus expected, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (turns.values.values().stream().anyMatch(turn -> turn.status() == expected)) return true;
            Thread.sleep(10);
        }
        return turns.values.values().stream().anyMatch(turn -> turn.status() == expected);
    }

    private static boolean awaitMetric(ReceptionMetrics metrics, long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (metrics.snapshot().delayedTurns() == 1) return true;
            Thread.sleep(10);
        }
        return metrics.snapshot().delayedTurns() == 1;
    }

    private static class FakeSessions implements HermesSessionsGateway {
        final String response; int chatCalls; int createdSessions;
        Runnable beforeResponse = () -> { };
        FakeSessions(String response) { this.response = response; }
        @Override public String createSession(String contactId) { createdSessions++; return "session-1"; }
        @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
            chatCalls++;
            beforeResponse.run();
            return new HermesChatResult(sessionId, sessionId, response, AgentUsage.empty(), Map.of());
        }
        @Override public List<HermesHistoryMessage> history(String sessionId) { return List.of(); }
    }

    private static final class CapturingResumeGateway implements HermesResumeGateway {
        private final HermesResumeGateway.Action action;
        private final String message;
        int syncCalls;
        int decideCalls;
        boolean failSync;
        boolean incompleteReceipt;
        String nextStep = "NONE";
        ResumeContext context;

        private CapturingResumeGateway(HermesResumeGateway.Action action, String message) {
            this.action = action;
            this.message = message;
        }

        @Override
        public ContextSyncReceipt synchronize(String sessionId, ResumeContext context) {
            syncCalls++;
            this.context = context;
            if (failSync) {
                throw new IllegalStateException("provider failure must not cross boundary");
            }
            return new ContextSyncReceipt(context.resumeId(), context.lineageId(), sessionId,
                    context.checksum(), context.cursor(), incompleteReceipt
                            ? Math.max(0, context.watermark() - 1) : context.watermark());
        }

        @Override
        public ResumeDecision decide(String sessionId, ResumeCommand command) {
            decideCalls++;
            return new ResumeDecision(command.resumeId(), sessionId, action, nextStep, message,
                    context.messages().stream().map(ContextMessage::sourceMessageId).toList(),
                    action.name(), 1.0);
        }
    }

    private static final class CapturingSessions extends FakeSessions {
        String lastInput;
        CapturingSessions() {
            this("{\"message\":\"recovered\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
        }
        CapturingSessions(String response) {
            super(response);
        }
        @Override public HermesChatResult chat(String sessionId, HermesChatRequest request) {
            lastInput = request.input();
            return super.chat(sessionId, request);
        }
    }

    private static final class BlockingSessions extends FakeSessions {
        final CountDownLatch chatStarted = new CountDownLatch(1);
        final CountDownLatch releaseChat = new CountDownLatch(1);

        BlockingSessions() {
            super("{\"message\":\"slow response\",\"nextAction\":\"AWAIT_CUSTOMER\"}");
        }

        @Override
        public HermesChatResult chat(String sessionId, HermesChatRequest request) {
            chatCalls++;
            chatStarted.countDown();
            try {
                releaseChat.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("blocking chat interrupted", interrupted);
            }
            return new HermesChatResult(sessionId, sessionId, response, AgentUsage.empty(), Map.of());
        }
    }

    private static final class MemoryLinks implements AgentSessionLinkGateway {
        AgentSessionLink value;
        @Override public Optional<AgentSessionLink> findActiveByContactId(String contactId) { return Optional.ofNullable(value); }
        @Override public Optional<AgentSessionLink> findBySessionId(String sessionId) { return Optional.ofNullable(value); }
        @Override public AgentSessionLink createIfAbsent(AgentSessionLink link) { return value == null ? (value = link) : value; }
        @Override public AgentSessionLink touchActive(String contactId, String expectedSessionId, Instant lastUsedAt) { return value = value.touch(lastUsedAt); }
        @Override public AgentSessionLink replaceActive(String contactId, String expectedSessionId, AgentSessionLink replacement,
                                                         br.com.urbana.connect.domain.reception.model.SessionLinkStatus previousStatus) { return value = replacement; }
    }

    private static final class MemoryConversation implements ReceptionConversationGateway {
        ReceptionConversation value;
        @Override public Optional<ReceptionConversation> findByContactId(String contactId) { return Optional.ofNullable(value); }
        @Override public ReceptionConversation save(ReceptionConversation conversation) { return value = conversation; }
    }

    private static final class MemoryOrders implements ContractingOrderGateway {
        ContractingOrder value;

        @Override public Optional<ContractingOrder> findById(String id) {
            return value != null && value.id().equals(id) ? Optional.of(value) : Optional.empty();
        }
        @Override public Optional<ContractingOrder> findByConversationId(String conversationId) {
            return value != null && value.conversationId().equals(conversationId)
                    ? Optional.of(value) : Optional.empty();
        }
        @Override public Optional<ContractingOrder> findByContactId(String contactId) {
            return value != null && value.contactId().equals(contactId)
                    ? Optional.of(value) : Optional.empty();
        }
        @Override public List<ContractingOrder> findAllByConversationId(String conversationId) {
            return findByConversationId(conversationId).map(List::of).orElseGet(List::of);
        }
        @Override public Optional<ContractingOrder> findByContractingUnitId(String contractingUnitId) {
            return value != null && value.items().stream()
                    .anyMatch(item -> item.contractingUnitId().equals(contractingUnitId))
                    ? Optional.of(value) : Optional.empty();
        }
        @Override public ContractingOrder save(ContractingOrder order) { return value = order; }
    }

    private static PaymentCharge releasedCharge() {
        return PaymentCharge.pendingCreation("charge-1", "conversation-1", "poc:ana", "unit-1",
                        "DECOR_INTERIORES", "terms-1", "https://fixtures.urbana.local/terms",
                        new java.math.BigDecimal("400.00"), "old-hash", "idem-1", NOW)
                .activate(new AsaasPixCharge("pay-1", "PENDING",
                        "https://sandbox.asaas.com/i/pay-1", "PIX", null, null), NOW)
                .release("RECEIVED", NOW.plusSeconds(1));
    }

    private static final class MemoryCharges implements PaymentChargeGateway {
        private PaymentCharge current;

        @Override public Optional<PaymentCharge> findById(String id) { return Optional.ofNullable(current); }
        @Override public Optional<PaymentCharge> findByIdempotencyKey(String key) { return Optional.empty(); }
        @Override public Optional<PaymentCharge> findCurrentByContractingUnitId(String unitId) {
            return Optional.ofNullable(current);
        }
        @Override public Optional<PaymentCharge> findByProviderChargeId(String id) { return Optional.empty(); }
        @Override public Optional<PaymentCharge> findByBriefingTokenHash(String hash) {
            return current != null && current.briefingTokenHash().equals(hash)
                    ? Optional.of(current) : Optional.empty();
        }
        @Override public List<PaymentCharge> findByConversationId(String conversationId) {
            return current == null ? List.of() : List.of(current);
        }
        @Override public PaymentCharge create(PaymentCharge charge) { return current = charge; }
        @Override public PaymentCharge save(PaymentCharge charge) { return current = charge; }
        @Override public boolean markReleased(String chargeId, String providerStatus, Instant now) {
            return false;
        }
    }

    private static JointCharge releasedJointBriefing() {
        return JointCharge.pendingCreation("joint-1", "poc:ana", "conversation-1",
                        List.of(jointDraft("unit-1", "sala", "DECOR_INTERIORES", "Decor Interiores"),
                                jointDraft("unit-quarto", "quarto", "DECOR_PINTURA", "Decor Pintura")),
                        Map.of("unit-1", "hash-sala", "unit-quarto", "hash-quarto"),
                        "joint-idem", NOW)
                .activate(new AsaasPixCharge("pay-joint", "PENDING",
                        "https://sandbox.asaas.com/i/pay-joint", "PIX", null, null), NOW.plusSeconds(1))
                .makeCurrent(NOW.plusSeconds(2))
                .release(NOW.plusSeconds(3));
    }

    private static JointChargeItemDraft jointDraft(String unitId, String environment,
                                                   String serviceType, String serviceName) {
        return new JointChargeItemDraft(unitId, "conversation-1", serviceType, serviceName,
                environment, "environment-message-" + unitId, "terms-" + unitId,
                "https://fixtures.urbana.local/terms/" + serviceType.toLowerCase(),
                "v1", "acceptance-message-" + unitId, "acceptance-event-" + unitId,
                "Aceito os termos", NOW.minusSeconds(10), new java.math.BigDecimal("400.00"));
    }

    private static final class MemoryJointCharges implements JointChargeGateway {
        JointCharge current;

        private MemoryJointCharges(JointCharge current) {
            this.current = current;
        }

        @Override public Optional<JointCharge> findById(String id) {
            return current != null && current.id().equals(id) ? Optional.of(current) : Optional.empty();
        }
        @Override public Optional<JointCharge> findByIdempotencyKey(String key) { return Optional.empty(); }
        @Override public Optional<JointCharge> findCurrentByContactId(String contactId) {
            return Optional.ofNullable(current);
        }
        @Override public Optional<JointCharge> findByProviderChargeId(String id) { return Optional.empty(); }
        @Override public Optional<JointCharge> findByBriefingTokenHash(String hash) { return Optional.empty(); }
        @Override public List<JointCharge> findByContactId(String contactId) {
            return current == null ? List.of() : List.of(current);
        }
        @Override public JointCharge create(JointCharge charge) { return current = charge; }
        @Override public JointCharge save(JointCharge charge) { return current = charge; }
        @Override public boolean markReleased(String chargeId, String providerStatus, Instant now) {
            return false;
        }
    }

    private static final class EmptyJointCharges implements JointChargeGateway {
        @Override public Optional<JointCharge> findById(String id) { return Optional.empty(); }
        @Override public Optional<JointCharge> findByIdempotencyKey(String key) { return Optional.empty(); }
        @Override public Optional<JointCharge> findCurrentByContactId(String contactId) { return Optional.empty(); }
        @Override public Optional<JointCharge> findByProviderChargeId(String id) { return Optional.empty(); }
        @Override public Optional<JointCharge> findByBriefingTokenHash(String hash) { return Optional.empty(); }
        @Override public List<JointCharge> findByContactId(String contactId) { return List.of(); }
        @Override public JointCharge create(JointCharge charge) { return charge; }
        @Override public JointCharge save(JointCharge charge) { return charge; }
        @Override public boolean markReleased(String chargeId, String providerStatus, Instant now) {
            return false;
        }
    }

    private static final class MemoryPreferences implements NoticePreferenceGateway {
        private final Map<String, NoticePreference> values = new HashMap<>();

        void granted(String contactId, String contractingUnitId) {
            NoticePreference preference = new NoticePreference(
                    NoticePreference.idFor(contactId, contractingUnitId), contactId, contractingUnitId,
                    "conversation-1", "terms-1", NoticePreferenceStatus.GRANTED, NOW.minusSeconds(60),
                    "offer-message", "choice-message", "choice-event", "AVISOS SIM", NOW.minusSeconds(30), 1);
            values.put(preference.id(), preference);
        }

        @Override
        public Optional<NoticePreference> find(String contactId, String contractingUnitId) {
            return Optional.ofNullable(values.get(NoticePreference.idFor(contactId, contractingUnitId)));
        }

        @Override
        public NoticePreference offerIfAbsent(NoticePreference offer) {
            return values.computeIfAbsent(offer.id(), ignored -> offer);
        }

        @Override
        public Optional<NoticePreference> applyChoice(String id, long expectedVersion,
                                                      NoticePreference decision, Instant now) {
            NoticePreference current = values.get(id);
            if (current == null || current.version() != expectedVersion) {
                return Optional.empty();
            }
            values.put(id, decision);
            return Optional.of(decision);
        }
    }

    private static final class MutableFundsState implements AiFundsStateGateway {
        boolean exhausted;

        @Override
        public Optional<AiFundsState> find() {
            java.math.BigDecimal remaining = exhausted
                    ? java.math.BigDecimal.ZERO : new java.math.BigDecimal("10.00");
            return Optional.of(new AiFundsState(AiFundsState.SINGLETON_ID, 1L,
                    remaining, new java.math.BigDecimal("10.00"), java.math.BigDecimal.ZERO,
                    "2026-11", java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO,
                    false, exhausted, NOW, 1L));
        }

        @Override
        public AiFundsState save(AiFundsState state) {
            return state;
        }
    }

    private static final class ExhaustedFundsState implements AiFundsStateGateway {
        @Override
        public Optional<AiFundsState> find() {
            return Optional.of(new AiFundsState(AiFundsState.SINGLETON_ID, 1L,
                    java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO,
                    "2026-11", java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO,
                    false, true, NOW, 1L));
        }

        @Override
        public AiFundsState save(AiFundsState state) {
            return state;
        }
    }
    private static final class MemoryFacts implements CustomerFactGateway {
        int findCalls;
        int saveCalls;
        final List<CustomerFact> values = new ArrayList<>();
        @Override public List<CustomerFact> findCurrentByContactId(String contactId, Instant at) {
            findCalls++;
            return values.stream().filter(fact -> fact.contactId().equals(contactId)
                    && fact.isCurrentAt(at)).toList();
        }
        @Override public List<CustomerFact> findByContactId(String contactId) {
            findCalls++;
            return values.stream().filter(fact -> fact.contactId().equals(contactId)).toList();
        }
        @Override public CustomerFact save(CustomerFact fact) { saveCalls++; return fact; }
    }

    private static final class MemoryAudits implements TermsConsentAuditGateway {
        final Map<String, TermsConsentAudit> values = new HashMap<>();

        @Override public Optional<TermsConsentAudit> findByPresentationId(String presentationId) {
            return Optional.ofNullable(values.get(presentationId));
        }

        @Override public Optional<TermsConsentAudit> findPresented(String conversationId, String unitId) {
            return values.values().stream().filter(value -> value.conversationId().equals(conversationId)
                    && value.contractingUnitId().equals(unitId)
                    && value.status() == TermsConsentStatus.PRESENTED).findFirst();
        }

        @Override public TermsConsentAudit savePresentationIfAbsent(TermsConsentAudit audit) {
            return values.computeIfAbsent(audit.presentationId(), ignored -> audit);
        }

        @Override public TermsConsentAudit acceptIfPresented(String presentationId, String eventId,
                                                              String messageId, String text, long version, Instant at) {
            TermsConsentAudit current = values.get(presentationId);
            if (current == null) throw new IllegalStateException("missing presentation");
            TermsConsentAudit accepted = current.accept(messageId, eventId, text, at, version);
            values.put(presentationId, accepted);
            return accepted;
        }
    }

    private static final class MemoryInvocations implements DomainToolInvocationGateway {
        final List<DomainToolInvocation> values = new ArrayList<>();

        @Override public Optional<DomainToolInvocation> findByIdempotencyKey(String key) {
            return values.stream().filter(value -> value.idempotencyKey().equals(key)).findFirst();
        }

        @Override public DomainToolInvocation save(DomainToolInvocation invocation) {
            values.add(invocation);
            return invocation;
        }

        @Override public List<DomainToolInvocation> findByTurnId(String turnId) {
            return List.copyOf(values);
        }
    }

    private static final class MemoryTranscript implements ReceptionTranscriptGateway {
        final List<ReceptionMessage> messages = new ArrayList<>();
        Runnable beforeAppend = () -> { };
        @Override public boolean appendIfAbsent(ReceptionMessage message) {
            if (findByEventId(message.eventId()).isPresent()) return false;
            beforeAppend.run();
            messages.add(message); return true;
        }
        @Override public Optional<ReceptionMessage> findByEventId(String eventId) { return messages.stream().filter(m -> m.eventId().equals(eventId)).findFirst(); }
        @Override public List<ReceptionMessage> findByConversationId(String conversationId) { return List.copyOf(messages); }
    }
    private static final class MemoryTurns implements ReceptionTurnGateway {
        final Map<String, ReceptionTurn> values = new ConcurrentHashMap<>();
        @Override public ReceptionTurn save(ReceptionTurn turn) { values.put(turn.id(), turn); return turn; }
        @Override public Optional<ReceptionTurn> findById(String turnId) { return Optional.ofNullable(values.get(turnId)); }
        @Override public Optional<ReceptionTurn> findByInboundMessageId(String messageId) { return values.values().stream().filter(t -> t.inboundMessageIds().contains(messageId)).findFirst(); }
        @Override public Optional<ReceptionTurn> findLatestByContactId(String contactId) {
            return values.values().stream().filter(turn -> turn.contactId().equals(contactId))
                    .max(java.util.Comparator.comparing(ReceptionTurn::acceptedAt));
        }
    }

    private static final class MemoryLeaseGateway implements ActiveTurnLeaseGateway {
        private final Map<String, ActiveTurnLease> values = new HashMap<>();

        @Override
        public synchronized Optional<ActiveTurnLease> acquire(ActiveTurnLease requested) {
            ActiveTurnLease current = values.get(requested.hermesSessionId());
            if (current != null && current.blocksNewTurnAt(requested.acquiredAt())) {
                return Optional.empty();
            }
            values.put(requested.hermesSessionId(), requested);
            return Optional.of(requested);
        }

        @Override
        public synchronized Optional<ActiveTurnLease> findRunning(String sessionId, Instant at) {
            ActiveTurnLease value = values.get(sessionId);
            return value != null && value.isActiveAt(at) ? Optional.of(value) : Optional.empty();
        }

        @Override
        public synchronized Optional<ActiveTurnLease> findBlocking(String sessionId, Instant at) {
            ActiveTurnLease value = values.get(sessionId);
            return value != null && value.blocksNewTurnAt(at) ? Optional.of(value) : Optional.empty();
        }

        @Override
        public synchronized ActiveTurnLease markReconciling(String sessionId, String turnId,
                                                             String claimToken, Instant at) {
            ActiveTurnLease value = values.get(sessionId);
            if (value == null || !value.turnId().equals(turnId) || !value.claimToken().equals(claimToken)) {
                throw new IllegalArgumentException("lease claim binding mismatch");
            }
            ActiveTurnLease next = value.reconcile(at);
            values.put(sessionId, next);
            return next;
        }

        @Override
        public synchronized ActiveTurnLease revoke(String sessionId, String turnId, String claimToken,
                                                   Instant at) {
            ActiveTurnLease value = values.get(sessionId);
            if (value == null || !value.turnId().equals(turnId)
                    || (claimToken != null && !claimToken.equals(value.claimToken()))) {
                throw new IllegalArgumentException("lease binding mismatch");
            }
            ActiveTurnLease next = value.revoke(at);
            values.put(sessionId, next);
            return next;
        }

        @Override
        public synchronized ActiveTurnLease transfer(String fromSessionId, String toSessionId,
                                                     String turnId, Instant at) {
            ActiveTurnLease value = values.get(fromSessionId);
            if (value == null || !value.turnId().equals(turnId)
                    || (value.status() != ActiveTurnLeaseStatus.RUNNING
                    && value.status() != ActiveTurnLeaseStatus.RECONCILING)) {
                throw new IllegalArgumentException("lease is not active or turn binding mismatch");
            }
            ActiveTurnLease target = values.get(toSessionId);
            if (target != null && target.status() != ActiveTurnLeaseStatus.REVOKED) {
                throw new IllegalArgumentException("target session already has a lease");
            }
            ActiveTurnLease moved = new ActiveTurnLease(toSessionId, value.turnId(), value.contactId(),
                    value.sourceMessageId(), value.status(), value.acquiredAt(), value.expiresAt(),
                    value.revokedAt(), value.version() + 1, value.claimToken(), value.sourceMessageIds());
            values.remove(fromSessionId);
            values.put(toSessionId, moved);
            return moved;
        }

        @Override
        public synchronized ActiveTurnLease revoke(String sessionId, String turnId, Instant at) {
            return revoke(sessionId, turnId, null, at);
        }

        @Override
        public synchronized ActiveTurnLease expire(String sessionId, String turnId, Instant at) {
            ActiveTurnLease value = values.get(sessionId);
            ActiveTurnLease next = value.expire(at);
            values.put(sessionId, next);
            return next;
        }

        ActiveTurnLease current(String sessionId) {
            return values.get(sessionId);
        }
    }
}
