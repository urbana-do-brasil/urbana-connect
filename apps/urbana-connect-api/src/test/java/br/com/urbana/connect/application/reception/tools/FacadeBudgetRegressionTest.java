package br.com.urbana.connect.application.reception.tools;

import br.com.urbana.connect.application.payment.PixCheckoutResult;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.OpenOrderService;
import br.com.urbana.connect.application.reception.TermsAcceptanceUseCase;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLease;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLeaseStatus;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FacadeBudgetRegressionTest {
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final String CONTACT = "contact-1";

    @Test
    void resumptionAfterHumanEvaluationUsesTheRecordedDecisionAsEvidence() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryFacts facts = new MemoryFacts();
        ReceptionConversation conversation = ReceptionConversation.start("conversation-1", CONTACT, NOW);
        conversation = conversation.requestHumanHandoff("escopo de fachada para avaliação", NOW.plusSeconds(1));
        conversation = conversation.beginResume("resume-1", "idem-1", "sha256:x", 1, NOW.plusSeconds(2));
        conversation = conversation.markResumeDeciding(NOW.plusSeconds(3));
        conversation = conversation.completeResume("WAIT", null, NOW.plusSeconds(4));
        conversations.value = conversation;
        transcript.messages.put("human-1", new ReceptionMessage("human-1", "human-1", "corr", "conversation-1",
                CONTACT, ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN,
                ReceptionMessageType.TEXT,
                "Avaliei a Fachada: são duas unidades, parede externa e muro. Total R$ 700,00.",
                null, null, NOW.plusSeconds(5)));
        transcript.messages.put("user-2", new ReceptionMessage("user-2", "user-2", "corr", "conversation-1",
                CONTACT, ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT,
                ReceptionMessageType.TEXT, "Pode seguir com o orçamento que a arquiteta aprovou.",
                null, "user-2", NOW.plusSeconds(6)));

        OpenOrderService orders = mock(OpenOrderService.class);
        OpenOrderService.OrderView view = new OpenOrderService.OrderView(
                List.of(
                        new OpenOrderService.OrderView.Item(1, "item-1", "DECOR_FACHADA", "Decor Fachada",
                                "parede externa", new BigDecimal("350.00"), false, null, null),
                        new OpenOrderService.OrderView.Item(2, "item-2", "DECOR_FACHADA", "Decor Fachada",
                                "muro", new BigDecimal("350.00"), false, null, null)),
                new BigDecimal("700.00"),
                "1. Decor Fachada — parede externa — R$ 350,00\n2. Decor Fachada — muro — R$ 350,00\n"
                        + "Decor Fachada: 2 × R$ 350,00 = R$ 700,00\nTotal: R$ 700,00",
                false, 1, 2L, List.of(), false, "order-1");
        when(orders.addItem(eq(CONTACT), any(OpenOrderService.ItemRequest.class), any(), any(Instant.class)))
                .thenReturn(view);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, facts, transcript);
        tools.setOpenOrderService(orders);

        Map<String, Object> first = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"),
                context("user-2", "user-2", NOW.plusSeconds(6)));
        Map<String, Object> second = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "muro"),
                context("user-2", "user-2", NOW.plusSeconds(6)));

        assertThat(first).containsEntry("status", "ITEM_ADDED");
        assertThat(second).containsEntry("status", "ITEM_ADDED");
        assertThat(second.get("summary").toString())
                .contains("Decor Fachada: 2 × R$ 350,00 = R$ 700,00")
                .contains("Total: R$ 700,00");
        ArgumentCaptor<OpenOrderService.ItemRequest> requests =
                ArgumentCaptor.forClass(OpenOrderService.ItemRequest.class);
        verify(orders, times(2)).addItem(eq(CONTACT), requests.capture(), any(), any(Instant.class));
        assertThat(requests.getAllValues())
                .extracting(OpenOrderService.ItemRequest::environmentSourceMessageId)
                .containsOnly("human-1");
        assertThat(requests.getAllValues())
                .extracting(OpenOrderService.ItemRequest::environmentLabel)
                .containsExactly("parede externa", "muro");
    }

    @Test
    void currentTurnEvidenceTakesPrecedenceOverRecordedHumanEvaluation() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        ReceptionConversation conversation = ReceptionConversation.start("conversation-1", CONTACT, NOW)
                .requestHumanHandoff("escopo de fachada para avaliação", NOW.plusSeconds(1))
                .beginResume("resume-1", "idem-1", "sha256:x", 1, NOW.plusSeconds(2))
                .markResumeDeciding(NOW.plusSeconds(3))
                .completeResume("WAIT", null, NOW.plusSeconds(4));
        conversations.value = conversation;
        transcript.messages.put("human-1", new ReceptionMessage("human-1", "human-1", "corr", "conversation-1",
                CONTACT, ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN,
                ReceptionMessageType.TEXT, "Avaliei a Fachada: parede externa e muro.", null, null,
                NOW.plusSeconds(5)));
        transcript.messages.put("user-2", new ReceptionMessage("user-2", "user-2", "corr", "conversation-1",
                CONTACT, ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT,
                ReceptionMessageType.TEXT, "Quero Decor Fachada para parede externa agora.", null,
                "user-2", NOW.plusSeconds(6)));
        OpenOrderService orders = mock(OpenOrderService.class);
        OpenOrderService.OrderView view = new OpenOrderService.OrderView(
                List.of(new OpenOrderService.OrderView.Item(1, "item-1", "DECOR_FACHADA", "Decor Fachada",
                        "parede externa", new BigDecimal("350.00"), false, null, null)),
                new BigDecimal("350.00"),
                "1. Decor Fachada — parede externa — R$ 350,00\n"
                        + "Decor Fachada: 1 × R$ 350,00 = R$ 350,00\nTotal: R$ 350,00",
                false, 1, 1L, List.of(), false, "order-1");
        when(orders.addItem(eq(CONTACT), any(OpenOrderService.ItemRequest.class), any(), any(Instant.class)))
                .thenReturn(view);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), transcript);
        tools.setOpenOrderService(orders);

        tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"),
                context("user-2", "user-2", NOW.plusSeconds(6)));

        ArgumentCaptor<OpenOrderService.ItemRequest> request =
                ArgumentCaptor.forClass(OpenOrderService.ItemRequest.class);
        verify(orders).addItem(eq(CONTACT), request.capture(), any(), any(Instant.class));
        assertThat(request.getValue().environmentSourceMessageId()).isEqualTo("user-2");
    }

    @Test
    void humanEvaluationEvidenceDoesNotAuthorizeBeforeACompletedReturn() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        conversations.value = ReceptionConversation.start("conversation-1", CONTACT, NOW);
        transcript.messages.put("human-1", new ReceptionMessage("human-1", "human-1", "corr", "conversation-1",
                CONTACT, ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN,
                ReceptionMessageType.TEXT, "Avaliei a Fachada: parede externa e muro.", null, null,
                NOW.plusSeconds(1)));
        transcript.messages.put("user-2", new ReceptionMessage("user-2", "user-2", "corr", "conversation-1",
                CONTACT, ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT,
                ReceptionMessageType.TEXT, "Pode seguir.", null, "user-2", NOW.plusSeconds(2)));
        OpenOrderService orders = mock(OpenOrderService.class);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), transcript);
        tools.setOpenOrderService(orders);

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"),
                context("user-2", "user-2", NOW.plusSeconds(2))))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("SERVICE_NOT_CONFIRMED"));
        verify(orders, never()).addItem(any(), any(), any(), any());
    }

    @Test
    void ambiguousFacadeScopeIsRejectedWithClearEvaluationGuidanceBeforeEvidence() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        conversations.value = ReceptionConversation.start("conversation-1", CONTACT, NOW);
        transcript.messages.put("user-1", new ReceptionMessage("user-1", "user-1", "corr", "conversation-1",
                CONTACT, ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT,
                ReceptionMessageType.TEXT, "Quero orçar Decor Fachada para parede e muro da mesma frente.",
                null, "user-1", NOW));
        OpenOrderService orders = mock(OpenOrderService.class);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), transcript);
        tools.setOpenOrderService(orders);

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa e muro"),
                context("user-1", "user-1", NOW)))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> {
                            assertThat(rejection.code()).isEqualTo("FACADE_SCOPE_UNRESOLVED");
                            assertThat(rejection.nextAction()).isEqualTo("ASK_FOR_CLARIFICATION");
                            assertThat(rejection.missingFields()).containsExactly("environment");
                            assertThat(rejection.customerMessage())
                                    .contains("uma unidade por item", "neste mesmo WhatsApp", "sem exigir a ficha");
                        });
        verify(orders, never()).addItem(any(), any(), any(), any());
    }

    @Test
    void legacyPreparePaymentCannotChargeFacadeWithoutTheOrderFlow() {
        MemoryConversation conversations = new MemoryConversation();
        ReceptionConversation conversation = ReceptionConversation.start("conversation-1", CONTACT, NOW)
                .bindContractingUnit("unit-fachada", "fachada", "message-1", NOW)
                .selectService("DECOR_FACHADA", NOW)
                .presentTerms(NOW.plusSeconds(1))
                .activateTermsConsent("terms-fachada", NOW.plusSeconds(2))
                .acceptTerms(NOW.plusSeconds(3));
        conversations.value = conversation;
        TermsAcceptanceUseCase acceptance = mock(TermsAcceptanceUseCase.class);
        when(acceptance.requireAcceptedEvidence(any())).thenReturn(mock(TermsConsentAudit.class));
        PixCheckoutService checkout = mock(PixCheckoutService.class);
        when(checkout.enabled()).thenReturn(true);
        when(checkout.createOrResume(any(), eq("PIX"), any()))
                .thenReturn(new PixCheckoutResult("charge-1", "pay_1", "AWAITING_PAYMENT",
                        new BigDecimal("350.00"), "https://sandbox.asaas.com/i/pay_1", "PIX",
                        NOW.plusSeconds(3600), null, false, false));
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), new MemoryTranscript());
        tools.setTermsAcceptanceUseCase(acceptance);
        tools.setPixCheckoutService(checkout);

        assertThatThrownBy(() -> tools.execute(DomainToolName.PREPARE_PAYMENT, CONTACT,
                Map.of("serviceType", "Decor Fachada", "method", "PIX"),
                context("message-1", "message-1", NOW.plusSeconds(4))))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> {
                            assertThat(rejection.code()).isEqualTo("FACADE_ORDER_REQUIRED");
                            assertThat(rejection.nextAction()).isEqualTo("GET_OPEN_ORDER");
                        });
        verify(checkout, never()).createOrResume(any(), any(), any());
        verify(acceptance, never()).requireAcceptedEvidence(any());
    }

    @Test
    void currentRestrictionToMuroPreventsAddingParedeFromEarlierHumanEvaluation() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        conversations.value = returnedConversation(1);
        transcript.messages.put("human-1", message("human-1", "Avaliei Decor Fachada: parede externa e muro.",
                ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN, NOW.plusSeconds(5)));
        transcript.messages.put("user-2", message("user-2", "Quero apenas muro.",
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT, NOW.plusSeconds(6)));
        OpenOrderService orders = mock(OpenOrderService.class);
        OpenOrderService.OrderView view = new OpenOrderService.OrderView(
                List.of(new OpenOrderService.OrderView.Item(1, "item-1", "DECOR_FACHADA", "Decor Fachada",
                        "muro", new BigDecimal("350.00"), false, null, null)),
                new BigDecimal("350.00"),
                "1. Decor Fachada — muro — R$ 350,00\n"
                        + "Decor Fachada: 1 × R$ 350,00 = R$ 350,00\nTotal: R$ 350,00",
                false, 1, 1L, List.of(), false, "order-1");
        when(orders.addItem(eq(CONTACT), any(OpenOrderService.ItemRequest.class), any(), any(Instant.class)))
                .thenReturn(view);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), transcript);
        tools.setOpenOrderService(orders);

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"),
                context("user-2", "user-2", NOW.plusSeconds(6))))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("ENVIRONMENT_NOT_CONFIRMED"));
        verify(orders, never()).addItem(any(), any(), any(), any());

        Map<String, Object> restricted = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "muro"),
                context("user-2", "user-2", NOW.plusSeconds(6)));
        assertThat(restricted).containsEntry("status", "ITEM_ADDED");
        ArgumentCaptor<OpenOrderService.ItemRequest> request =
                ArgumentCaptor.forClass(OpenOrderService.ItemRequest.class);
        verify(orders).addItem(eq(CONTACT), request.capture(), any(), any(Instant.class));
        assertThat(request.getValue().environmentLabel()).isEqualTo("muro");
        assertThat(request.getValue().environmentSourceMessageId()).isEqualTo("user-2");
    }

    @Test
    void currentRefusalPreventsAddingParedeFromEarlierHumanEvaluation() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        conversations.value = returnedConversation(1);
        transcript.messages.put("human-1", message("human-1", "Avaliei Decor Fachada: parede externa e muro.",
                ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN, NOW.plusSeconds(5)));
        transcript.messages.put("user-2", message("user-2",
                "Quero Decor Fachada, não quero parede externa.",
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT, NOW.plusSeconds(6)));
        OpenOrderService orders = mock(OpenOrderService.class);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), transcript);
        tools.setOpenOrderService(orders);

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"),
                context("user-2", "user-2", NOW.plusSeconds(6))))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("ENVIRONMENT_NOT_CONFIRMED"));
        verify(orders, never()).addItem(any(), any(), any(), any());
    }

    @Test
    void humanProposalAloneDoesNotAddItemOrBecomeAcceptance() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        conversations.value = returnedConversation(1);
        transcript.messages.put("human-1", message("human-1",
                "Avaliei Decor Fachada: parede externa e muro. Total R$ 700,00. Aceito os termos.",
                ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN, NOW.plusSeconds(5)));
        transcript.messages.put("user-2", message("user-2", "Oi, tudo bem?",
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT, NOW.plusSeconds(6)));
        OpenOrderService orders = mock(OpenOrderService.class);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), transcript);
        tools.setOpenOrderService(orders);

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"),
                context("user-2", "user-2", NOW.plusSeconds(6))))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("ENVIRONMENT_NOT_CONFIRMED"));
        verify(orders, never()).addItem(any(), any(), any(), any());
    }

    @Test
    void newPurchaseAfterCompletedReturnCannotReuseEarlierEvaluation() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        conversations.value = returnedConversation(1);
        transcript.messages.put("human-1", message("human-1", "Avaliei Decor Fachada: parede externa e muro.",
                ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN, NOW.plusSeconds(5)));
        transcript.messages.put("user-2", message("user-2",
                "Pode seguir com o orçamento que a arquiteta aprovou.",
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT, NOW.plusSeconds(6)));
        transcript.messages.put("user-3", message("user-3", "Quero fazer uma nova compra.",
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT, NOW.plusSeconds(10)));
        OpenOrderService orders = mock(OpenOrderService.class);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), transcript);
        tools.setOpenOrderService(orders);

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"),
                context("user-3", "user-3", NOW.plusSeconds(10))))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("SERVICE_NOT_CONFIRMED"));
        verify(orders, never()).addItem(any(), any(), any(), any());
    }

    @Test
    void humanEvaluationAboutFachadaCannotAuthorizeAnotherService() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        conversations.value = returnedConversation(1);
        transcript.messages.put("human-1", message("human-1",
                "Avaliei Decor Fachada: parede externa e muro. Não é Decor Interiores.",
                ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN, NOW.plusSeconds(5)));
        transcript.messages.put("user-2", message("user-2",
                "Pode seguir com o orçamento que a arquiteta aprovou.",
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT, NOW.plusSeconds(6)));
        OpenOrderService orders = mock(OpenOrderService.class);
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, new MemoryFacts(), transcript);
        tools.setOpenOrderService(orders);

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Interiores", "environment", "muro"),
                context("user-2", "user-2", NOW.plusSeconds(6))))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("SERVICE_NOT_CONFIRMED"));
        verify(orders, never()).addItem(any(), any(), any(), any());
    }

    @Test
    void humanEvaluationCannotConfirmProfileFactsOrBindEnvironment() {
        MemoryConversation conversations = new MemoryConversation();
        MemoryTranscript transcript = new MemoryTranscript();
        MemoryFacts facts = new MemoryFacts();
        conversations.value = returnedConversation(1);
        transcript.messages.put("human-1", message("human-1",
                "Avaliei Decor Fachada: parede externa e muro. A cliente é designer e o ambiente é muro.",
                ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN, NOW.plusSeconds(5)));
        transcript.messages.put("user-2", message("user-2",
                "Pode seguir com o orçamento que a arquiteta aprovou.",
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT, NOW.plusSeconds(6)));
        StatefulDomainToolService tools = new StatefulDomainToolService(new CommercialPolicyService(),
                conversations, facts, transcript);

        Map<String, Object> occupation = tools.execute(DomainToolName.UPDATE_CUSTOMER_FACT, CONTACT,
                Map.of("factType", "OCCUPATION", "value", "DESIGNER", "confidence", "CONFIRMED"),
                context("user-2", "user-2", NOW.plusSeconds(6)));
        Map<String, Object> environment = tools.execute(DomainToolName.UPDATE_CUSTOMER_FACT, CONTACT,
                Map.of("factType", "ENVIRONMENT", "value", "muro", "confidence", "CONFIRMED"),
                context("user-2", "user-2", NOW.plusSeconds(6)));

        assertThat(occupation).containsEntry("confidence", "TENTATIVE");
        assertThat(environment).containsEntry("confidence", "TENTATIVE");
        assertThat(facts.values).allSatisfy(fact -> assertThat(fact.sourceMessageId())
                .isEqualTo("user-2"));
        assertThat(conversations.value.contractingUnitId()).isNull();
    }

    private static ReceptionConversation returnedConversation(int boundary) {
        return ReceptionConversation.start("conversation-1", CONTACT, NOW)
                .requestHumanHandoff("escopo de fachada para avaliação", NOW.plusSeconds(1))
                .beginResume("resume-1", "idem-1", "sha256:x", boundary, NOW.plusSeconds(2))
                .markResumeDeciding(NOW.plusSeconds(3))
                .completeResume("WAIT", null, NOW.plusSeconds(4));
    }

    private static ReceptionMessage message(String id, String text,
                                            ReceptionMessageDirection direction,
                                            ReceptionMessageSender sender, Instant createdAt) {
        return new ReceptionMessage(id, id, "correlation-1", "conversation-1", CONTACT,
                direction, sender, ReceptionMessageType.TEXT, text, null,
                direction == ReceptionMessageDirection.INBOUND ? id : null, createdAt);
    }

    private static ToolExecutionContext context(String sourceMessageId, String eventId, Instant now) {
        return new ToolExecutionContext(new ActiveTurnLease("session-1", "turn-1", CONTACT,
                sourceMessageId, ActiveTurnLeaseStatus.RUNNING, now, now.plusSeconds(30), null, 0,
                "claim-1", List.of(eventId)), now);
    }

    private static final class MemoryConversation implements ReceptionConversationGateway {
        ReceptionConversation value;
        @Override public Optional<ReceptionConversation> findByContactId(String contactId) {
            return Optional.ofNullable(value);
        }
        @Override public ReceptionConversation save(ReceptionConversation conversation) {
            return value = conversation;
        }
    }

    private static final class MemoryFacts implements CustomerFactGateway {
        final List<CustomerFact> values = new ArrayList<>();
        @Override public List<CustomerFact> findCurrentByContactId(String contactId, Instant at) {
            return values;
        }
        @Override public List<CustomerFact> findByContactId(String contactId) {
            return values;
        }
        @Override public CustomerFact save(CustomerFact fact) {
            values.add(fact);
            return fact;
        }
    }

    private static final class MemoryTranscript implements ReceptionTranscriptGateway {
        final Map<String, ReceptionMessage> messages = new HashMap<>();
        @Override public boolean appendIfAbsent(ReceptionMessage message) {
            return messages.putIfAbsent(message.eventId(), message) == null;
        }
        @Override public Optional<ReceptionMessage> findByEventId(String eventId) {
            return Optional.ofNullable(messages.get(eventId));
        }
        @Override public List<ReceptionMessage> findByConversationId(String conversationId) {
            return List.copyOf(messages.values());
        }
    }
}
