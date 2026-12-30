package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.payment.AsaasWebhookEvent;
import br.com.urbana.connect.application.payment.AsaasWebhookService;
import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.application.payment.FiscalDataInput;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.application.payment.FiscalFormService;
import br.com.urbana.connect.application.payment.JointChargeService;
import br.com.urbana.connect.application.payment.JointChargeCheckoutRequest;
import br.com.urbana.connect.application.payment.OrderPaymentResult;
import br.com.urbana.connect.application.payment.OrderPaymentResult;
import br.com.urbana.connect.application.payment.OrderPaymentRouter;
import br.com.urbana.connect.application.payment.PaymentProperties;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.payment.PrivatePixCheckout;
import br.com.urbana.connect.application.reception.tools.DomainToolInvocationUseCase;
import br.com.urbana.connect.application.reception.tools.StatefulDomainToolService;
import br.com.urbana.connect.application.reception.tools.ToolExecutionContext;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.BriefingReleaseNotice;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeCancellationRequiresReviewException;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentEventRecord;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.model.TermsNotAcceptedException;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalFormGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentEventGateway;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ContractingOrderItem;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLease;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLeaseStatus;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Integration seam for the conversational multi-environment MVP: durable open
 * order, item-scoped acceptance, numbered summary, one active charge, route
 * changes between single-unit and joint checkout, Pix/card and late payment.
 */
class OpenOrderServiceIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String CONTACT = "contact-1";
    private static final String CONVERSATION = "conversation-1";

    private final CommercialPolicyService policy = TestTermsDocuments.service();
    private final MemoryConversations conversations = new MemoryConversations();
    private final MemoryOrders orders = new MemoryOrders();
    private final MemoryAudits audits = new MemoryAudits();
    private final MemoryFacts facts = new MemoryFacts();
    private final MemoryPaymentCharges unitCharges = new MemoryPaymentCharges();
    private final MemoryJointCharges jointCharges = new MemoryJointCharges();
    private final MemoryEvents events = new MemoryEvents();
    private final NoopNotices notices = new NoopNotices();
    private final FakeAsaas asaas = new FakeAsaas();

    private PaymentProperties properties;
    private PixCheckoutService pixCheckout;
    private JointChargeService jointService;
    private OpenOrderService service;
    private AsaasWebhookService webhook;

    @BeforeEach
    void setUp() {
        conversations.save(ReceptionConversation.start(CONVERSATION, CONTACT, NOW));
        properties = new PaymentProperties();
        properties.getAsaas().setEnabled(true);
        properties.getAsaas().setTransport("fake");
        properties.getAsaas().setApiKey("test-key");
        properties.getAsaas().setCustomerId("cus_test");
        properties.setBriefingBaseUrl("http://localhost:8080");

        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        TermsAcceptanceUseCase acceptance = new TermsAcceptanceUseCase(
                audits, conversations, policy.termsPolicy());
        pixCheckout = new PixCheckoutService(properties, conversations, acceptance, policy,
                unitCharges, notices, asaas, clock);
        jointService = new JointChargeService(properties, conversations, audits,
                policy, jointCharges, asaas, clock);
        pixCheckout.setContractingOrders(orders);
        pixCheckout.setJointCharges(jointCharges);
        jointService.setContractingOrders(orders);
        jointService.setUnitCharges(unitCharges);
        OrderPaymentRouter router = new OrderPaymentRouter(pixCheckout, jointService, unitCharges,
                jointCharges, asaas, conversations, clock);
        service = new OpenOrderService(policy, orders, conversations, audits, facts, clock);
        service.setPaymentRouter(router);
        service.setPixCheckoutService(pixCheckout);
        webhook = new AsaasWebhookService(events, unitCharges, conversations, policy, notices, clock,
                jointCharges, asaas);
    }

    @Test
    void facadeRequiresSeparateUnitsAndItemizedAcceptanceBeforeCharging() {
        assertThatThrownBy(() -> facade("parede e muro", 0))
                .isInstanceOf(OrderToolException.class).hasMessageContaining("uma unidade por item");
        assertThatThrownBy(() -> facade("parede", 0))
                .isInstanceOf(OrderToolException.class).hasMessageContaining("parede externa");
        facade("parede externa", 1);
        facade("muro", 2);
        assertThatThrownBy(() -> service.changeItem(CONTACT, 2, null, null, "a definir",
                "event", "unit", NOW.plusSeconds(3))).isInstanceOf(OrderToolException.class);
        var first = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(4));
        assertThat(first.customerMessage()).contains("parede externa — R$ 350,00",
                "muro — R$ 350,00", "2 × R$ 350,00 = R$ 700,00", "Total: R$ 700,00", first.termsUrl());
        acceptPresentedItem("first", NOW.plusSeconds(5));
        var second = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6));
        assertThat(second.customerMessage()).contains(first.order().summary(), "item 2");
        assertThat(second.payment()).isNull();
        acceptPresentedItem("second", NOW.plusSeconds(7));
        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(8)).payment().amount())
                .isEqualByComparingTo("700.00");
    }

    @Test
    void additionalFacadeUnitRequiresFreshAcceptanceAndLeavesPaidOrderIntact() {
        facade("fachada", 0);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("initial", NOW.plusSeconds(2));
        var paid = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)).payment();
        assertThat(receivePixCapture("evt-paid", paid.providerChargeId(), paid.chargeId(), paid.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        facade("muro", 4);
        var extra = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(5));
        assertThat(extra.customerMessage()).contains("muro", "Total: R$ 350,00");
        assertThat(extra.payment()).isNull();
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(orders.findAllByConversationId(CONVERSATION)).hasSize(2);
        assertThat(asaas.canceledProviderIds).isEmpty();
    }

    @Test
    void facadeQuoteTermsAndProviderChargeAgreeInQuantityUnitPriceTotalAndOrder() {
        facade("muro", 0);
        facade("parede externa", 1);
        String expectedSummary = "1. Decor Fachada — muro — R$ 350,00\n"
                + "2. Decor Fachada — parede externa — R$ 350,00\n"
                + "Decor Fachada: 2 × R$ 350,00 = R$ 700,00\n"
                + "Total: R$ 700,00";

        OpenOrderService.PaymentOutcome firstTerms = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(2));
        assertThat(firstTerms.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(firstTerms.itemNumber()).isEqualTo(1);
        assertThat(firstTerms.order().summary()).isEqualTo(expectedSummary);
        assertThat(firstTerms.customerMessage()).contains(expectedSummary, firstTerms.termsUrl());
        assertThat(asaas.pixRequests).isEmpty();
        acceptPresentedItem("facade-first", NOW.plusSeconds(3));

        OpenOrderService.PaymentOutcome secondTerms = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(4));
        assertThat(secondTerms.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(secondTerms.itemNumber()).isEqualTo(2);
        assertThat(secondTerms.customerMessage()).contains(expectedSummary, secondTerms.termsUrl());
        assertThat(asaas.pixRequests).isEmpty();
        assertThat(service.get(CONTACT).items()).extracting(OpenOrderService.OrderView.Item::accepted)
                .containsExactly(true, false);
        acceptPresentedItem("facade-second", NOW.plusSeconds(5));

        OrderPaymentResult payment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6))
                .payment();
        assertThat(payment.mode()).isEqualTo("JOINT");
        assertThat(payment.amount()).isEqualByComparingTo("700.00");
        assertThat(payment.summary()).isEqualTo(expectedSummary);
        assertThat(payment.items())
                .extracting(OrderPaymentResult.Item::environmentLabel)
                .containsExactly("muro", "parede externa");
        assertThat(payment.items())
                .allSatisfy(item -> assertThat(item.amount()).isEqualByComparingTo("350.00"));
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.pixRequests.getFirst().value()).isEqualByComparingTo("700.00");
        assertThat(asaas.pixRequests.getFirst().description()).isEqualTo(expectedSummary);
        assertThat(jointCharges.findCurrentByContactId(CONTACT).orElseThrow().itemizedSummary())
                .isEqualTo(expectedSummary);
    }

    @Test
    void ambiguousFacadeScopeAndHandoffLeaveNoOrderOrCharge() {
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.add(message("message-ambiguous",
                "Quero orçar Decor Fachada para parede e muro da mesma frente."));
        StatefulDomainToolService tools = new StatefulDomainToolService(policy, conversations, facts,
                transcript);
        tools.setOpenOrderService(service);

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede e muro"),
                context("message-ambiguous")))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> {
                            assertThat(rejection.code()).isEqualTo("FACADE_SCOPE_UNRESOLVED");
                            assertThat(rejection.nextAction()).isEqualTo("ASK_FOR_CLARIFICATION");
                            assertThat(rejection.customerMessage())
                                    .contains("uma unidade por item", "neste mesmo WhatsApp",
                                            "sem exigir a ficha");
                        });
        assertThat(orders.findAllByConversationId(CONVERSATION)).isEmpty();
        assertThat(asaas.pixRequests).isEmpty();
        assertThat(asaas.cardRequests).isEmpty();
        assertThat(unitCharges.findAll()).isEmpty();
        assertThat(jointCharges.findCurrentByContactId(CONTACT)).isEmpty();

        Map<String, Object> handoff = tools.execute(DomainToolName.REQUEST_HUMAN_HANDOFF, CONTACT,
                Map.of("reason", "escopo ambíguo de fachada para avaliação"),
                context("message-ambiguous"));
        assertThat(handoff).containsEntry("status", "TRANSFERRED")
                .containsEntry("ownership", "HUMAN");
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().isHuman()).isTrue();
        assertThat(orders.findAllByConversationId(CONVERSATION)).isEmpty();
        assertThat(asaas.pixRequests).isEmpty();
        assertThat(asaas.cardRequests).isEmpty();

        assertThatThrownBy(() -> tools.execute(DomainToolName.PREPARE_ORDER_PAYMENT, CONTACT,
                Map.of("method", "PIX"), context("message-ambiguous")))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("HUMAN_OWNS_CONVERSATION"));
        assertThat(orders.findAllByConversationId(CONVERSATION)).isEmpty();
        assertThat(asaas.pixRequests).isEmpty();
        assertThat(asaas.cardRequests).isEmpty();
    }

    @Test
    void declinedFacadeProposalLeavesNoChargeWhenPaymentIsRequestedAgain() {
        facade("parede externa", 0);
        facade("muro", 1);
        OpenOrderService.PaymentOutcome terms = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(2));
        assertThat(terms.status()).isEqualTo("ACCEPTANCE_REQUIRED");

        ReceptionConversation current = conversations.findByContactId(CONTACT).orElseThrow();
        conversations.save(current.declineTerms(NOW.plusSeconds(3)));

        assertThat(asaas.pixRequests).isEmpty();
        assertThat(asaas.cardRequests).isEmpty();
        assertThat(unitCharges.findAll()).isEmpty();
        assertThat(jointCharges.findCurrentByContactId(CONTACT)).isEmpty();
        assertThat(orders.findByConversationId(CONVERSATION).orElseThrow().items())
                .allSatisfy(item -> assertThat(item.accepted()).isFalse());

        OpenOrderService.PaymentOutcome repeated = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(4));
        assertThat(repeated.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(asaas.pixRequests).isEmpty();
        assertThat(asaas.cardRequests).isEmpty();
    }

    @Test
    void facadeResumptionAfterSimulatedHumanEvaluationCompletesTwoUnitsWithMatchingQuoteTermsAndPayment() {
        ReceptionConversation returned = ReceptionConversation.start(CONVERSATION, CONTACT, NOW)
                .requestHumanHandoff("escopo de fachada para avaliação", NOW.plusSeconds(1))
                .beginResume("resume-1", "idem-1", "sha256:x", 3, NOW.plusSeconds(2))
                .markResumeDeciding(NOW.plusSeconds(3))
                .completeResume("WAIT", null, NOW.plusSeconds(4));
        conversations.save(returned);
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.add(message("message-ambiguous",
                "Quero orçar Decor Fachada para parede e muro da mesma frente."));
        transcript.add(outbound("ack-ambiguous", ReceptionMessageSender.URBA,
                "Encaminhei sua conversa para a arquiteta.", NOW.plusSeconds(1)));
        transcript.add(outbound("human-evaluation", ReceptionMessageSender.HUMAN,
                "Avaliei a Fachada: são duas unidades, parede externa e muro. Total R$ 700,00. "
                        + "Aceito os termos.",
                NOW.plusSeconds(3)));
        transcript.add(message("message-follow",
                "Pode seguir com o orçamento que a arquiteta aprovou.", NOW.plusSeconds(5)));
        StatefulDomainToolService tools = new StatefulDomainToolService(policy, conversations, facts,
                transcript);
        tools.setOpenOrderService(service);
        ToolExecutionContext followUp = context("message-follow", NOW.plusSeconds(5));

        Map<String, Object> first = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"), followUp);
        Map<String, Object> second = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "muro"), followUp);
        String expectedSummary = "1. Decor Fachada — parede externa — R$ 350,00\n"
                + "2. Decor Fachada — muro — R$ 350,00\n"
                + "Decor Fachada: 2 × R$ 350,00 = R$ 700,00\n"
                + "Total: R$ 700,00";
        assertThat(first).containsEntry("status", "ITEM_ADDED");
        assertThat(second).containsEntry("status", "ITEM_ADDED");
        assertThat(second.get("summary")).isEqualTo(expectedSummary);
        assertThat(orders.findByConversationId(CONVERSATION).orElseThrow().items())
                .allSatisfy(item -> assertThat(item.environmentSourceMessageId())
                        .isEqualTo("human-evaluation"));

        OpenOrderService.PaymentOutcome firstTerms = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(6));
        assertThat(firstTerms.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(firstTerms.customerMessage()).contains(expectedSummary, firstTerms.termsUrl());
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().termsStatus())
                .isEqualTo(TermsStatus.PRESENTED);
        assertThat(asaas.pixRequests).isEmpty();
        acceptPresentedItem("resume-first", NOW.plusSeconds(7));
        OpenOrderService.PaymentOutcome secondTerms = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(8));
        assertThat(secondTerms.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(secondTerms.customerMessage()).contains(expectedSummary, secondTerms.termsUrl());
        assertThat(asaas.pixRequests).isEmpty();
        acceptPresentedItem("resume-second", NOW.plusSeconds(9));

        OrderPaymentResult payment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(10))
                .payment();
        assertThat(payment.mode()).isEqualTo("JOINT");
        assertThat(payment.amount()).isEqualByComparingTo("700.00");
        assertThat(payment.summary()).isEqualTo(expectedSummary);
        assertThat(payment.items())
                .extracting(OrderPaymentResult.Item::environmentLabel)
                .containsExactly("parede externa", "muro");
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.pixRequests.getFirst().value()).isEqualByComparingTo("700.00");
        assertThat(asaas.pixRequests.getFirst().description()).isEqualTo(expectedSummary);
    }

    @Test
    void resumedEvaluationRestrictedByCustomerToMuroAddsOnlyMuroAndChargesOneUnit() {
        ReceptionConversation returned = ReceptionConversation.start(CONVERSATION, CONTACT, NOW)
                .requestHumanHandoff("escopo de fachada para avaliação", NOW.plusSeconds(1))
                .beginResume("resume-1", "idem-1", "sha256:x", 3, NOW.plusSeconds(2))
                .markResumeDeciding(NOW.plusSeconds(3))
                .completeResume("WAIT", null, NOW.plusSeconds(4));
        conversations.save(returned);
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.add(message("message-ambiguous",
                "Quero orçar Decor Fachada para parede e muro da mesma frente."));
        transcript.add(outbound("ack-ambiguous", ReceptionMessageSender.URBA,
                "Encaminhei sua conversa para a arquiteta.", NOW.plusSeconds(1)));
        transcript.add(outbound("human-evaluation", ReceptionMessageSender.HUMAN,
                "Avaliei a Fachada: são duas unidades, parede externa e muro. Total R$ 700,00.",
                NOW.plusSeconds(3)));
        transcript.add(message("message-restrict", "Quero apenas muro.", NOW.plusSeconds(5)));
        StatefulDomainToolService tools = new StatefulDomainToolService(policy, conversations, facts,
                transcript);
        tools.setOpenOrderService(service);
        ToolExecutionContext restricted = context("message-restrict", NOW.plusSeconds(5));

        assertThatThrownBy(() -> tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"), restricted))
                .isInstanceOfSatisfying(DomainToolInvocationUseCase.DomainRejectionException.class,
                        rejection -> assertThat(rejection.code()).isEqualTo("ENVIRONMENT_NOT_CONFIRMED"));
        assertThat(orders.findAllByConversationId(CONVERSATION)).isEmpty();
        assertThat(asaas.pixRequests).isEmpty();

        Map<String, Object> added = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "muro"), restricted);
        assertThat(added).containsEntry("status", "ITEM_ADDED");
        assertThat(orders.findByConversationId(CONVERSATION).orElseThrow().items())
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.environmentLabel()).isEqualTo("muro");
                    assertThat(item.environmentSourceMessageId()).isEqualTo("message-restrict");
                });

        OpenOrderService.PaymentOutcome terms = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(6));
        assertThat(terms.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(terms.order().summary())
                .contains("1. Decor Fachada — muro — R$ 350,00",
                        "Decor Fachada: 1 × R$ 350,00 = R$ 350,00",
                        "Total: R$ 350,00")
                .doesNotContain("parede externa");
        assertThat(asaas.pixRequests).isEmpty();
        acceptPresentedItem("restricted-muro", NOW.plusSeconds(7));
        OrderPaymentResult payment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(8))
                .payment();
        assertThat(payment.amount()).isEqualByComparingTo("350.00");
        assertThat(payment.items()).extracting(OrderPaymentResult.Item::environmentLabel)
                .containsExactly("muro");
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.pixRequests.getFirst().value()).isEqualByComparingTo("350.00");
    }

    @Test
    void newPurchaseAfterResumedEvaluationUsesCurrentScopeAndFreshAcceptance() {
        webhook.setContractingOrders(orders);
        ReceptionConversation returned = ReceptionConversation.start(CONVERSATION, CONTACT, NOW)
                .requestHumanHandoff("escopo de fachada para avaliação", NOW.plusSeconds(1))
                .beginResume("resume-1", "idem-1", "sha256:x", 3, NOW.plusSeconds(2))
                .markResumeDeciding(NOW.plusSeconds(3))
                .completeResume("WAIT", null, NOW.plusSeconds(4));
        conversations.save(returned);
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.add(message("message-ambiguous",
                "Quero orçar Decor Fachada para parede e muro da mesma frente."));
        transcript.add(outbound("ack-ambiguous", ReceptionMessageSender.URBA,
                "Encaminhei sua conversa para a arquiteta.", NOW.plusSeconds(1)));
        transcript.add(outbound("human-evaluation", ReceptionMessageSender.HUMAN,
                "Avaliei a Fachada: são duas unidades, parede externa e muro. Total R$ 700,00.",
                NOW.plusSeconds(3)));
        transcript.add(message("message-follow",
                "Pode seguir com o orçamento que a arquiteta aprovou.", NOW.plusSeconds(5)));
        transcript.add(message("message-new-purchase",
                "Quero uma nova contratação de Decor Fachada para fachada.", NOW.plusSeconds(30)));
        StatefulDomainToolService tools = new StatefulDomainToolService(policy, conversations, facts,
                transcript);
        tools.setOpenOrderService(service);
        ToolExecutionContext followUp = context("message-follow", NOW.plusSeconds(5));

        tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "parede externa"), followUp);
        tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "muro"), followUp);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6));
        acceptPresentedItem("new-purchase-first", NOW.plusSeconds(7));
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(8));
        acceptPresentedItem("new-purchase-second", NOW.plusSeconds(9));
        OrderPaymentResult firstPayment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(10))
                .payment();
        assertThat(receivePixCapture("evt-resume-paid", firstPayment.providerChargeId(),
                firstPayment.chargeId(), firstPayment.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        ContractingOrder firstOrder = orders.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(asaas.pixRequests).hasSize(1);

        Map<String, Object> next = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Fachada", "environment", "fachada",
                        "orderIntent", "NEW_CONTRACT"),
                context("message-new-purchase", NOW.plusSeconds(30)));

        assertThat(next).containsEntry("status", "ITEM_ADDED")
                .containsEntry("newPurchase", true);
        assertThat(orders.findAllByConversationId(CONVERSATION)).hasSize(2);
        assertThat(orders.findById(firstOrder.id()).orElseThrow().items())
                .extracting(ContractingOrderItem::environmentLabel)
                .containsExactly("parede externa", "muro");
        ContractingOrder nextOrder = orders.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(nextOrder.id()).isNotEqualTo(firstOrder.id());
        assertThat(nextOrder.items()).singleElement().satisfies(item -> {
            assertThat(item.environmentLabel()).isEqualTo("fachada");
            assertThat(item.environmentSourceMessageId()).isEqualTo("message-new-purchase");
        });

        OpenOrderService.PaymentOutcome terms = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(31));
        assertThat(terms.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(terms.customerMessage()).contains("1. Decor Fachada — fachada — R$ 350,00");
        assertThat(asaas.pixRequests).hasSize(1);
        acceptPresentedItem("new-purchase-fachada", NOW.plusSeconds(32));
        OrderPaymentResult newPayment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(33))
                .payment();
        assertThat(newPayment.amount()).isEqualByComparingTo("350.00");
        assertThat(newPayment.providerChargeId()).isNotEqualTo(firstPayment.providerChargeId());
        assertThat(asaas.pixRequests).hasSize(2);
        assertThat(jointCharges.findById(firstPayment.chargeId()).orElseThrow().released()).isTrue();
    }

    private void facade(String environment, int seconds) {
        String source = "message-" + seconds;
        service.addItem(CONTACT, "DECOR_FACHADA", "Decor Fachada", environment,
                source, unit(source, environment), NOW.plusSeconds(seconds));
    }

    @Test
    void bindsTheConversationToTheItemUnitWhenTheItemIsAdded() {
        String unitId = unit("message-sala", "sala");

        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unitId, NOW);

        ReceptionConversation conversation = conversations.findByContactId(CONTACT).orElseThrow();
        assertThat(conversation.contractingUnitId()).isEqualTo(unitId);
        assertThat(conversation.environmentLabel()).isEqualTo("sala");
        assertThat(conversation.termsStatus()).isEqualTo(TermsStatus.NOT_PRESENTED);
    }

    @Test
    void durableOrderDrivesNumberedSummaryItemAcceptanceJointChargeAndReplacement() {
        OpenOrderService.OrderView first = service.addItem(CONTACT, "DECOR_INTERIORES",
                "Decor Interiores", "sala", "message-sala", unit("message-sala", "sala"), NOW);
        assertThat(first.summary()).startsWith("1. Decor Interiores — sala — R$ 400,00")
                .endsWith("Total: R$ 400,00");

        OpenOrderService.OrderView second = service.addItem(CONTACT, "DECOR_PINTURA",
                "Decor Pintura", "quarto", "message-quarto", unit("message-quarto", "quarto"),
                NOW.plusSeconds(1));
        assertThat(second.items()).hasSize(2);
        assertThat(second.summary())
                .startsWith("1. Decor Interiores — sala — R$ 400,00")
                .contains("2. Decor Pintura — quarto — R$ 250,00")
                .endsWith("Total: R$ 650,00");
        assertThat(second.items()).allSatisfy(item -> assertThat(item.accepted()).isFalse());

        OpenOrderService.PaymentOutcome needsItemOne = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(2));
        assertThat(needsItemOne.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(needsItemOne.itemNumber()).isEqualTo(1);
        assertThat(needsItemOne.termsUrl()).contains("decor-interiores");
        acceptPresentedItem("presentation-sala-1", "SALA", NOW.plusSeconds(3));

        OpenOrderService.PaymentOutcome needsItemTwo = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(4));
        assertThat(needsItemTwo.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(needsItemTwo.itemNumber()).isEqualTo(2);
        assertThat(needsItemTwo.termsUrl()).contains("decor-pintura");
        acceptPresentedItem("presentation-quarto-1", NOW.plusSeconds(5));

        OpenOrderService.PaymentOutcome paid = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(6));
        assertThat(paid.status()).isEqualTo("AWAITING_PAYMENT");
        assertThat(paid.payment().mode()).isEqualTo("JOINT");
        assertThat(paid.payment().amount()).isEqualByComparingTo("650.00");
        assertThat(paid.payment().items()).hasSize(2);
        assertThat(consultOrder()).containsEntry("nextAction", "CHECK_PAYMENT_STATUS");
        assertThat(asaas.pixRequests).hasSize(1);
        JointCharge firstJoint = jointCharges.findCurrentByContactId(CONTACT).orElseThrow();
        assertThat(firstJoint.itemizedSummary()).contains("SALA", "quarto", "Total: R$ 650,00");

        OpenOrderService.OrderView changed = service.changeItem(CONTACT, 2, "DECOR_PINTURA",
                "Decor Pintura", "varanda", "message-varanda", unit("message-varanda", "varanda"),
                NOW.plusSeconds(7));
        assertThat(changed.summary()).contains("2. Decor Pintura — varanda — R$ 250,00");
        assertThat(changed.items()).allSatisfy(item -> assertThat(item.accepted()).isFalse());
        assertThat(asaas.canceledProviderIds).containsExactly(firstJoint.providerChargeId());
        assertThat(jointCharges.findById(firstJoint.id()).orElseThrow().status())
                .isEqualTo(JointChargeStatus.SUPERSEDED);
        assertThatThrownBy(() -> jointService.createOrResumeForContact(CONTACT,
                new JointChargeCheckoutRequest(List.of("presentation-sala-1", "presentation-quarto-1"), "PIX")))
                .isInstanceOf(TermsNotAcceptedException.class);
        assertThat(asaas.pixRequests).hasSize(1);

        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(8)).itemNumber())
                .isEqualTo(1);
        acceptPresentedItem("presentation-sala-2", NOW.plusSeconds(9));
        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(10)).itemNumber())
                .isEqualTo(2);
        acceptPresentedItem("presentation-varanda-2", NOW.plusSeconds(11));

        OpenOrderService.PaymentOutcome replacement = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(12));
        assertThat(replacement.payment().amount()).isEqualByComparingTo("650.00");
        assertThat(asaas.canceledProviderIds).containsExactly(firstJoint.providerChargeId());
        assertThat(asaas.pixRequests).hasSize(2);
        JointCharge secondJoint = jointCharges.findCurrentByContactId(CONTACT).orElseThrow();
        assertThat(secondJoint.id()).isNotEqualTo(firstJoint.id());
        assertThat(jointCharges.findById(firstJoint.id()).orElseThrow().status())
                .isEqualTo(JointChargeStatus.SUPERSEDED);

        AsaasWebhookService.Result late = webhook.process(new AsaasWebhookEvent("evt-late",
                "PAYMENT_RECEIVED", new AsaasWebhookEvent.Payment(firstJoint.providerChargeId(),
                "cus_test", new BigDecimal("650.00"), "PIX", "RECEIVED", firstJoint.id(), false)),
                "payload-late");
        assertThat(late).isEqualTo(AsaasWebhookService.Result.SUPERSEDED_REVIEW);
        JointCharge paidOld = jointCharges.findById(firstJoint.id()).orElseThrow();
        assertThat(paidOld.status()).isEqualTo(JointChargeStatus.PAID_ON_SUPERSEDED);
        assertThat(paidOld.paidAmount()).isEqualByComparingTo("650.00");
        assertThat(jointCharges.findCurrentByContactId(CONTACT).orElseThrow().status())
                .isEqualTo(JointChargeStatus.AWAITING_PAYMENT);
        assertThat(asaas.refundRequests).isZero();

        OpenOrderService.OrderView single = service.removeItem(CONTACT, 2, NOW.plusSeconds(13));
        assertThat(asaas.canceledProviderIds).contains(secondJoint.providerChargeId());
        assertThat(single.items()).singleElement()
                .satisfies(item -> assertThat(item.serviceName()).isEqualTo("Decor Interiores"));
        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(14)).itemNumber())
                .isEqualTo(1);
        acceptPresentedItem("presentation-sala-3", NOW.plusSeconds(15));

        OpenOrderService.PaymentOutcome unitRoute = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(16));
        assertThat(unitRoute.payment().mode()).isEqualTo("SINGLE_UNIT");
        assertThat(unitRoute.payment().amount()).isEqualByComparingTo("400.00");
        assertThat(unitCharges.findAll().stream()
                .filter(charge -> charge.current() && charge.status() == PaymentChargeStatus.AWAITING_PAYMENT))
                .hasSize(1);
        assertThat(asaas.canceledProviderIds).contains(secondJoint.providerChargeId());
        assertThat(jointCharges.findCurrentByContactId(CONTACT)).isEmpty();
    }

    @Test
    void paymentProjectsDurableAcceptanceBackAfterALaterTermsRepresentation() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala", "message-sala",
                unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-reset", NOW.plusSeconds(2));

        ReceptionConversation accepted = conversations.findByContactId(CONTACT).orElseThrow();
        ReceptionConversation reset = policy.presentTerms(accepted.resetForOrderItem(
                accepted.contractingUnitId(), accepted.environmentLabel(),
                accepted.environmentSourceMessageId(), accepted.selectedService(), NOW.plusSeconds(3)),
                List.of(), NOW.plusSeconds(3));
        conversations.save(reset);
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().termsStatus())
                .isEqualTo(br.com.urbana.connect.domain.reception.model.TermsStatus.PRESENTED);

        Clock checkoutClock = Clock.fixed(NOW.plusSeconds(4), ZoneOffset.UTC);
        var checkoutOrders = new OpenOrderService(policy, orders, conversations, audits, facts, checkoutClock);
        var formStore = mock(FiscalFormGateway.class);
        var profiles = mock(FiscalProfileGateway.class);
        when(formStore.save(any())).thenAnswer(call -> call.getArgument(0));
        when(profiles.save(any())).thenAnswer(call -> call.getArgument(0));
        when(profiles.bindCustomer(any(), anyBoolean())).thenReturn(true);
        var fiscalData = new FiscalDataService(profiles, asaas, conversations, checkoutClock);
        fiscalData.setContractingOrders(orders);
        var forms = new FiscalFormService(formStore, fiscalData, checkoutClock, "", Duration.ofHours(1), "test-secret");
        var current = checkoutOrders.get(CONTACT);
        assertThat(current.allAccepted()).isTrue();
        var link = forms.open(CONTACT, CONVERSATION, current.orderId(), current.revision());
        var savedForm = org.mockito.ArgumentCaptor.forClass(
                br.com.urbana.connect.domain.payment.model.FiscalFormRequest.class);
        verify(formStore).save(savedForm.capture());
        when(formStore.findByTokenHash(anyString())).thenReturn(Optional.of(savedForm.getValue()));
        var checkout = new PrivatePixCheckout(forms, () -> checkoutOrders, ExclusiveOperation.unguarded(),
                unitCharges, jointCharges, asaas, checkoutClock);
        var input = new FiscalDataInput(FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725",
                "ana@example.com", "01310000", "Rua A", "1", null, "Centro", "São Paulo", "SP", "Brasil");

        assertThat(checkout.submit(link.token(), link.verificationCode(), input).status()).isEqualTo("RECORDED");
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().termsStatus())
                .isEqualTo(br.com.urbana.connect.domain.reception.model.TermsStatus.ACCEPTED);
    }

    @Test
    void aNewTermsResourceRequestsFreshAcceptanceWithoutDiscardingThePriorAudit() {
        String unitId = unit("message-sala", "sala");
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala", "message-sala", unitId, NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("old-terms", NOW.plusSeconds(2));
        Clock nextClock = Clock.fixed(NOW.plusSeconds(3), ZoneOffset.UTC);
        var previous = new OpenOrderService(policy, orders, conversations, audits, facts, nextClock).get(CONTACT);
        assertThat(previous.allAccepted()).isTrue();

        var changedCatalog = policy.services().stream()
                .map(item -> new CommercialPolicyService.ServiceFixture(
                        item.serviceType(), item.name(), item.emoji(), item.description(), item.price(),
                        item.paymentUrl(), item.termsUrl().replace("/terms/", "/terms-v2/"),
                        item.briefingUrl(), item.briefingText(), item.available(), item.areaRule(),
                        item.scope(), item.deliverables(), item.process(), item.responsibilities(),
                        item.exclusions(), item.support()))
                .toList();
        var nextPolicy = new CommercialPolicyService(changedCatalog, TermsDocumentPolicy.of(
                changedCatalog.stream()
                        .map(item -> new TermsDocumentPolicy.ApprovedDocument(
                                item.serviceType(), item.termsUrl(), "v2"))
                        .toList()));
        var nextService = new OpenOrderService(nextPolicy, orders, conversations, audits, facts, nextClock);
        assertThat(nextService.get(CONTACT).allAccepted()).isFalse();
        var result = nextService.preparePayment(CONTACT, "PIX", nextClock.instant());

        assertThat(result.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(result.termsUrl()).contains("/terms-v2/");
        assertThat(result.order().revision()).isEqualTo(previous.revision() + 1);
        assertThat(audits.findByPresentationId("old-terms")).hasValueSatisfying(
                audit -> assertThat(audit.status()).isEqualTo(TermsConsentStatus.ACCEPTED));
        assertThat(asaas.pixRequests).isEmpty();
    }

    @Test
    void editorialMinutaTermsBlockPresentationAndLegacyAcceptedEvidenceBlocksCheckout() {
        CommercialPolicyService localPolicy = new CommercialPolicyService("http://localhost:3000");
        var localService = new OpenOrderService(localPolicy, orders, conversations, audits, facts,
                Clock.fixed(NOW, ZoneOffset.UTC));
        String unitId = unit("message-minuta", "sala");
        localService.addItem(CONTACT, "DECOR_PINTURA", "Decor Pintura", "sala", "message-minuta",
                unitId, NOW);

        assertThatThrownBy(() -> localService.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1)))
                .isInstanceOf(TermsApprovalPendingException.class)
                .hasMessageContaining("minuta");

        String resource = localPolicy.termsUrl("DECOR_PINTURA");
        TermsConsentAudit legacy = new TermsConsentAudit("legacy-minuta-terms", CONVERSATION, CONTACT,
                "turn-minuta", unitId, "sala", "message-minuta", "DECOR_PINTURA", resource,
                "2026-12-01", "invoke-minuta", "outbound-minuta", NOW, "accept-minuta",
                "event-accept-minuta", "Aceito os termos", NOW.plusSeconds(2), NOW.plusSeconds(2),
                TermsConsentStatus.ACCEPTED, 1, 2L);
        audits.savePresentationIfAbsent(legacy);
        ReceptionConversation conversation = conversations.findByContactId(CONTACT).orElseThrow()
                .bindContractingUnit(unitId, "sala", "message-minuta", NOW)
                .selectService("DECOR_PINTURA", NOW)
                .presentTerms(NOW)
                .activateTermsConsent("legacy-minuta-terms", NOW);
        conversation = conversation.acceptTerms(NOW.plusSeconds(2));
        conversations.save(conversation);

        assertThat(localService.get(CONTACT).allAccepted()).isFalse();
        assertThatThrownBy(() -> localService.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)))
                .isInstanceOf(TermsApprovalPendingException.class);

        PixCheckoutService localCheckout = new PixCheckoutService(properties, conversations,
                new TermsAcceptanceUseCase(audits, conversations, localPolicy.termsPolicy()),
                localPolicy, unitCharges, notices,
                asaas, Clock.fixed(NOW, ZoneOffset.UTC));
        ReceptionConversation acceptedLegacy = conversation;
        assertThatThrownBy(() -> localCheckout.createOrResume(acceptedLegacy, "PIX", NOW.plusSeconds(4)))
                .isInstanceOf(TermsNotAcceptedException.class);
        assertThat(asaas.pixRequests).isEmpty();
        assertThat(unitCharges.findCurrentByContractingUnitId(unitId)).isEmpty();
    }

    @Test
    void allFourCurrentEditorialPdfsBlockNewOrdersBeforeAcceptanceOrCharge() {
        CommercialPolicyService localPolicy = new CommercialPolicyService("http://localhost:3000");
        for (String service : List.of("DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA")) {
            String contact = "contact-blocked-" + service;
            String conversationId = "conversation-blocked-" + service;
            MemoryConversations localConversations = new MemoryConversations();
            localConversations.save(ReceptionConversation.start(conversationId, contact, NOW));
            MemoryOrders localOrders = new MemoryOrders();
            MemoryAudits localAudits = new MemoryAudits();
            OpenOrderService localService = new OpenOrderService(localPolicy, localOrders, localConversations,
                    localAudits, new MemoryFacts(), Clock.fixed(NOW, ZoneOffset.UTC));
            String label = "DECOR_FACHADA".equals(service) ? "parede externa" : "sala";
            String source = "message-blocked-" + service;
            localService.addItem(contact, service, service, label, source,
                    OpenOrderService.contractingUnitId(conversationId, source, label), NOW);
            assertThat(localPolicy.termsUrl(service)).contains("-2026-12-01.pdf");
            assertThatThrownBy(() -> localService.preparePayment(contact, "PIX", NOW.plusSeconds(1)))
                    .isInstanceOf(TermsApprovalPendingException.class)
                    .hasMessageContaining("minuta");
            assertThat(localAudits.count()).isZero();
            assertThat(localOrders.findByConversationId(conversationId)).isPresent();
        }
    }

    @Test
    void acceptanceBindsWhenTheModelRepeatsTheEnvironmentWithDifferentCase() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala", "message-sala",
                unit("message-sala", "sala"), NOW);
        OpenOrderService.PaymentOutcome presented = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        assertThat(presented.status()).isEqualTo("ACCEPTANCE_REQUIRED");

        acceptPresentedItem("presentation-case", "SALA", NOW.plusSeconds(2));

        OpenOrderService.PaymentOutcome paid = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3));
        assertThat(paid.status()).isEqualTo("AWAITING_PAYMENT");
        assertThat(paid.payment().amount()).isEqualByComparingTo("400.00");
    }

    @Test
    void theSameOrderCanSwitchFromPixToHostedCardWithoutTwoActiveCharges() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala-card", NOW.plusSeconds(2));
        OpenOrderService.PaymentOutcome pix = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(3));
        assertThat(pix.payment().mode()).isEqualTo("SINGLE_UNIT");
        PaymentCharge pixCharge = unitCharges.findCurrentByContractingUnitId(
                unit("message-sala", "sala")).orElseThrow();

        OpenOrderService.PaymentOutcome card = service.preparePayment(CONTACT, "CARD",
                NOW.plusSeconds(4));
        assertThat(card.payment().mode()).isEqualTo("SINGLE_UNIT");
        assertThat(card.payment().billingType()).isEqualTo("CREDIT_CARD");
        assertThat(asaas.cardRequests).hasSize(1);
        assertThat(asaas.canceledProviderIds).containsExactly(pixCharge.providerChargeId());
        assertThat(unitCharges.findAll().stream()
                .filter(charge -> charge.current() && charge.status() == PaymentChargeStatus.AWAITING_PAYMENT))
                .singleElement()
                .extracting(PaymentCharge::billingType).isEqualTo("CREDIT_CARD");

        var newPix = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(5)).payment();
        assertThat(newPix.providerChargeId()).isNotEqualTo(pixCharge.providerChargeId());
        assertThat(asaas.canceledCheckoutIds).containsExactly(card.payment().providerChargeId());
        assertThat(unitCharges.findAll()).filteredOn(PaymentCharge::awaitingPayment)
                .singleElement().extracting(PaymentCharge::providerChargeId).isEqualTo(newPix.providerChargeId());
    }

    @Test
    void jointOrderCanReturnToPixWithTheSameAcceptances() {
        acceptTwoItems();

        var first = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)).payment();
        var card = service.preparePayment(CONTACT, "CARD", NOW.plusSeconds(7)).payment();
        var second = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(8)).payment();
        var retry = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(9)).payment();

        assertThat(second.providerChargeId()).isNotEqualTo(first.providerChargeId());
        assertThat(retry.providerChargeId()).isEqualTo(second.providerChargeId());
        assertThat(asaas.canceledProviderIds).containsExactly(first.providerChargeId());
        assertThat(asaas.canceledCheckoutIds).containsExactly(card.providerChargeId());
        assertThat(jointCharges.findByContactId(CONTACT)).filteredOn(JointCharge::awaitingPayment)
                .singleElement().extracting(JointCharge::providerChargeId).isEqualTo(second.providerChargeId());
    }

    @Test
    void ambiguousJointCreationBlocksAnotherMethodAndOrderEdits() {
        acceptTwoItems();
        asaas.failPixAfterSubmitting = true;

        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)))
                .isInstanceOf(PaymentProviderUnavailableException.class);
        assertThatThrownBy(() -> service.preparePayment(CONTACT, "CARD", NOW.plusSeconds(7)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("must be reconciled");
        assertThatThrownBy(() -> service.removeItem(CONTACT, 2, NOW.plusSeconds(8)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("must be reconciled");
        assertThatThrownBy(() -> pixCheckout.createOrResumeForContact(CONTACT))
                .isInstanceOf(TermsNotAcceptedException.class);
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.cardRequests).isEmpty();
    }

    @Test
    void cancelsProviderChargeIfUnitActivationCannotBeSaved() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala", NOW.plusSeconds(2));
        unitCharges.failNextActivation = true;

        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)))
                .isInstanceOf(PaymentProviderUnavailableException.class);
        assertThat(asaas.canceledProviderIds).containsExactly("pay_1");
        assertThat(unitCharges.findAll()).singleElement().satisfies(charge -> {
            assertThat(charge.status()).isEqualTo(PaymentChargeStatus.SUPERSEDED);
            assertThat(charge.providerChargeId()).isEqualTo("pay_1");
        });
        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(4)).payment().providerChargeId())
                .isEqualTo("pay_2");
    }

    @Test
    void blocksUnitRetryWhenStagingWasCommittedAndCancellationIsUncertain() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala", NOW.plusSeconds(2));
        unitCharges.loseNextActivationAcknowledgment = true;
        asaas.failCancellation = true;

        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)))
                .isInstanceOf(PaymentProviderUnavailableException.class);
        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(4)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("must be reconciled");
        assertThat(unitCharges.findAll()).singleElement().satisfies(charge -> {
            assertThat(charge.status()).isEqualTo(PaymentChargeStatus.PAID_REVIEW_REQUIRED);
            assertThat(charge.providerChargeId()).isEqualTo("pay_1");
        });
        assertThat(asaas.cancellationAttempts).containsExactly("pay_1");
        assertThat(asaas.pixRequests).hasSize(1);
    }

    @Test
    void blocksJointRetryWhenStagingWasCommittedAndCancellationIsUncertain() {
        acceptTwoItems();
        jointCharges.loseNextActivationAcknowledgment = true;
        asaas.failCancellation = true;

        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)))
                .isInstanceOf(JointChargeCancellationRequiresReviewException.class);
        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(7)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("must be reconciled");
        assertThat(jointCharges.findCurrentByContactId(CONTACT)).hasValueSatisfying(charge -> {
            assertThat(charge.status()).isEqualTo(JointChargeStatus.REVIEW_REQUIRED);
            assertThat(charge.providerChargeId()).isEqualTo("pay_1");
        });
        var status = jointService.statusForContact(CONTACT);
        assertThat(status.invoiceUrl()).isNull();
        assertThat(status.pixPayload()).isNull();
        assertThat(asaas.cancellationAttempts).containsExactly("pay_1");
        assertThat(asaas.pixRequests).hasSize(1);
    }

    @Test
    void unitRemainsUnpublishedWhenStagingAcknowledgmentAndReviewWriteBothFail() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala", NOW.plusSeconds(2));
        unitCharges.loseNextActivationAcknowledgment = true;
        unitCharges.failNextReviewWrite = true;

        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)))
                .isInstanceOf(PaymentProviderUnavailableException.class);
        var staged = unitCharges.findByProviderChargeId("pay_1").orElseThrow();
        assertThat(staged.status()).isEqualTo(PaymentChargeStatus.PENDING_CREATION);
        assertThatThrownBy(() -> pixCheckout.createOrResumeForContact(CONTACT))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("must be reconciled");
        assertThat(receivePixCapture(staged.providerChargeId(), staged.id(), staged.expectedAmount()))
                .isEqualTo(AsaasWebhookService.Result.RETRY_ASSOCIATION);
        assertThat(asaas.cancellationAttempts).isEmpty();
        assertThat(asaas.pixRequests).hasSize(1);
    }

    @Test
    void jointRemainsUnpublishedWhenStagingAcknowledgmentAndReviewWriteBothFail() {
        acceptTwoItems();
        jointCharges.loseNextActivationAcknowledgment = true;
        jointCharges.failNextReviewWrite = true;

        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)))
                .isInstanceOf(JointChargeCancellationRequiresReviewException.class);
        var staged = jointCharges.findByProviderChargeId("pay_1").orElseThrow();
        assertThat(staged.status()).isEqualTo(JointChargeStatus.PENDING_CREATION);
        assertThat(jointService.statusForContact(CONTACT).invoiceUrl()).isNull();
        assertThat(jointService.historyForContact(CONTACT)).singleElement()
                .satisfies(history -> assertThat(history.pixPayload()).isNull());
        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(7)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("must be reconciled");
        assertThat(receivePixCapture(staged.providerChargeId(), staged.id(), staged.expectedAmount()))
                .isEqualTo(AsaasWebhookService.Result.RETRY_ASSOCIATION);
        assertThat(asaas.cancellationAttempts).isEmpty();
        assertThat(asaas.pixRequests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCommittedJointPublicationCanRecoverWithOrWithoutCheckoutRetry(boolean captureBeforeRetry) {
        acceptTwoItems();
        jointCharges.loseNextPublicationAcknowledgment = true;

        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)))
                .isInstanceOf(PaymentProviderUnavailableException.class).hasMessageContaining("publication");

        var charge = jointCharges.findCurrentByContactId(CONTACT).orElseThrow();
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                .isEqualTo(PaymentStatus.NOT_STARTED);
        if (!captureBeforeRetry) {
            assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(7)).payment().providerChargeId())
                    .isEqualTo(charge.providerChargeId());
            assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                    .isEqualTo(PaymentStatus.AWAITING_PROVIDER);
        }
        assertThat(receivePixCapture(charge.providerChargeId(), charge.id(), charge.expectedAmount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                .isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(asaas.cancellationAttempts).isEmpty();
        assertThat(asaas.pixRequests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCommittedUnitPublicationCanRecoverWithOrWithoutCheckoutRetry(boolean captureBeforeRetry) {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala", NOW.plusSeconds(2));
        unitCharges.loseNextPublicationAcknowledgment = true;

        assertThatThrownBy(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)))
                .isInstanceOf(PaymentProviderUnavailableException.class).hasMessageContaining("publication");

        var charge = unitCharges.findByProviderChargeId("pay_1").orElseThrow();
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                .isEqualTo(PaymentStatus.NOT_STARTED);
        if (!captureBeforeRetry) {
            assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(4)).payment().providerChargeId())
                    .isEqualTo(charge.providerChargeId());
            assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                    .isEqualTo(PaymentStatus.AWAITING_PROVIDER);
        }
        assertThat(receivePixCapture(charge.providerChargeId(), charge.id(), charge.expectedAmount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                .isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(asaas.cancellationAttempts).isEmpty();
        assertThat(asaas.pixRequests).hasSize(1);
    }

    private AsaasWebhookService.Result receivePixCapture(String providerId, String reference, BigDecimal amount) {
        return webhook.process(new AsaasWebhookEvent("evt-staged-payment", "PAYMENT_RECEIVED",
                new AsaasWebhookEvent.Payment(providerId, "cus_test", amount, "PIX", "RECEIVED", reference, false)),
                "payload");
    }

    private void acceptTwoItems() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.addItem(CONTACT, "DECOR_PINTURA", "Decor Pintura", "quarto",
                "message-quarto", unit("message-quarto", "quarto"), NOW.plusSeconds(1));
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(2));
        acceptPresentedItem("presentation-sala", NOW.plusSeconds(3));
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(4));
        acceptPresentedItem("presentation-quarto", NOW.plusSeconds(5));
    }

    @Test
    void switchesHostedCardToPixOnlyAfterCancelingTheCheckout() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "CARD", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-card", NOW.plusSeconds(2));
        var card = service.preparePayment(CONTACT, "CARD", NOW.plusSeconds(3)).payment();

        var pix = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(4)).payment();

        assertThat(asaas.canceledCheckoutIds).containsExactly(card.providerChargeId());
        assertThat(asaas.canceledProviderIds).isEmpty();
        assertThat(pix.billingType()).isEqualTo("PIX");
        assertThat(unitCharges.findAll()).filteredOn(PaymentCharge::awaitingPayment)
                .singleElement().extracting(PaymentCharge::providerChargeId).isEqualTo(pix.providerChargeId());
    }

    @Test
    void conversationalToolsExposeTheNumberedOrderAndSafeClarificationRejections() {
        MemoryTranscript transcript = new MemoryTranscript();
        transcript.add(message("message-sala", "Quero Decor Interiores para a sala."));
        transcript.add(message("message-quarto", "Também quero Decor Pintura no quarto."));
        transcript.add(message("message-varanda", "Na verdade, troque o quarto pela varanda."));
        StatefulDomainToolService tools = new StatefulDomainToolService(policy, conversations, facts,
                transcript);
        tools.setOpenOrderService(service);

        Map<String, Object> added = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Interiores", "environment", "sala"),
                context("message-sala"));
        assertThat(added).containsEntry("status", "ITEM_ADDED");
        assertThat(added.get("summary").toString())
                .startsWith("1. Decor Interiores — sala — R$ 400,00");

        tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Pintura", "environment", "quarto"),
                context("message-quarto"));
        Map<String, Object> current = tools.execute(DomainToolName.GET_OPEN_ORDER, CONTACT,
                Map.of(), context("message-quarto"));
        assertThat(current.get("summary").toString())
                .contains("1. Decor Interiores — sala — R$ 400,00")
                .contains("2. Decor Pintura — quarto — R$ 250,00")
                .contains("Total: R$ 650,00");
        assertThat(current).containsEntry("allAccepted", false)
                .containsEntry("nextAcceptanceItemNumber", 1);

        Map<String, Object> changed = tools.execute(DomainToolName.CHANGE_ORDER_ITEM, CONTACT,
                Map.of("itemNumber", 2, "environment", "varanda"),
                context("message-varanda"));
        assertThat(changed).containsEntry("status", "ITEM_CHANGED");
        assertThat(changed.get("summary").toString())
                .contains("2. Decor Pintura — varanda — R$ 250,00");

        Map<String, Object> removed = tools.execute(DomainToolName.REMOVE_ORDER_ITEM, CONTACT,
                Map.of("itemNumber", 1), context("message-varanda"));
        assertThat(removed).containsEntry("status", "ITEM_REMOVED");
        assertThat(removed.get("summary").toString())
                .startsWith("1. Decor Pintura — varanda — R$ 250,00");

        assertThatThrownBy(() -> tools.execute(DomainToolName.REMOVE_ORDER_ITEM, CONTACT,
                Map.of(), context("message-varanda")))
                .isInstanceOf(DomainToolInvocationUseCase.DomainRejectionException.class)
                .satisfies(error -> assertThat(
                        ((DomainToolInvocationUseCase.DomainRejectionException) error).code())
                        .isEqualTo("ORDER_ITEM_REQUIRED"));
        assertThatThrownBy(() -> tools.execute(DomainToolName.PREPARE_ORDER_PAYMENT, CONTACT,
                Map.of(), context("message-varanda")))
                .isInstanceOf(DomainToolInvocationUseCase.DomainRejectionException.class)
                .satisfies(error -> assertThat(
                        ((DomainToolInvocationUseCase.DomainRejectionException) error).code())
                        .isEqualTo("PAYMENT_METHOD_INVALID"));
    }

    @Test
    void addingASecondItemReplacesTheUnitChargeWithOneJointChargeAndLatePaymentNeedsReview() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala-joint", NOW.plusSeconds(2));
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3));
        PaymentCharge oldUnit = unitCharges.findCurrentByContractingUnitId(
                unit("message-sala", "sala")).orElseThrow();

        service.addItem(CONTACT, "DECOR_PINTURA", "Decor Pintura", "quarto",
                "message-quarto", unit("message-quarto", "quarto"), NOW.plusSeconds(4));
        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(5)).itemNumber())
                .isEqualTo(1);
        acceptPresentedItem("presentation-sala-joint-2", NOW.plusSeconds(6));
        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(7)).itemNumber())
                .isEqualTo(2);
        acceptPresentedItem("presentation-quarto-joint-2", NOW.plusSeconds(8));

        OpenOrderService.PaymentOutcome joint = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(9));
        assertThat(joint.payment().mode()).isEqualTo("JOINT");
        assertThat(asaas.canceledProviderIds).contains(oldUnit.providerChargeId());
        assertThat(unitCharges.findCurrentByContractingUnitId(unit("message-sala", "sala")))
                .isEmpty();
        assertThat(unitCharges.findById(oldUnit.id()).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.SUPERSEDED);
        JointCharge currentJoint = jointCharges.findCurrentByContactId(CONTACT).orElseThrow();
        assertThat(currentJoint.items()).hasSize(2);

        AsaasWebhookService.Result late = webhook.process(new AsaasWebhookEvent("evt-late-unit",
                "PAYMENT_RECEIVED", new AsaasWebhookEvent.Payment(oldUnit.providerChargeId(),
                "cus_test", new BigDecimal("400.00"), "PIX", "RECEIVED", oldUnit.id(), false)),
                "payload-late-unit");
        assertThat(late).isEqualTo(AsaasWebhookService.Result.SUPERSEDED_REVIEW);
        assertThat(unitCharges.findById(oldUnit.id()).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.PAID_ON_SUPERSEDED);
        assertThat(jointCharges.findCurrentByContactId(CONTACT).orElseThrow().id())
                .isEqualTo(currentJoint.id());
    }

    @Test
    void changingTheOrderWhileAChargeIsPayableRequiresFreshAcceptanceBeforeReplacement() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala-first", NOW.plusSeconds(2));
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3));
        PaymentCharge original = unitCharges.findAll().getFirst();

        service.changeItem(CONTACT, 1, null, null, "sala de estar", "message-sala-nova",
                unit("message-sala-nova", "sala de estar"), NOW.plusSeconds(4));
        OpenOrderService.PaymentOutcome pending = service.preparePayment(CONTACT, "PIX",
                NOW.plusSeconds(5));
        assertThat(pending.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(pending.itemNumber()).isEqualTo(1);
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(original.status()).isEqualTo(PaymentChargeStatus.AWAITING_PAYMENT);
    }

    private Map<String, Object> consultOrder() {
        StatefulDomainToolService tools = new StatefulDomainToolService(policy, conversations, facts,
                new MemoryTranscript());
        tools.setOpenOrderService(service);
        return tools.execute(DomainToolName.GET_OPEN_ORDER, CONTACT, Map.of(), context("consult"));
    }

    private void assertPaidConsultation() {
        assertThat(consultOrder()).containsEntry("status", "PAID")
                .containsEntry("nextAction", "OFFER_NEW_CONTRACT")
                .doesNotContainKey("nextAcceptanceItemNumber");
    }

    @Test
    void recurringPurchaseAfterPaidSingleUnitOpensNewOrderAndPreservesThePreviousOne() {
        webhook.setContractingOrders(orders);
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala-r1", unit("message-sala-r1", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala-r1", NOW.plusSeconds(2));
        var firstPayment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)).payment();
        assertThat(firstPayment.mode()).isEqualTo("SINGLE_UNIT");
        assertThat(receivePixCapture("evt-first-r1", firstPayment.providerChargeId(),
                firstPayment.chargeId(), firstPayment.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        ContractingOrder firstOrder = orders.findByConversationId(CONVERSATION).orElseThrow();
        PaymentCharge firstCharge = unitCharges.findById(firstPayment.chargeId()).orElseThrow();
        assertThat(firstCharge.status()).isEqualTo(PaymentChargeStatus.RELEASED);
        assertPaidConsultation();
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                .isEqualTo(PaymentStatus.CONFIRMED);

        OpenOrderService.OrderView second = service.addItem(CONTACT, "DECOR_PINTURA",
                "Decor Pintura", "quarto", "message-quarto-r1", unit("message-quarto-r1", "quarto"),
                NOW.plusSeconds(10));

        assertNewSingleOrder(second, firstOrder, firstPayment);
        verifySinglePayments(firstOrder, firstPayment);
    }

    private void assertNewSingleOrder(OpenOrderService.OrderView second, ContractingOrder firstOrder,
                                      OrderPaymentResult firstPayment) {
        assertThat(second.newPurchase()).isTrue();
        assertThat(second.items()).singleElement()
                .satisfies(item -> assertThat(item.serviceName()).isEqualTo("Decor Pintura"));
        assertThat(second.summary()).contains("1. Decor Pintura — quarto — R$ 250,00");
        assertThat(orders.findAllByConversationId(CONVERSATION)).hasSize(2);
        assertThat(orders.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        ReceptionConversation reset = conversations.findByContactId(CONTACT).orElseThrow();
        assertThat(reset.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
        assertThat(reset.termsStatus()).isEqualTo(TermsStatus.NOT_PRESENTED);
        assertThat(reset.contractingUnitId()).isEqualTo(unit("message-quarto-r1", "quarto"));
        assertThat(unitCharges.findById(firstPayment.chargeId()).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.RELEASED);
        assertThat(unitCharges.findById(firstPayment.chargeId()).orElseThrow().current()).isTrue();
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.canceledProviderIds).isEmpty();
    }

    private void verifySinglePayments(ContractingOrder firstOrder, OrderPaymentResult firstPayment) {
        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(12)))
                .satisfies(outcome -> {
                    assertThat(outcome.status()).isEqualTo("ACCEPTANCE_REQUIRED");
                    assertThat(outcome.itemNumber()).isEqualTo(1);
                });
        acceptPresentedItem("presentation-quarto-r1", NOW.plusSeconds(13));
        var secondPayment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(14)).payment();
        assertThat(secondPayment.mode()).isEqualTo("SINGLE_UNIT");
        assertThat(secondPayment.amount()).isEqualByComparingTo("250.00");
        assertThat(secondPayment.providerChargeId()).isNotEqualTo(firstPayment.providerChargeId());
        assertThat(asaas.pixRequests).hasSize(2);
        assertThat(asaas.canceledProviderIds).isEmpty();
        assertThat(unitCharges.findById(secondPayment.chargeId()).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.AWAITING_PAYMENT);
        assertThat(unitCharges.findById(firstPayment.chargeId()).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.RELEASED);
        assertThat(orders.findAllByConversationId(CONVERSATION)).hasSize(2);
        assertThat(orders.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);

        assertCaptureIsolation(firstPayment, secondPayment, firstOrder);
    }

    private void assertCaptureIsolation(OrderPaymentResult firstPayment, OrderPaymentResult secondPayment,
                                        ContractingOrder firstOrder) {
        AsaasWebhookService.Result duplicateOld = webhook.process(new AsaasWebhookEvent("evt-first-r1",
                "PAYMENT_RECEIVED", new AsaasWebhookEvent.Payment(firstPayment.providerChargeId(),
                "cus_test", firstPayment.amount(), "PIX", "RECEIVED", firstPayment.chargeId(), false)),
                "payload-duplicate-old");
        assertThat(duplicateOld).isEqualTo(AsaasWebhookService.Result.ALREADY_RELEASED);
        assertThat(unitCharges.findById(secondPayment.chargeId()).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.AWAITING_PAYMENT);
        assertThat(asaas.pixRequests).hasSize(2);

        assertThat(receivePixCapture("evt-second-r1", secondPayment.providerChargeId(),
                secondPayment.chargeId(), secondPayment.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        assertThat(unitCharges.findById(firstPayment.chargeId()).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.RELEASED);
        assertThat(unitCharges.findById(secondPayment.chargeId()).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.RELEASED);
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                .isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(orders.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        assertThat(asaas.canceledProviderIds).isEmpty();
    }

    @Test
    void recurringPurchaseAfterPaidJointOrderCreatesItsOwnJointChargeWithoutTouchingTheFirst() {
        webhook.setContractingOrders(orders);
        acceptTwoItems();
        var firstPayment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)).payment();
        assertThat(firstPayment.mode()).isEqualTo("JOINT");
        assertThat(receivePixCapture("evt-first-joint", firstPayment.providerChargeId(),
                firstPayment.chargeId(), firstPayment.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        JointCharge firstJoint = jointCharges.findById(firstPayment.chargeId()).orElseThrow();
        ContractingOrder firstOrder = orders.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(firstJoint.status()).isEqualTo(JointChargeStatus.RELEASED);
        assertPaidConsultation();

        MemoryTranscript transcript = new MemoryTranscript();
        transcript.add(message("message-varanda-r2", "Quero contratar Decor Interiores para a varanda."));
        StatefulDomainToolService tools = new StatefulDomainToolService(policy, conversations, facts, transcript);
        tools.setOpenOrderService(service);
        var created = tools.execute(DomainToolName.ADD_ORDER_ITEM, CONTACT,
                Map.of("serviceType", "Decor Interiores", "environment", "varanda", "orderIntent", "NEW_CONTRACT"),
                context("message-varanda-r2"));
        assertThat(created).containsEntry("newPurchase", true).containsEntry("status", "ITEM_ADDED");
        assertThat(consultOrder()).containsEntry("status", "OPEN")
                .containsEntry("nextAction", "REQUEST_TERMS_ACCEPTANCE");
        OpenOrderService.OrderView secondItem = service.addItem(CONTACT, "DECOR_REFORMA",
                "Decor Reforma", "cozinha", "message-cozinha-r2",
                unit("message-cozinha-r2", "cozinha"), NOW.plusSeconds(11));
        assertThat(secondItem.newPurchase()).isFalse();
        assertThat(secondItem.items()).hasSize(2);
        assertThat(orders.findAllByConversationId(CONVERSATION)).hasSize(2);
        assertThat(orders.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        assertThat(jointCharges.findById(firstJoint.id()).orElseThrow().status())
                .isEqualTo(JointChargeStatus.RELEASED);
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.canceledProviderIds).isEmpty();

        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(12)).itemNumber())
                .isEqualTo(1);
        acceptPresentedItem("presentation-varanda-r2", "varanda", NOW.plusSeconds(13));
        assertThat(service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(14)).itemNumber())
                .isEqualTo(2);
        acceptPresentedItem("presentation-cozinha-r2", "cozinha", NOW.plusSeconds(15));
        var secondPayment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(16)).payment();

        verifyJointPayments(firstPayment, secondPayment, firstJoint, firstOrder);
    }

    private void verifyJointPayments(OrderPaymentResult firstPayment, OrderPaymentResult secondPayment,
                                     JointCharge firstJoint, ContractingOrder firstOrder) {
        assertThat(secondPayment.mode()).isEqualTo("JOINT");
        assertThat(secondPayment.amount()).isEqualByComparingTo("850.00");
        assertThat(secondPayment.providerChargeId()).isNotEqualTo(firstPayment.providerChargeId());
        assertThat(asaas.pixRequests).hasSize(2);
        assertThat(asaas.canceledProviderIds).isEmpty();
        assertThat(jointCharges.findById(firstJoint.id()).orElseThrow().status())
                .isEqualTo(JointChargeStatus.RELEASED);
        assertThat(jointCharges.findById(secondPayment.chargeId()).orElseThrow().status())
                .isEqualTo(JointChargeStatus.AWAITING_PAYMENT);
        assertThat(jointCharges.findCurrentByContactId(CONTACT).orElseThrow().id())
                .isEqualTo(secondPayment.chargeId());

        assertThat(webhook.process(new AsaasWebhookEvent("evt-first-joint", "PAYMENT_RECEIVED",
                new AsaasWebhookEvent.Payment(firstPayment.providerChargeId(), "cus_test",
                        firstPayment.amount(), "PIX", "RECEIVED", firstPayment.chargeId(), false)),
                "payload-duplicate-joint"))
                .isEqualTo(AsaasWebhookService.Result.ALREADY_RELEASED);
        assertThat(asaas.pixRequests).hasSize(2);
        assertThat(jointCharges.findById(secondPayment.chargeId()).orElseThrow().status())
                .isEqualTo(JointChargeStatus.AWAITING_PAYMENT);

        assertThat(receivePixCapture("evt-second-joint", secondPayment.providerChargeId(),
                secondPayment.chargeId(), secondPayment.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        assertThat(jointCharges.findById(firstJoint.id()).orElseThrow().status())
                .isEqualTo(JointChargeStatus.RELEASED);
        assertThat(jointCharges.findById(secondPayment.chargeId()).orElseThrow().status())
                .isEqualTo(JointChargeStatus.RELEASED);
        assertThat(orders.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        assertThat(asaas.canceledProviderIds).isEmpty();
    }

    @Test
    void pendingOrderRepeatedPaymentDoesNotDuplicateChargeAndSeparateContractAsksForClarification() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala-pending", unit("message-sala-pending", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala-pending", NOW.plusSeconds(2));
        var first = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)).payment();
        var repeated = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(4)).payment();

        assertThat(repeated.providerChargeId()).isEqualTo(first.providerChargeId());
        assertThat(asaas.pixRequests).hasSize(1);

        var item = paintingRequest("message-quarto-pending");
        Instant requestedAt = NOW.plusSeconds(5);
        assertThatThrownBy(() -> service.addItem(CONTACT, item, "NEW_CONTRACT", requestedAt))
                .isInstanceOf(OrderToolException.class)
                .satisfies(error -> {
                    OrderToolException rejection = (OrderToolException) error;
                    assertThat(rejection.code()).isEqualTo("OPEN_ORDER_EXISTS");
                    assertThat(rejection.customerMessage()).contains("pedido em aberto",
                            "não gerar outra cobrança");
                });
        assertThat(orders.findAllByConversationId(CONVERSATION)).hasSize(1);
        assertThat(orders.findByConversationId(CONVERSATION).orElseThrow().items()).hasSize(1);
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.canceledProviderIds).isEmpty();
    }

    @Test
    void paidOrderExplainsWhyItCannotChangeAndDoesNotCreateAnotherCharge() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala-paid", unit("message-sala-paid", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-sala-paid", NOW.plusSeconds(2));
        var payment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)).payment();
        assertThat(consultOrder()).containsEntry("status", "PAYMENT_PENDING")
                .containsEntry("nextAction", "CHECK_PAYMENT_STATUS");
        assertThat(receivePixCapture("evt-paid-guard", payment.providerChargeId(),
                payment.chargeId(), payment.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);

        java.util.List<OrderToolException> rejections = java.util.List.of(
                rejection(() -> service.changeItem(CONTACT, 1, null, null, "varanda",
                        "message-varanda-paid", unit("message-varanda-paid", "varanda"),
                        NOW.plusSeconds(4))),
                rejection(() -> service.removeItem(CONTACT, 1, NOW.plusSeconds(5))),
                rejection(() -> service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6))),
                rejection(() -> service.addItem(CONTACT, paintingRequest("message-quarto-paid"),
                        "ADD_TO_OPEN_ORDER", NOW.plusSeconds(7))));

        assertThat(rejections).isNotEmpty().allSatisfy(error -> {
            assertThat(error.code()).isEqualTo("ORDER_ALREADY_PAID");
            assertThat(error.customerMessage()).containsAnyOf("já foi pago", "já foi confirmado")
                    .contains("contratar outro ambiente")
                    .doesNotContainIgnoringCase("pague novamente");
        });
        assertThat(orders.findAllByConversationId(CONVERSATION)).hasSize(1);
        assertThat(orders.findByConversationId(CONVERSATION).orElseThrow().items()).hasSize(1);
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.canceledProviderIds).isEmpty();
    }

    @Test
    void fiscalCheckoutFromAPaidOrderIsRejectedForTheNextOrderAtTheSameRevision() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-fiscal-old", unit("message-fiscal-old", "sala"), NOW);
        ContractingOrder oldOrder = orders.findByConversationId(CONVERSATION).orElseThrow();
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-fiscal-old", NOW.plusSeconds(2));
        var payment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)).payment();
        assertThat(receivePixCapture("evt-fiscal-old-paid", payment.providerChargeId(),
                payment.chargeId(), payment.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);

        var next = service.addItem(CONTACT, paintingRequest("message-fiscal-next"),
                "NEW_CONTRACT", NOW.plusSeconds(5));
        ContractingOrder nextOrder = orders.findByConversationId(CONVERSATION).orElseThrow();

        assertThat(next.newPurchase()).isTrue();
        assertThat(next.revision()).isEqualTo(1L);
        assertThat(oldOrder.revision()).isEqualTo(1L);
        assertThat(nextOrder.id()).isNotEqualTo(oldOrder.id());
        assertThatThrownBy(() -> service.prepareFiscalCheckout(CONTACT, CONVERSATION,
                oldOrder.id(), oldOrder.revision(), NOW.plusSeconds(6)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("order changed");
        assertThatThrownBy(() -> service.prepareFiscalCheckout(CONTACT, CONVERSATION,
                null, next.revision(), NOW.plusSeconds(6)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("order changed");
    }

    private OpenOrderService.ItemRequest paintingRequest(String message) {
        return new OpenOrderService.ItemRequest("DECOR_PINTURA", "Decor Pintura", "quarto", message,
                unit(message, "quarto"));
    }

    @Test
    void singlePurchaseAfterPaidJointOrderDoesNotReuseThePreviousCharge() {
        webhook.setContractingOrders(orders);
        acceptTwoItems();
        var joint = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)).payment();
        assertThat(receivePixCapture("evt-first-joint-single", joint.providerChargeId(),
                joint.chargeId(), joint.amount())).isEqualTo(AsaasWebhookService.Result.RELEASED);

        var next = service.addItem(CONTACT, paintingRequest("message-after-joint"),
                "NEW_CONTRACT", NOW.plusSeconds(10));
        assertThat(next.newPurchase()).isTrue();
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(11));
        acceptPresentedItem("presentation-after-joint", "quarto", NOW.plusSeconds(12));
        var single = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(13)).payment();

        assertThat(single.mode()).isEqualTo("SINGLE_UNIT");
        assertThat(single.providerChargeId()).isNotEqualTo(joint.providerChargeId());
        assertThat(jointCharges.findById(joint.chargeId()).orElseThrow().released()).isTrue();
        assertThat(asaas.canceledProviderIds).isEmpty();
    }

    @Test
    void unknownIntentCannotMutateAnOrder() {
        var item = paintingRequest("message-intent");
        assertThatThrownBy(() -> service.addItem(CONTACT, item, "UNKNOWN", NOW))
                .isInstanceOfSatisfying(OrderToolException.class,
                        error -> assertThat(error.code()).isEqualTo("ORDER_INTENT_INVALID"));
        assertThat(orders.findAllByConversationId(CONVERSATION)).isEmpty();
        assertThat(service.addItem(CONTACT, item, "  ", NOW).items()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void webhookRejectsPaymentIfItsOrderNoLongerContainsTheChargedUnits(boolean joint) {
        webhook.setContractingOrders(orders);
        if (joint) {
            acceptTwoItems();
        } else {
            service.addItem(CONTACT, paintingRequest("message-capture"), null, NOW);
            service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
            acceptPresentedItem("presentation-capture", "quarto", NOW.plusSeconds(2));
        }
        var payment = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)).payment();
        var order = orders.findByConversationId(CONVERSATION).orElseThrow();
        orders.save(ContractingOrder.open(order.id(), CONVERSATION, CONTACT, NOW.plusSeconds(7)));

        assertThat(receivePixCapture("evt-changed", payment.providerChargeId(),
                payment.chargeId(), payment.amount())).isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        assertThat(conversations.findByContactId(CONTACT).orElseThrow().paymentStatus())
                .isNotEqualTo(PaymentStatus.CONFIRMED);
    }

    @Test
    void paidCustomerKeepsOrderHistoryAndBriefingWithoutRetroactiveAcceptanceOrNewChargeUnderDefaultPolicy() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-paid-history", NOW.plusSeconds(2));
        var paid = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)).payment();
        String briefingUrl = paid.items().getFirst().briefingUrl();
        assertThat(briefingUrl).contains("/briefing/");
        assertThat(receivePixCapture("evt-paid-history", paid.providerChargeId(), paid.chargeId(), paid.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);

        ContractingOrder orderBefore = orders.findByConversationId(CONVERSATION).orElseThrow();
        TermsConsentAudit auditBefore = audits.findByPresentationId("presentation-paid-history").orElseThrow();
        PaymentCharge chargeBefore = unitCharges.findById(paid.chargeId()).orElseThrow();
        ReceptionConversation conversationBefore = conversations.findByContactId(CONTACT).orElseThrow();
        int auditsBefore = audits.count();
        int chargeRequestsBefore = asaas.pixRequests.size();
        String token = briefingUrl.substring(briefingUrl.indexOf("/briefing/") + "/briefing/".length());
        assertThat(new BriefingPageService(unitCharges).access(token).released()).isTrue();

        CommercialPolicyService defaultPolicy = new CommercialPolicyService();
        OpenOrderService defaultService = new OpenOrderService(defaultPolicy, orders, conversations, audits,
                facts, Clock.fixed(NOW.plusSeconds(4), ZoneOffset.UTC));
        OpenOrderService.Consultation consultation = defaultService.consult(CONTACT);
        assertThat(consultation.state()).isEqualTo(OpenOrderService.OrderState.PAID);
        assertThat(consultation.order().items()).singleElement().satisfies(item -> {
            assertThat(item.accepted()).isTrue();
            assertThat(item.termsPresentationId()).isEqualTo("presentation-paid-history");
            assertThat(item.acceptedAt()).isEqualTo(NOW.plusSeconds(2));
        });
        assertThat(consultation.order().summary()).isEqualTo(orderBefore.summary());
        assertThat(consultation.order().total()).isEqualByComparingTo(orderBefore.total());
        assertThat(consultation.order().history()).hasSameSizeAs(orderBefore.history());
        assertThat(defaultService.get(CONTACT).items()).singleElement()
                .extracting(OpenOrderService.OrderView.Item::accepted).isEqualTo(true);

        assertThat(orders.findByConversationId(CONVERSATION)).contains(orderBefore);
        assertThat(audits.findByPresentationId("presentation-paid-history")).contains(auditBefore);
        assertThat(auditBefore.status()).isEqualTo(TermsConsentStatus.ACCEPTED);
        assertThat(auditBefore.termsVersion()).isEqualTo(TestTermsDocuments.FIXTURE_VERSION);
        assertThat(unitCharges.findById(paid.chargeId())).contains(chargeBefore);
        assertThat(chargeBefore.released()).isTrue();
        assertThat(conversations.findByContactId(CONTACT)).contains(conversationBefore);
        assertThat(new BriefingPageService(unitCharges).access(token).released()).isTrue();
        assertThat(asaas.pixRequests).hasSize(chargeRequestsBefore);
        assertThat(audits.count()).isEqualTo(auditsBefore);

        OpenOrderService.OrderView newPurchase = defaultService.addItem(CONTACT, "DECOR_PINTURA",
                "Decor Pintura", "quarto", "message-new-purchase",
                unit("message-new-purchase", "quarto"), NOW.plusSeconds(5));
        assertThat(newPurchase.newPurchase()).isTrue();
        assertThatThrownBy(() -> defaultService.preparePayment(CONTACT, "PIX", NOW.plusSeconds(6)))
                .isInstanceOf(TermsApprovalPendingException.class)
                .hasMessageContaining("not explicitly approved");
        assertThat(asaas.pixRequests).hasSize(chargeRequestsBefore);
        assertThat(audits.count()).isEqualTo(auditsBefore);
        assertThat(orders.findById(orderBefore.id())).contains(orderBefore);
        assertThat(audits.findByPresentationId("presentation-paid-history")).contains(auditBefore);
        assertThat(unitCharges.findById(paid.chargeId())).contains(chargeBefore);
        assertThat(new BriefingPageService(unitCharges).access(token).released()).isTrue();
    }

    @Test
    void versionChangePreservesHistoricalPaidOrderWhileNewPurchaseRequiresFreshApprovedVersion() {
        service.addItem(CONTACT, "DECOR_INTERIORES", "Decor Interiores", "sala",
                "message-sala", unit("message-sala", "sala"), NOW);
        service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(1));
        acceptPresentedItem("presentation-history-v1", NOW.plusSeconds(2));
        var paid = service.preparePayment(CONTACT, "PIX", NOW.plusSeconds(3)).payment();
        String briefingUrl = paid.items().getFirst().briefingUrl();
        assertThat(receivePixCapture("evt-history-v1", paid.providerChargeId(), paid.chargeId(), paid.amount()))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);

        ContractingOrder paidOrderBefore = orders.findByConversationId(CONVERSATION).orElseThrow();
        TermsConsentAudit oldAudit = audits.findByPresentationId("presentation-history-v1").orElseThrow();
        PaymentCharge oldCharge = unitCharges.findById(paid.chargeId()).orElseThrow();
        int chargeRequestsBefore = asaas.pixRequests.size();
        String token = briefingUrl.substring(briefingUrl.indexOf("/briefing/") + "/briefing/".length());

        TermsDocumentPolicy version2Terms = TermsDocumentPolicy.of(List.of(
                "DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA").stream()
                .map(item -> new TermsDocumentPolicy.ApprovedDocument(
                        item, TestTermsDocuments.fixtureResource(item), "v2"))
                .toList());
        CommercialPolicyService version2Policy = new CommercialPolicyService(version2Terms);
        Clock version2Clock = Clock.fixed(NOW.plusSeconds(4), ZoneOffset.UTC);
        TermsAcceptanceUseCase version2Acceptance = new TermsAcceptanceUseCase(
                audits, conversations, version2Terms);
        PixCheckoutService version2Pix = new PixCheckoutService(properties, conversations, version2Acceptance,
                version2Policy, unitCharges, notices, asaas, version2Clock);
        version2Pix.setContractingOrders(orders);
        version2Pix.setJointCharges(jointCharges);
        JointChargeService version2Joint = new JointChargeService(properties, conversations, audits,
                version2Policy, jointCharges, asaas, version2Clock);
        version2Joint.setContractingOrders(orders);
        version2Joint.setUnitCharges(unitCharges);
        OrderPaymentRouter version2Router = new OrderPaymentRouter(version2Pix, version2Joint, unitCharges,
                jointCharges, asaas, conversations, version2Clock);
        OpenOrderService version2Service = new OpenOrderService(version2Policy, orders, conversations, audits,
                facts, version2Clock);
        version2Service.setPaymentRouter(version2Router);
        version2Service.setPixCheckoutService(version2Pix);

        OpenOrderService.Consultation paidConsultation = version2Service.consult(CONTACT);
        assertThat(paidConsultation.state()).isEqualTo(OpenOrderService.OrderState.PAID);
        assertThat(paidConsultation.order().items()).singleElement().satisfies(item -> {
            assertThat(item.accepted()).isTrue();
            assertThat(item.termsPresentationId()).isEqualTo("presentation-history-v1");
        });
        assertThat(paidConsultation.order().history()).hasSameSizeAs(paidOrderBefore.history());
        assertThat(orders.findById(paidOrderBefore.id())).contains(paidOrderBefore);
        assertThat(audits.findByPresentationId("presentation-history-v1")).contains(oldAudit);
        assertThat(oldAudit.status()).isEqualTo(TermsConsentStatus.ACCEPTED);
        assertThat(oldAudit.termsVersion()).isEqualTo("v1");
        assertThat(unitCharges.findById(paid.chargeId())).contains(oldCharge);
        assertThat(new BriefingPageService(unitCharges).access(token).released()).isTrue();

        OpenOrderService.OrderView newPurchase = version2Service.addItem(CONTACT, "DECOR_PINTURA",
                "Decor Pintura", "quarto", "message-new-version",
                unit("message-new-version", "quarto"), NOW.plusSeconds(5));
        assertThat(newPurchase.newPurchase()).isTrue();
        OpenOrderService.PaymentOutcome presented = version2Service.preparePayment(
                CONTACT, "PIX", NOW.plusSeconds(6));
        assertThat(presented.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(presented.order().items()).singleElement()
                .extracting(OpenOrderService.OrderView.Item::accepted).isEqualTo(false);

        // An old-version acceptance cannot satisfy a new purchase under the new approval.
        acceptPresentedItem("presentation-new-stale-v1", "quarto", NOW.plusSeconds(7), "v1");
        assertThat(version2Service.get(CONTACT).allAccepted()).isFalse();
        OpenOrderService.PaymentOutcome staleRejected = version2Service.preparePayment(
                CONTACT, "PIX", NOW.plusSeconds(8));
        assertThat(staleRejected.status()).isEqualTo("ACCEPTANCE_REQUIRED");
        assertThat(staleRejected.order().allAccepted()).isFalse();
        assertThat(asaas.pixRequests).hasSize(chargeRequestsBefore);

        acceptPresentedItem("presentation-new-current-v2", "quarto", NOW.plusSeconds(9), "v2");
        OpenOrderService.PaymentOutcome currentPurchase = version2Service.preparePayment(
                CONTACT, "PIX", NOW.plusSeconds(10));
        assertThat(currentPurchase.status()).isEqualTo("AWAITING_PAYMENT");
        assertThat(currentPurchase.payment().mode()).isEqualTo("SINGLE_UNIT");
        assertThat(asaas.pixRequests).hasSize(chargeRequestsBefore + 1);
        assertThat(orders.findById(paidOrderBefore.id())).contains(paidOrderBefore);
        assertThat(audits.findByPresentationId("presentation-history-v1")).contains(oldAudit);
        assertThat(unitCharges.findById(paid.chargeId())).contains(oldCharge);
        assertThat(new BriefingPageService(unitCharges).access(token).released()).isTrue();
    }

    private static OrderToolException rejection(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(call);
        assertThat(thrown).isInstanceOf(OrderToolException.class);
        return (OrderToolException) thrown;
    }

    private AsaasWebhookService.Result receivePixCapture(String eventId, String providerId,
                                                         String reference, BigDecimal amount) {
        return webhook.process(new AsaasWebhookEvent(eventId, "PAYMENT_RECEIVED",
                new AsaasWebhookEvent.Payment(providerId, "cus_test", amount, "PIX", "RECEIVED",
                        reference, false)), "payload-" + eventId);
    }

    private static ToolExecutionContext context(String sourceMessageId) {
        return context(sourceMessageId, NOW);
    }

    private static ToolExecutionContext context(String sourceMessageId, Instant at) {
        return new ToolExecutionContext(new ActiveTurnLease("session-1", "turn-1", CONTACT,
                sourceMessageId, ActiveTurnLeaseStatus.RUNNING, at, at.plusSeconds(30), null, 0,
                "claim-1", List.of(sourceMessageId)), at);
    }

    private static ReceptionMessage message(String id, String text) {
        return message(id, text, NOW);
    }

    private static ReceptionMessage message(String id, String text, Instant createdAt) {
        return new ReceptionMessage(id, id, "correlation-1", CONVERSATION, CONTACT,
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT,
                ReceptionMessageType.TEXT, text, null, id, createdAt);
    }

    private static ReceptionMessage outbound(String id, ReceptionMessageSender sender, String text,
                                             Instant createdAt) {
        return new ReceptionMessage(id, id, "correlation-1", CONVERSATION, CONTACT,
                ReceptionMessageDirection.OUTBOUND, sender, ReceptionMessageType.TEXT, text,
                null, null, createdAt);
    }

    private String unit(String sourceMessageId, String label) {
        return OpenOrderService.contractingUnitId(CONVERSATION, sourceMessageId, label);
    }

    private void acceptPresentedItem(String presentationId, Instant acceptedAt) {
        ReceptionConversation conversation = conversations.findByContactId(CONTACT).orElseThrow();
        acceptPresentedItem(presentationId, conversation.environmentLabel(), acceptedAt);
    }

    private void acceptPresentedItem(String presentationId, String environmentSnapshot, Instant acceptedAt) {
        acceptPresentedItem(presentationId, environmentSnapshot, acceptedAt, TestTermsDocuments.FIXTURE_VERSION);
    }

    private void acceptPresentedItem(String presentationId, String environmentSnapshot, Instant acceptedAt,
                                     String version) {
        ReceptionConversation conversation = conversations.findByContactId(CONTACT).orElseThrow();
        assertThat(conversation.termsStatus())
                .isEqualTo(br.com.urbana.connect.domain.reception.model.TermsStatus.PRESENTED);
        String resource = policy.termsUrl(conversation.selectedService());
        Instant presentedAt = acceptedAt.minusSeconds(1);
        TermsConsentAudit presentation = new TermsConsentAudit(presentationId, conversation.id(),
                CONTACT, "turn-" + presentationId, conversation.contractingUnitId(),
                environmentSnapshot, conversation.environmentSourceMessageId(),
                conversation.selectedService(), resource, version, "invoke-" + presentationId,
                "outbound-" + presentationId, presentedAt, null, null, null, null, presentedAt,
                TermsConsentStatus.PRESENTED, conversation.version(), null);
        audits.savePresentationIfAbsent(presentation);
        audits.acceptIfPresented(presentationId, "event-" + presentationId,
                "message-" + presentationId, "Aceito os termos", conversation.version(), acceptedAt);
        conversations.save(conversation.activateTermsConsent(presentationId, presentedAt)
                .acceptTerms(acceptedAt));
    }

    private static final class MemoryTranscript implements ReceptionTranscriptGateway {
        private final Map<String, ReceptionMessage> messages = new LinkedHashMap<>();

        void add(ReceptionMessage message) {
            messages.put(message.eventId(), message);
        }

        @Override
        public boolean appendIfAbsent(ReceptionMessage message) {
            return messages.putIfAbsent(message.eventId(), message) == null;
        }

        @Override
        public Optional<ReceptionMessage> findByEventId(String eventId) {
            return Optional.ofNullable(messages.get(eventId));
        }

        @Override
        public List<ReceptionMessage> findByConversationId(String conversationId) {
            return messages.values().stream()
                    .filter(message -> message.conversationId().equals(conversationId)).toList();
        }
    }

    private static final class MemoryConversations implements ReceptionConversationGateway {
        private final Map<String, ReceptionConversation> byContact = new LinkedHashMap<>();

        @Override
        public Optional<ReceptionConversation> findByContactId(String contactId) {
            return Optional.ofNullable(byContact.get(contactId));
        }

        @Override
        public ReceptionConversation save(ReceptionConversation conversation) {
            byContact.put(conversation.contactId(), conversation);
            return conversation;
        }

        @Override
        public ReceptionConversation saveExpected(ReceptionConversation conversation,
                                                  long expectedVersion) {
            ReceptionConversation current = byContact.get(conversation.contactId());
            if (current == null || current.version() != expectedVersion) {
                throw new IllegalStateException("reception conversation changed concurrently");
            }
            return save(conversation);
        }
    }

    private static final class MemoryOrders implements ContractingOrderGateway {
        private final Map<String, ContractingOrder> byId = new LinkedHashMap<>();

        @Override
        public Optional<ContractingOrder> findById(String id) {
            return Optional.ofNullable(byId.get(id));
        }

        @Override
        public Optional<ContractingOrder> findByConversationId(String conversationId) {
            return byId.values().stream()
                    .filter(order -> order.conversationId().equals(conversationId))
                    .reduce((first, last) -> last);
        }

        @Override
        public Optional<ContractingOrder> findByContactId(String contactId) {
            return byId.values().stream()
                    .filter(order -> order.contactId().equals(contactId))
                    .reduce((first, last) -> last);
        }

        @Override
        public List<ContractingOrder> findAllByConversationId(String conversationId) {
            return byId.values().stream()
                    .filter(order -> order.conversationId().equals(conversationId)).toList();
        }

        @Override
        public Optional<ContractingOrder> findByContractingUnitId(String contractingUnitId) {
            return byId.values().stream()
                    .filter(order -> order.items().stream()
                            .anyMatch(item -> item.contractingUnitId().equals(contractingUnitId)))
                    .findFirst();
        }

        @Override
        public ContractingOrder save(ContractingOrder order) {
            byId.put(order.id(), order);
            return order;
        }

        @Override
        public ContractingOrder saveExpected(ContractingOrder order, long expectedVersion) {
            ContractingOrder current = byId.get(order.id());
            if (current == null || current.version() != expectedVersion) {
                throw new IllegalStateException("contracting order changed concurrently");
            }
            return save(order);
        }
    }

    private static final class MemoryAudits implements TermsConsentAuditGateway {
        private final Map<String, TermsConsentAudit> byId = new LinkedHashMap<>();

        int count() {
            return byId.size();
        }

        @Override
        public Optional<TermsConsentAudit> findByPresentationId(String presentationId) {
            return Optional.ofNullable(byId.get(presentationId));
        }

        @Override
        public Optional<TermsConsentAudit> findPresented(String conversationId,
                                                         String contractingUnitId) {
            return byId.values().stream()
                    .filter(audit -> audit.conversationId().equals(conversationId))
                    .filter(audit -> audit.contractingUnitId().equals(contractingUnitId))
                    .filter(audit -> audit.status() == TermsConsentStatus.PRESENTED)
                    .max((left, right) -> left.presentedAt().compareTo(right.presentedAt()));
        }

        @Override
        public Optional<TermsConsentAudit> findLatestAccepted(String conversationId,
                                                              String contractingUnitId) {
            return byId.values().stream()
                    .filter(audit -> audit.conversationId().equals(conversationId))
                    .filter(audit -> audit.contractingUnitId().equals(contractingUnitId))
                    .filter(audit -> audit.status() == TermsConsentStatus.ACCEPTED)
                    .max((left, right) -> left.acceptedAt().compareTo(right.acceptedAt()));
        }

        @Override
        public TermsConsentAudit savePresentationIfAbsent(TermsConsentAudit audit) {
            byId.putIfAbsent(audit.presentationId(), audit);
            return byId.get(audit.presentationId());
        }

        @Override
        public TermsConsentAudit acceptIfPresented(String presentationId, String acceptanceEventId,
                                                   String acceptanceMessageId,
                                                   String acceptanceTextExact,
                                                   long conversationVersion, Instant acceptedAt) {
            TermsConsentAudit current = byId.get(presentationId);
            if (current == null) {
                throw new IllegalStateException("terms presentation evidence is missing");
            }
            TermsConsentAudit accepted = current.accept(acceptanceMessageId, acceptanceEventId,
                    acceptanceTextExact, acceptedAt, conversationVersion);
            byId.put(presentationId, accepted);
            return accepted;
        }
    }

    private static final class MemoryFacts implements CustomerFactGateway {
        private final List<CustomerFact> values = new ArrayList<>();

        @Override
        public List<CustomerFact> findCurrentByContactId(String contactId, Instant at) {
            return values;
        }

        @Override
        public List<CustomerFact> findByContactId(String contactId) {
            return values;
        }

        @Override
        public CustomerFact save(CustomerFact fact) {
            values.add(fact);
            return fact;
        }
    }

    private static final class MemoryPaymentCharges implements PaymentChargeGateway {
        private final Map<String, PaymentCharge> byId = new LinkedHashMap<>();
        private boolean failNextActivation;
        private boolean loseNextActivationAcknowledgment;
        private boolean failNextReviewWrite;
        private boolean loseNextPublicationAcknowledgment;

        List<PaymentCharge> findAll() {
            return List.copyOf(byId.values());
        }

        @Override
        public Optional<PaymentCharge> findById(String id) {
            return Optional.ofNullable(byId.get(id));
        }

        @Override
        public Optional<PaymentCharge> findByIdempotencyKey(String idempotencyKey) {
            return byId.values().stream()
                    .filter(charge -> charge.idempotencyKey().equals(idempotencyKey)).findFirst();
        }

        @Override
        public Optional<PaymentCharge> findCurrentByContractingUnitId(String contractingUnitId) {
            return byId.values().stream()
                    .filter(charge -> charge.current()
                            && charge.contractingUnitId().equals(contractingUnitId))
                    .findFirst();
        }

        @Override
        public Optional<PaymentCharge> findByProviderChargeId(String providerChargeId) {
            return byId.values().stream()
                    .filter(charge -> providerChargeId.equals(charge.providerChargeId())).findFirst();
        }

        @Override
        public Optional<PaymentCharge> findByBriefingTokenHash(String briefingTokenHash) {
            return byId.values().stream()
                    .filter(charge -> briefingTokenHash.equals(charge.briefingTokenHash())).findFirst();
        }

        @Override
        public List<PaymentCharge> findByConversationId(String conversationId) {
            return byId.values().stream()
                    .filter(charge -> charge.conversationId().equals(conversationId)).toList();
        }

        @Override
        public PaymentCharge create(PaymentCharge charge) {
            byId.put(charge.id(), charge);
            return charge;
        }

        @Override
        public PaymentCharge save(PaymentCharge charge) {
            boolean staging = charge.status() == PaymentChargeStatus.PENDING_CREATION && charge.providerChargeId() != null;
            if (failNextActivation && staging) {
                failNextActivation = false;
                throw new IllegalStateException("storage unavailable during activation");
            }
            if (failNextReviewWrite && charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED) {
                failNextReviewWrite = false;
                throw new IllegalStateException("review write failed before commit");
            }
            byId.put(charge.id(), charge);
            if (loseNextActivationAcknowledgment && staging) {
                loseNextActivationAcknowledgment = false;
                throw new IllegalStateException("activation write acknowledgement lost");
            }
            if (loseNextPublicationAcknowledgment && charge.awaitingPayment()) {
                loseNextPublicationAcknowledgment = false;
                throw new IllegalStateException("publication write acknowledgement lost");
            }
            return charge;
        }

        @Override
        public boolean markReleased(String chargeId, String providerStatus, Instant now) {
            PaymentCharge current = byId.get(chargeId);
            if (current == null || current.status() != PaymentChargeStatus.AWAITING_PAYMENT
                    || !current.current()) {
                return false;
            }
            byId.put(chargeId, current.release(providerStatus, now));
            return true;
        }
    }

    private static final class MemoryJointCharges implements JointChargeGateway {
        private final Map<String, JointCharge> byId = new LinkedHashMap<>();
        private boolean loseNextActivationAcknowledgment;
        private boolean failNextReviewWrite;
        private boolean loseNextPublicationAcknowledgment;

        @Override
        public Optional<JointCharge> findById(String id) {
            return Optional.ofNullable(byId.get(id));
        }

        @Override
        public Optional<JointCharge> findByIdempotencyKey(String idempotencyKey) {
            return byId.values().stream()
                    .filter(charge -> charge.idempotencyKey().equals(idempotencyKey)).findFirst();
        }

        @Override
        public Optional<JointCharge> findCurrentByContactId(String contactId) {
            return byId.values().stream()
                    .filter(charge -> charge.current() && charge.contactId().equals(contactId))
                    .reduce((first, last) -> last);
        }

        @Override
        public Optional<JointCharge> findByProviderChargeId(String providerChargeId) {
            return byId.values().stream()
                    .filter(charge -> providerChargeId.equals(charge.providerChargeId())).findFirst();
        }

        @Override
        public Optional<JointCharge> findByBriefingTokenHash(String briefingTokenHash) {
            return byId.values().stream()
                    .filter(charge -> charge.items().stream().anyMatch(item ->
                            briefingTokenHash.equals(item.briefingTokenHash())))
                    .findFirst();
        }

        @Override
        public List<JointCharge> findByContactId(String contactId) {
            List<JointCharge> result = new ArrayList<>();
            byId.values().stream()
                    .filter(charge -> charge.contactId().equals(contactId))
                    .forEach(result::add);
            java.util.Collections.reverse(result);
            return result;
        }

        @Override
        public JointCharge create(JointCharge charge) {
            byId.put(charge.id(), charge);
            return charge;
        }

        @Override
        public JointCharge save(JointCharge charge) {
            if (failNextReviewWrite && charge.status() == JointChargeStatus.REVIEW_REQUIRED) {
                failNextReviewWrite = false;
                throw new IllegalStateException("review write failed before commit");
            }
            byId.put(charge.id(), charge);
            if (loseNextActivationAcknowledgment && charge.status() == JointChargeStatus.PENDING_CREATION
                    && charge.providerChargeId() != null) {
                loseNextActivationAcknowledgment = false;
                throw new IllegalStateException("activation write acknowledgement lost");
            }
            if (loseNextPublicationAcknowledgment && charge.awaitingPayment()) {
                loseNextPublicationAcknowledgment = false;
                throw new IllegalStateException("publication write acknowledgement lost");
            }
            return charge;
        }

        @Override
        public boolean markReleased(String chargeId, String providerStatus, Instant now) {
            JointCharge current = byId.get(chargeId);
            if (current == null || !current.awaitingPayment()) {
                return false;
            }
            byId.put(chargeId, current.release(now));
            return true;
        }
    }

    private static final class MemoryEvents implements PaymentEventGateway {
        private final Map<String, PaymentEventRecord> values = new HashMap<>();

        @Override
        public boolean recordIfAbsent(PaymentEventRecord event) {
            return values.putIfAbsent(event.eventId(), event) == null;
        }
    }

    private static final class NoopNotices implements BriefingReleaseNoticeGateway {
        private final Map<String, BriefingReleaseNotice> values = new LinkedHashMap<>();

        @Override
        public BriefingReleaseNotice recordIfAbsent(BriefingReleaseNotice notice) {
            return values.computeIfAbsent(notice.chargeId(), ignored -> notice);
        }

        @Override
        public Optional<BriefingReleaseNotice> findByChargeId(String chargeId) {
            return Optional.ofNullable(values.get(chargeId));
        }

        @Override
        public long countByChargeId(String chargeId) {
            return values.containsKey(chargeId) ? 1 : 0;
        }
    }

    private static final class FakeAsaas implements AsaasPaymentGateway {
        private final List<PixChargeRequest> pixRequests = new ArrayList<>();
        private final List<HostedCardCheckoutRequest> cardRequests = new ArrayList<>();
        private final List<String> canceledProviderIds = new ArrayList<>();
        private final List<String> canceledCheckoutIds = new ArrayList<>();
        private final List<String> cancellationAttempts = new ArrayList<>();
        private int sequence;
        private int refundRequests;
        private boolean failPixAfterSubmitting;
        private boolean failCancellation;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public AsaasPixCharge createPixCharge(PixChargeRequest request) {
            pixRequests.add(request);
            if (failPixAfterSubmitting) {
                throw new PaymentProviderUnavailableException("provider response was lost");
            }
            sequence++;
            String providerId = "pay_" + sequence;
            return new AsaasPixCharge(providerId, "PENDING", "https://sandbox.asaas.com/i/" + providerId,
                    "000201010212PIX-COPY-PASTE", "encoded", Instant.parse("2026-11-30T23:59:59Z"));
        }

        @Override
        public AsaasHostedCheckout createCardCheckout(HostedCardCheckoutRequest request) {
            cardRequests.add(request);
            sequence++;
            return new AsaasHostedCheckout("checkout_" + sequence, "ACTIVE",
                    "https://sandbox.asaas.com/checkout/checkout_" + sequence,
                    request.externalReference());
        }

        @Override
        public List<AsaasProviderPayment> findCheckoutPayments(String checkoutId) {
            return List.of();
        }

        @Override
        public AsaasCustomer ensureCustomer(AsaasCustomerRequest request) {
            return new AsaasCustomer("cus_fiscal_1", request.name(), request.taxId());
        }

        @Override
        public boolean supportsCancellation() {
            return true;
        }

        @Override
        public void cancelCharge(String providerChargeId) {
            cancellationAttempts.add(providerChargeId);
            if (failCancellation) {
                throw new PaymentProviderUnavailableException("cancellation acknowledgment was lost");
            }
            if (!canceledProviderIds.contains(providerChargeId)) {
                canceledProviderIds.add(providerChargeId);
            }
        }

        @Override
        public void cancelCheckout(String checkoutId) {
            canceledCheckoutIds.add(checkoutId);
        }
    }
}
