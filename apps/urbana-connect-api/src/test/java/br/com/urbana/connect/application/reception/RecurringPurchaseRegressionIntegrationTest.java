package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.notice.NoticePreferenceService;
import br.com.urbana.connect.application.payment.AsaasWebhookEvent;
import br.com.urbana.connect.application.payment.AsaasWebhookService;
import br.com.urbana.connect.application.payment.BriefingLinkDeliveryService;
import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.application.payment.FiscalDataInput;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.application.payment.JointChargeService;
import br.com.urbana.connect.application.payment.OrderPaymentRouter;
import br.com.urbana.connect.application.payment.PaymentProperties;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.reception.tools.DomainToolInvocationUseCase;
import br.com.urbana.connect.application.reception.tools.StatefulDomainToolService;
import br.com.urbana.connect.application.reception.tools.ToolExecutionContext;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentEventGateway;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLease;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLeaseStatus;
import br.com.urbana.connect.domain.reception.model.AgentSessionLink;
import br.com.urbana.connect.domain.reception.model.AgentUsage;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionTurn;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.AgentSessionLinkGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTurnGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "urbana.payments.asaas.enabled=true",
        "urbana.payments.asaas.transport=fake",
        "urbana.payments.asaas.customer-id=cus_test_sandbox",
        "urbana.payments.asaas.api-key=test-api-key-not-used",
        "urbana.payments.asaas.webhook-token=test-webhook-token-0123456789abcdef",
        "urbana.payments.briefing-base-url=http://localhost:8080",
        "urbana.payments.poc-api.enabled=true",
        "urbana.payments.poc-api.token=test-poc-token"
})
@Testcontainers
class RecurringPurchaseRegressionIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final String CONTACT = "poc:recorrente-ficticio";
    private static final String CONVERSATION = "conversation-recorrencia-ficticia";

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("recorrencia103"));
    }

    @Autowired MongoTemplate mongoTemplate;
    @Autowired ReceptionConversationGateway conversationGateway;
    @Autowired TermsConsentAuditGateway auditGateway;
    @Autowired ContractingOrderGateway orderGateway;
    @Autowired FiscalProfileGateway fiscalProfileGateway;
    @Autowired PaymentChargeGateway unitCharges;
    @Autowired JointChargeGateway jointCharges;
    @Autowired PaymentEventGateway eventGateway;
    @Autowired BriefingReleaseNoticeGateway noticeGateway;
    @Autowired BriefingRetentionGateway retentionGateway;
    @Autowired BriefingPageService briefingPageService;
    @Autowired FakeAsaas fakeAsaas;
    @Autowired MutableClock clock;

    private CommercialPolicyService policy;
    private PaymentProperties properties;
    private ReceptionTranscriptGateway transcript;
    private CustomerFactGateway facts;
    private NoticePreferenceGateway noticePreferences;
    private NoticePreferenceService notices;
    private MemoryLocatorVault locatorVault;
    private FiscalDataService fiscalData;
    private OpenOrderService orders;
    private AsaasWebhookService webhook;
    private StatefulDomainToolService tools;

    @BeforeEach
    void setUp() {
        for (String collection : List.of("reception_conversations",
                "reception_contracting_orders", "reception_terms_consent_audits",
                "reception_customer_facts", "reception_messages",
                "payment_charges", "joint_charges", "payment_events",
                "briefing_release_notices", "payment_fiscal_profiles",
                "fiscal_form_requests", "briefing_locators", "notice_preferences",
                "briefing_retention_dispositions")) {
            mongoTemplate.remove(new Query(), collection);
        }
        clock.set(NOW);
        fakeAsaas.reset();
        properties = new PaymentProperties();
        properties.getAsaas().setEnabled(true);
        properties.getAsaas().setTransport("fake");
        properties.getAsaas().setApiKey("test-api-key-not-used");
        properties.getAsaas().setCustomerId("cus_test_sandbox");
        properties.setBriefingBaseUrl("http://localhost:8080");
        transcript = new MemoryTranscript();
        facts = new MemoryFacts();
        noticePreferences = new MemoryNoticePreferences();
        notices = new NoticePreferenceService(noticePreferences, conversationGateway, orderGateway);
        locatorVault = new MemoryLocatorVault();
        installPolicy(TestTermsDocuments.service());
        conversationGateway.save(ReceptionConversation.start(CONVERSATION, CONTACT, clock.instant()));
    }

    private void installPolicy(CommercialPolicyService selectedPolicy) {
        policy = selectedPolicy;
        TermsAcceptanceUseCase acceptance = new TermsAcceptanceUseCase(
                auditGateway, conversationGateway, policy.termsPolicy());
        PixCheckoutService pix = new PixCheckoutService(properties, conversationGateway, acceptance,
                policy, unitCharges, noticeGateway, fakeAsaas, clock);
        JointChargeService joint = new JointChargeService(properties, conversationGateway, auditGateway,
                policy, jointCharges, fakeAsaas, clock);
        fiscalData = new FiscalDataService(fiscalProfileGateway, fakeAsaas, conversationGateway, clock);
        fiscalData.setContractingOrders(orderGateway);
        pix.setContractingOrders(orderGateway);
        pix.setJointCharges(jointCharges);
        pix.setFiscalDataService(fiscalData);
        pix.setBriefingLocatorVault(locatorVault);
        joint.setContractingOrders(orderGateway);
        joint.setUnitCharges(unitCharges);
        joint.setFiscalDataService(fiscalData);
        joint.setBriefingLocatorVault(locatorVault);
        OrderPaymentRouter router = new OrderPaymentRouter(pix, joint, unitCharges, jointCharges,
                fakeAsaas, conversationGateway, clock);
        orders = new OpenOrderService(policy, orderGateway, conversationGateway, auditGateway,
                facts, clock);
        orders.setPaymentRouter(router);
        orders.setPixCheckoutService(pix);
        orders.setFiscalDataService(fiscalData);
        webhook = new AsaasWebhookService(eventGateway, unitCharges, conversationGateway, policy,
                noticeGateway, clock, jointCharges, fakeAsaas);
        webhook.setContractingOrders(orderGateway);
        tools = new StatefulDomainToolService(policy, conversationGateway, facts, transcript);
        tools.setOpenOrderService(orders);
        tools.setTermsAcceptanceUseCase(acceptance);
        tools.setPixCheckoutService(pix);
        tools.setFiscalDataService(fiscalData);
    }

    @Test
    void newPurchaseAfterFinanceReviewReusesReviewedProfileWithoutThirdPartyChangeOrDuplicateCharge() {
        fakeAsaas.ambiguous = true;
        addItem("msg-sala-revisao", "Quero Decor Interiores para a sala.", "Decor Interiores", "sala");
        prepareAndAcceptFirstItem("terms-sala-revisao",
                TestTermsDocuments.fixtureResource("DECOR_INTERIORES"));
        advance();
        orders.get(CONTACT);
        FiscalDataInput fiscalInput = new FiscalDataInput(FiscalPersonType.INDIVIDUAL,
                "Pessoa Fictícia", "52998224725", "ficticia@example.com", "01310000",
                "Rua Fictícia", "100", null, "Centro", "São Paulo", "SP", "Brasil",
                "(11) 98888-7777");
        assertThatThrownBy(() -> fiscalData.submit(CONTACT, fiscalInput))
                .isInstanceOf(FiscalReviewRequiredException.class);
        var pending = fiscalProfileGateway.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(pending.asaasCustomerId()).isNull();
        assertThat(fiscalProfileGateway.pendingReviews()).hasSize(1);
        long profilesBefore = mongoTemplate.getCollection("payment_fiscal_profiles").countDocuments();

        fakeAsaas.ambiguous = false;
        assertThat(fiscalProfileGateway.bindCustomer(
                pending.withAsaasCustomer("cus_escolhido", clock.instant()), true)).isTrue();
        assertThat(fiscalProfileGateway.reviewedByFinance(pending.id())).isTrue();
        var resumed = fiscalData.submit(CONTACT, fiscalInput);
        assertThat(resumed.duplicate()).isTrue();
        assertThat(resumed.profile().id()).isEqualTo(pending.id());
        assertThat(resumed.profile().asaasCustomerId()).isEqualTo("cus_escolhido");
        assertThat(fakeAsaas.customerRequests).isEmpty();
        assertThat(fakeAsaas.phoneUpdates).allSatisfy(update ->
                assertThat(update).startsWith("cus_escolhido:"));

        Map<String, Object> firstPrepared = prepareOrderPayment();
        String firstChargeId = firstPrepared.get("chargeId").toString();
        String firstProviderId = firstPrepared.get("providerChargeId").toString();
        assertThat(webhook.process(pixPaid("evt-revisao-primeiro", firstProviderId, firstChargeId,
                new BigDecimal("400.00")), "hash-revisao-primeiro").name()).isEqualTo("RELEASED");
        ContractingOrder firstOrder = orderGateway.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(fakeAsaas.requests).hasSize(1);

        addItem("msg-quarto-nova-compra", "Quero contratar Decor Pintura para o quarto.",
                "Decor Pintura", "quarto", "NEW_CONTRACT", "ITEM_ADDED");
        ContractingOrder secondOrder = orderGateway.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(secondOrder.id()).isNotEqualTo(firstOrder.id());
        assertThat(orderGateway.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        prepareAndAcceptFirstItem("terms-quarto-nova-compra",
                TestTermsDocuments.fixtureResource("DECOR_PINTURA"));
        advance();
        orders.get(CONTACT);
        var reused = fiscalData.submit(CONTACT, fiscalInput);
        assertThat(reused.duplicate()).isTrue();
        assertThat(reused.profile().id()).isEqualTo(pending.id());
        assertThat(reused.profile().asaasCustomerId()).isEqualTo("cus_escolhido");
        assertThat(fiscalProfileGateway.reviewedByFinance(pending.id())).isTrue();
        assertThat(fakeAsaas.customerRequests).isEmpty();
        assertThat(fakeAsaas.phoneUpdates).isNotEmpty().allSatisfy(update ->
                assertThat(update).startsWith("cus_escolhido:"));

        Map<String, Object> secondPrepared = prepareOrderPayment();
        String secondChargeId = secondPrepared.get("chargeId").toString();
        String secondProviderId = secondPrepared.get("providerChargeId").toString();
        assertThat(secondProviderId).isNotEqualTo(firstProviderId);
        assertThat(fakeAsaas.requests).hasSize(2);
        assertThat(unitCharges.findById(firstChargeId).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.RELEASED);
        assertThat(unitCharges.findById(secondChargeId).orElseThrow().current()).isTrue();
        assertThat(mongoTemplate.getCollection("payment_fiscal_profiles").countDocuments())
                .isEqualTo(profilesBefore);
        assertThat(fakeAsaas.customerRequests).isEmpty();
    }

    @Test
    void newPurchaseUnderNewApprovedTermsRejectsOldVersionAndResumesPaidBriefing() {
        addItem("msg-sala-v1", "Quero Decor Interiores para a sala.", "Decor Interiores", "sala");
        prepareAndAcceptFirstItem("terms-sala-v1", TestTermsDocuments.fixtureResource("DECOR_INTERIORES"));
        submitFiscalData();
        Map<String, Object> firstPrepared = prepareOrderPayment();
        String firstChargeId = firstPrepared.get("chargeId").toString();
        String firstProviderId = firstPrepared.get("providerChargeId").toString();
        String firstBriefingUrl = briefingUrl(firstPrepared, 0);
        assertThat(webhook.process(pixPaid("evt-terms-v1-paid", firstProviderId, firstChargeId,
                new BigDecimal("400.00")), "hash-terms-v1").name()).isEqualTo("RELEASED");
        ContractingOrder paidOrderBefore = orderGateway.findByConversationId(CONVERSATION).orElseThrow();
        String paidUnit = paidOrderBefore.items().getFirst().contractingUnitId();
        TermsConsentAudit oldAudit = auditGateway.findByPresentationId("terms-sala-v1").orElseThrow();
        PaymentCharge oldCharge = unitCharges.findById(firstChargeId).orElseThrow();
        String oldToken = firstBriefingUrl.substring(firstBriefingUrl.lastIndexOf('/') + 1);
        assertThat(oldAudit.status()).isEqualTo(TermsConsentStatus.ACCEPTED);
        assertThat(oldAudit.termsVersion()).isEqualTo(TestTermsDocuments.FIXTURE_VERSION);
        assertThat(oldCharge.status()).isEqualTo(PaymentChargeStatus.RELEASED);
        assertThat(briefingPageService.access(oldToken).released()).isTrue();
        assertThat(fakeAsaas.requests).hasSize(1);

        TermsDocumentPolicy version2Terms = TermsDocumentPolicy.of(
                List.of("DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA").stream()
                        .map(service -> new TermsDocumentPolicy.ApprovedDocument(
                                service, TestTermsDocuments.fixtureResource(service), "v2"))
                        .toList());
        installPolicy(new CommercialPolicyService(version2Terms));
        advance();

        assertThat(getOpenOrder()).containsEntry("status", "PAID")
                .containsEntry("nextAction", "OFFER_NEW_CONTRACT");
        assertThat(orderGateway.findById(paidOrderBefore.id())).contains(paidOrderBefore);
        assertThat(auditGateway.findByPresentationId("terms-sala-v1")).contains(oldAudit);
        assertThat(unitCharges.findById(firstChargeId)).contains(oldCharge);
        assertThat(briefingPageService.access(oldToken).released()).isTrue();

        addItem("msg-varanda-v2", "Quero contratar Decor Interiores para a varanda.",
                "Decor Interiores", "varanda", "NEW_CONTRACT", "ITEM_ADDED");
        ContractingOrder newOrder = orderGateway.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(newOrder.id()).isNotEqualTo(paidOrderBefore.id());
        assertThat(newOrder.items()).singleElement()
                .extracting(item -> item.accepted()).isEqualTo(false);
        advance();
        Map<String, Object> presented = execute(DomainToolName.PREPARE_ORDER_PAYMENT,
                "pay-varanda-v2", Map.of("method", "PIX"));
        assertThat(presented).containsEntry("status", "ACCEPTANCE_REQUIRED");
        assertThat(presented.get("termsUrl")).isEqualTo(TestTermsDocuments.fixtureResource("DECOR_INTERIORES"));
        assertThat(fakeAsaas.requests).hasSize(1);

        acceptCurrentTerms("terms-varanda-stale-v1", "v1");
        advance();
        Map<String, Object> stale = execute(DomainToolName.PREPARE_ORDER_PAYMENT,
                "pay-varanda-stale", Map.of("method", "PIX"));
        assertThat(stale).containsEntry("status", "ACCEPTANCE_REQUIRED");
        assertThat(fakeAsaas.requests).hasSize(1);
        assertThat(orderGateway.findByConversationId(CONVERSATION).orElseThrow().items())
                .allSatisfy(item -> assertThat(item.accepted()).isFalse());

        acceptCurrentTerms("terms-varanda-v2", "v2");
        advance();
        Map<String, Object> secondPrepared = prepareOrderPayment();
        assertThat(secondPrepared.get("mode")).isEqualTo("SINGLE_UNIT");
        assertThat(secondPrepared.get("chargeId")).isNotEqualTo(firstChargeId);
        assertThat(secondPrepared.get("providerChargeId")).isNotEqualTo(firstProviderId);
        assertThat(fakeAsaas.requests).hasSize(2);
        assertThat(orderGateway.findById(paidOrderBefore.id())).contains(paidOrderBefore);
        assertThat(auditGateway.findByPresentationId("terms-sala-v1")).contains(oldAudit);
        assertThat(unitCharges.findById(firstChargeId)).contains(oldCharge);
        assertThat(briefingPageService.access(oldToken).released()).isTrue();

        BriefingLinkDeliveryService reissue = new BriefingLinkDeliveryService(
                conversationGateway, unitCharges, jointCharges, properties);
        reissue.setBriefingRetentionGateway(retentionGateway);
        reissue.setBriefingLocatorVault(locatorVault);
        reissue.setContractingOrders(orderGateway);
        var resumed = reissue.reissueRequestedLink(CONTACT,
                "Pode reenviar o link da ficha da sala?", clock.instant().plusSeconds(2));
        assertThat(resumed.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(resumed.environmentLabel()).isEqualTo("sala");
        assertThat(resumed.unitId()).isEqualTo(paidUnit);
        String resumedLink = resumed.linkOptional().orElseThrow();
        BriefingPageService.BriefingAccess resumedAccess = briefingPageService.access(
                resumedLink.substring(resumedLink.lastIndexOf('/') + 1));
        assertThat(resumedAccess.found()).isTrue();
        assertThat(resumedAccess.released()).isTrue();
        assertThat(resumedAccess.contractingUnitId()).isEqualTo(paidUnit);
        assertThat(resumedAccess.serviceType()).isEqualTo("DECOR_INTERIORES");
        assertThat(orderGateway.findById(paidOrderBefore.id())).contains(paidOrderBefore);
        assertThat(auditGateway.findByPresentationId("terms-sala-v1")).contains(oldAudit);
        assertThat(unitCharges.findById(firstChargeId)).contains(oldCharge);
    }

    @Test
    void paidJointOrderIsReportedPaidAndNewPurchasePreservesEverythingOwn() {
        addItem("msg-sala", "Quero Decor Interiores para a sala.", "Decor Interiores", "sala");
        addItem("msg-quarto", "Quero Decor Pintura para o quarto.", "Decor Pintura", "quarto");
        prepareAndAcceptFirstItem("terms-sala", TestTermsDocuments.fixtureResource("DECOR_INTERIORES"), 1);
        prepareAndAcceptFirstItem("terms-quarto", TestTermsDocuments.fixtureResource("DECOR_PINTURA"), 2);
        submitFiscalData();
        Map<String, Object> prepared = prepareOrderPayment();
        String firstChargeId = prepared.get("chargeId").toString();
        String firstProviderId = prepared.get("providerChargeId").toString();
        String firstBriefingUrl = briefingUrl(prepared, 0);
        String secondBriefingUrl = briefingUrl(prepared, 1);
        ContractingOrder firstOrder = orderGateway.findByConversationId(CONVERSATION).orElseThrow();
        String firstUnit = firstOrder.items().getFirst().contractingUnitId();
        String firstSalaUnit = firstOrder.items().stream()
                .filter(item -> item.environmentLabel().equals("sala")).findFirst().orElseThrow()
                .contractingUnitId();
        String firstQuartoUnit = firstOrder.items().stream()
                .filter(item -> item.environmentLabel().equals("quarto")).findFirst().orElseThrow()
                .contractingUnitId();
        notices.offer(CONTACT, firstUnit, CONVERSATION, "terms-sala", "outbound-terms-sala", NOW);
        notices.recordChoice(CONTACT, firstUnit, br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus.GRANTED,
                "msg-aviso", "evt-aviso", "AVISOS SIM", NOW.plusSeconds(1));
        NoticePreference firstNotice = notices.find(CONTACT, firstUnit).orElseThrow();

        assertThat(webhook.process(pixPaid("evt-joint-paid", firstProviderId, firstChargeId,
                new BigDecimal("650.00")), "hash-joint")
                .name()).isEqualTo("RELEASED");
        Map<String, Object> paidConsult = getOpenOrder();
        assertThat(paidConsult).containsEntry("status", "PAID")
                .containsEntry("nextAction", "OFFER_NEW_CONTRACT")
                .doesNotContainKey("nextAcceptanceItemNumber");
        assertThat(paidConsult.get("customerMessage").toString()).contains("já foi pago");

        addItem("msg-varanda", "Quero contratar Decor Interiores para a varanda.",
                "Decor Interiores", "varanda", "NEW_CONTRACT", "ITEM_ADDED");
        assertThat(orderGateway.findAllByConversationId(CONVERSATION)).hasSize(2);
        assertThat(orderGateway.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        ContractingOrder secondOrder = orderGateway.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(secondOrder.id()).isNotEqualTo(firstOrder.id());
        assertThat(secondOrder.summary()).doesNotContain("sala", "quarto")
                .contains("Decor Interiores — varanda — R$ 400,00", "Total: R$ 400,00");
        ReceptionConversation reset = conversationGateway.findByContactId(CONTACT).orElseThrow();
        assertThat(reset.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
        assertThat(reset.termsStatus()).isEqualTo(TermsStatus.NOT_PRESENTED);
        String newUnitId = secondOrder.items().getFirst().contractingUnitId();
        notices.offer(CONTACT, newUnitId, CONVERSATION, "terms-varanda",
                "outbound-terms-varanda", clock.instant());
        notices.recordChoice(CONTACT, newUnitId,
                br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus.WITHDRAWN,
                "msg-aviso-novo", "evt-aviso-novo", "AVISOS NÃO", clock.instant().plusSeconds(1));
        assertThat(notices.isGranted(CONTACT, newUnitId)).isFalse();
        assertThat(notices.find(CONTACT, firstUnit).orElseThrow()).isEqualTo(firstNotice);

        Map<String, Object> openConsult = getOpenOrder();
        assertThat(openConsult).containsEntry("status", "OPEN")
                .containsEntry("nextAction", "REQUEST_TERMS_ACCEPTANCE");
        assertThat(openConsult.get("summary").toString()).contains("varanda").doesNotContain("sala", "quarto");

        prepareAndAcceptFirstItem("terms-varanda", TestTermsDocuments.fixtureResource("DECOR_INTERIORES"));
        submitFiscalData();
        Map<String, Object> secondPrepared = prepareOrderPayment();
        String secondChargeId = secondPrepared.get("chargeId").toString();
        String secondProviderId = secondPrepared.get("providerChargeId").toString();
        assertThat(secondProviderId).isNotEqualTo(firstProviderId);
        assertThat(new BigDecimal(secondPrepared.get("amount").toString()))
                .isEqualByComparingTo("400.00");
        assertThat(fakeAsaas.requests).hasSize(2);
        assertThat(fakeAsaas.canceledProviderIds).isEmpty();

        Map<String, Object> pendingConsult = getOpenOrder();
        assertThat(pendingConsult).containsEntry("status", "PAYMENT_PENDING")
                .containsEntry("nextAction", "CHECK_PAYMENT_STATUS")
                .doesNotContainKey("nextAcceptanceItemNumber");
        assertThat(pendingConsult.get("customerMessage").toString()).contains("Não pague novamente");
        Map<String, Object> repeated = prepareOrderPayment();
        assertThat(repeated.get("providerChargeId")).isEqualTo(secondProviderId);
        assertThat(fakeAsaas.requests).hasSize(2);

        assertThat(webhook.process(pixPaid("evt-joint-paid", firstProviderId, firstChargeId,
                new BigDecimal("650.00")), "hash-joint").name()).isEqualTo("ALREADY_RELEASED");
        assertThat(unitCharges.findById(secondChargeId).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.AWAITING_PAYMENT);
        assertThat(fakeAsaas.requests).hasSize(2);

        assertThat(orderGateway.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        assertThat(jointCharges.findById(firstChargeId).orElseThrow().released()).isTrue();
        assertThat(unitCharges.findById(secondChargeId).orElseThrow().current()).isTrue();
        assertThat(countAudit("terms-sala")).isEqualTo(TermsConsentStatus.ACCEPTED);
        assertThat(countAudit("terms-quarto")).isEqualTo(TermsConsentStatus.ACCEPTED);
        assertThat(notices.find(CONTACT, firstUnit).orElseThrow()).isEqualTo(firstNotice);
        assertThat(fiscalProfileGateway.findByConversationId(CONVERSATION)).isPresent();
        assertThat(firstOrder.items()).hasSize(2);
        assertThat(firstOrder.summary()).contains("Total: R$ 650,00");
        String oldToken = firstBriefingUrl.substring(firstBriefingUrl.lastIndexOf('/') + 1);
        BriefingPageService.BriefingAccess oldAccess = briefingPageService.access(oldToken);
        assertThat(oldAccess.found()).isTrue();
        assertThat(oldAccess.released()).isTrue();
        assertThat(firstOrder.items().stream()
                .map(br.com.urbana.connect.domain.reception.model.ContractingOrderItem::contractingUnitId))
                .contains(oldAccess.contractingUnitId());
        assertThat(transcript.findByConversationId(CONVERSATION)).hasSizeGreaterThanOrEqualTo(2);

        BriefingLinkDeliveryService reissue = new BriefingLinkDeliveryService(
                conversationGateway, unitCharges, jointCharges, properties);
        reissue.setBriefingRetentionGateway(retentionGateway);
        reissue.setBriefingLocatorVault(locatorVault);
        reissue.setContractingOrders(orderGateway);
        String salaHashBefore = jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstSalaUnit).orElseThrow().briefingTokenHash();
        String quartoHashBefore = jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstQuartoUnit).orElseThrow().briefingTokenHash();
        String pendingHashBefore = unitCharges.findById(secondChargeId).orElseThrow()
                .briefingTokenHash();
        Instant reissueAt = clock.instant().plusSeconds(2);
        var ambiguous = reissue.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing?", reissueAt);
        assertThat(ambiguous.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.CLARIFICATION_REQUIRED);
        assertThat(ambiguous.linkOptional()).isEmpty();
        assertThat(ambiguous.options()).containsExactlyInAnyOrder("sala", "quarto");
        assertThat(ambiguous.pendingOptions()).contains("varanda");
        assertThat(jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstSalaUnit).orElseThrow().briefingTokenHash())
                .isEqualTo(salaHashBefore);
        assertThat(jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstQuartoUnit).orElseThrow().briefingTokenHash())
                .isEqualTo(quartoHashBefore);
        assertThat(unitCharges.findById(secondChargeId).orElseThrow().briefingTokenHash())
                .isEqualTo(pendingHashBefore);

        var quartoResult = reissue.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing do quarto?", reissueAt);
        assertThat(quartoResult.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(quartoResult.environmentLabel()).isEqualTo("quarto");
        assertThat(quartoResult.unitId()).isEqualTo(firstQuartoUnit);
        String quartoRecovered = quartoResult.linkOptional().orElseThrow();
        BriefingPageService.BriefingAccess quartoAccess = briefingPageService.access(
                quartoRecovered.substring(quartoRecovered.lastIndexOf('/') + 1));
        assertThat(quartoAccess.found()).isTrue();
        assertThat(quartoAccess.released()).isTrue();
        assertThat(quartoAccess.contractingUnitId()).isEqualTo(firstQuartoUnit);
        assertThat(quartoAccess.environmentLabel()).isEqualTo("quarto");
        assertThat(briefingPageService.access(
                firstBriefingUrl.substring(firstBriefingUrl.lastIndexOf('/') + 1)).released())
                .isTrue();
        assertThat(briefingPageService.access(
                secondBriefingUrl.substring(secondBriefingUrl.lastIndexOf('/') + 1)).released())
                .isTrue();

        var salaResult = reissue.reissueRequestedLink(CONTACT,
                "Quero o link do briefing da sala.", reissueAt);
        assertThat(salaResult.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.REISSUED);
        assertThat(salaResult.environmentLabel()).isEqualTo("sala");
        assertThat(salaResult.unitId()).isEqualTo(firstSalaUnit);
        String salaRecovered = salaResult.linkOptional().orElseThrow();
        BriefingPageService.BriefingAccess salaAccess = briefingPageService.access(
                salaRecovered.substring(salaRecovered.lastIndexOf('/') + 1));
        assertThat(salaAccess.found()).isTrue();
        assertThat(salaAccess.released()).isTrue();
        assertThat(salaAccess.contractingUnitId()).isEqualTo(firstSalaUnit);
        assertThat(salaAccess.environmentLabel()).isEqualTo("sala");

        var pendingResult = reissue.reissueRequestedLink(CONTACT,
                "Pode reenviar o link do briefing da varanda?", reissueAt);
        assertThat(pendingResult.outcome())
                .isEqualTo(BriefingLinkDeliveryService.ReissueResult.Outcome.PAYMENT_PENDING);
        assertThat(pendingResult.linkOptional()).isEmpty();
        assertThat(pendingResult.environmentLabel()).isEqualTo("varanda");
        assertThat(unitCharges.findById(secondChargeId).orElseThrow().briefingTokenHash())
                .isEqualTo(pendingHashBefore);
        assertThat(jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstSalaUnit).orElseThrow().briefingTokenHash())
                .isEqualTo(salaHashBefore);
        assertThat(jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstQuartoUnit).orElseThrow().briefingTokenHash())
                .isEqualTo(quartoHashBefore);
        assertThat(fakeAsaas.requests).hasSize(2);

        MemoryTurns turns = new MemoryTurns();
        FakeHermesSessions sessions = new FakeHermesSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks(), clock),
                conversationGateway, facts, transcript, turns, policy,
                new ReceptionTurnCoordinator(), clock);
        orchestrator.setBriefingLinkDeliveryService(reissue);
        Instant turnAt = clock.instant().plusSeconds(1);
        var ambiguousTurn = orchestrator.process(new InboundConversationEvent(
                "briefing-ambiguo-103", CONTACT, ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing?", turnAt));
        assertThat(ambiguousTurn.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(ambiguousTurn.output()).isNotNull();
        assertThat(ambiguousTurn.output().message())
                .contains("mais de uma ficha do ambiente (briefing)", "sala", "quarto", "varanda",
                        "Qual delas")
                .doesNotContain("https://");
        assertThat(sessions.chatCalls).isZero();
        List<ReceptionMessage> ambiguousOutbound = transcript.findByConversationId(CONVERSATION)
                .stream().filter(message -> message.direction() == ReceptionMessageDirection.OUTBOUND)
                .toList();
        assertThat(ambiguousOutbound.getLast().text()).doesNotContain("https://");

        var pendingTurn = orchestrator.process(new InboundConversationEvent(
                "briefing-varanda-pendente-103", CONTACT, ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing da varanda?", turnAt.plusSeconds(1)));
        assertThat(pendingTurn.output().message())
                .contains("varanda", "ainda não foi liberada", "pagamento")
                .doesNotContain("https://");
        assertThat(sessions.chatCalls).isZero();

        var quartoTurn = orchestrator.process(new InboundConversationEvent(
                "briefing-quarto-103", CONTACT, ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing do quarto?", turnAt.plusSeconds(2)));
        assertThat(quartoTurn.output().message())
                .contains("ficha do ambiente (briefing) — quarto", "http://localhost:8080/briefing/");
        assertThat(sessions.chatCalls).isZero();
        List<ReceptionMessage> quartoOutbound = transcript.findByConversationId(CONVERSATION)
                .stream().filter(message -> message.direction() == ReceptionMessageDirection.OUTBOUND)
                .toList();
        assertThat(quartoOutbound.getLast().text())
                .contains("Reenviei o link")
                .doesNotContain("https://");

        var unknownTurn = orchestrator.process(new InboundConversationEvent(
                "briefing-cozinha-103", CONTACT, ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing da cozinha?", turnAt.plusSeconds(3)));
        assertThat(unknownTurn.output().message())
                .contains("Não encontrei", "sala", "quarto", "link da ficha do ambiente")
                .doesNotContain("https://", "unit_", "charge-");
        assertThat(sessions.chatCalls).isZero();

        assertThat(webhook.process(pixPaid("evt-second-paid", secondProviderId, secondChargeId,
                new BigDecimal("400.00")), "hash-second").name()).isEqualTo("RELEASED");
        Map<String, Object> secondPaid = getOpenOrder();
        assertThat(secondPaid).containsEntry("status", "PAID")
                .containsEntry("nextAction", "OFFER_NEW_CONTRACT")
                .doesNotContainKey("nextAcceptanceItemNumber");
        assertThat(orderGateway.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        assertThat(jointCharges.findById(firstChargeId).orElseThrow().released()).isTrue();
        assertThat(unitCharges.findById(secondChargeId).orElseThrow().released()).isTrue();
        assertThat(fakeAsaas.requests).hasSize(2);
        assertThat(fakeAsaas.canceledProviderIds).isEmpty();

        String secondHashAfterRelease = unitCharges.findById(secondChargeId).orElseThrow()
                .briefingTokenHash();
        String salaHashAfterSecondRelease = jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstSalaUnit).orElseThrow().briefingTokenHash();
        String quartoHashAfterSecondRelease = jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstQuartoUnit).orElseThrow().briefingTokenHash();
        Instant afterPaymentAt = clock.instant().plusSeconds(5);
        var currentReleasedTurn = orchestrator.process(new InboundConversationEvent(
                "briefing-atual-outra-103", CONTACT, ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing?", afterPaymentAt));
        assertThat(currentReleasedTurn.output().message())
                .contains("mais de uma ficha do ambiente (briefing)", "sala", "quarto", "varanda",
                        "Qual delas")
                .doesNotContain("https://");
        assertThat(sessions.chatCalls).isZero();
        assertThat(unitCharges.findById(secondChargeId).orElseThrow().briefingTokenHash())
                .isEqualTo(secondHashAfterRelease);
        assertThat(jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstSalaUnit).orElseThrow().briefingTokenHash())
                .isEqualTo(salaHashAfterSecondRelease);
        assertThat(jointCharges.findById(firstChargeId).orElseThrow()
                .itemByContractingUnitId(firstQuartoUnit).orElseThrow().briefingTokenHash())
                .isEqualTo(quartoHashAfterSecondRelease);
    }

    @Test
    void twoReleasedSalasWithDifferentServicesAreDisambiguatedByServiceThroughOrchestrator() {
        addItem("msg-sala-interiores", "Quero Decor Interiores para a sala.",
                "Decor Interiores", "sala");
        addItem("msg-sala-pintura", "Quero Decor Pintura para a sala.",
                "Decor Pintura", "sala");
        prepareAndAcceptFirstItem("terms-sala-interiores",
                TestTermsDocuments.fixtureResource("DECOR_INTERIORES"), 1);
        prepareAndAcceptFirstItem("terms-sala-pintura",
                TestTermsDocuments.fixtureResource("DECOR_PINTURA"), 2);
        submitFiscalData();
        Map<String, Object> prepared = prepareOrderPayment();
        assertThat(prepared.get("mode")).isEqualTo("JOINT");
        String chargeId = prepared.get("chargeId").toString();
        String providerId = prepared.get("providerChargeId").toString();
        ContractingOrder order = orderGateway.findByConversationId(CONVERSATION).orElseThrow();
        String interioresUnit = order.items().stream()
                .filter(item -> item.serviceType().equals("DECOR_INTERIORES"))
                .findFirst().orElseThrow().contractingUnitId();
        String pinturaUnit = order.items().stream()
                .filter(item -> item.serviceType().equals("DECOR_PINTURA"))
                .findFirst().orElseThrow().contractingUnitId();
        assertThat(webhook.process(pixPaid("evt-salas-paid", providerId, chargeId,
                new BigDecimal("650.00")), "hash-salas").name()).isEqualTo("RELEASED");
        String interioresHash = jointCharges.findById(chargeId).orElseThrow()
                .itemByContractingUnitId(interioresUnit).orElseThrow().briefingTokenHash();
        String pinturaHash = jointCharges.findById(chargeId).orElseThrow()
                .itemByContractingUnitId(pinturaUnit).orElseThrow().briefingTokenHash();

        BriefingLinkDeliveryService reissue = new BriefingLinkDeliveryService(
                conversationGateway, unitCharges, jointCharges, properties);
        reissue.setBriefingRetentionGateway(retentionGateway);
        reissue.setBriefingLocatorVault(locatorVault);
        reissue.setContractingOrders(orderGateway);
        MemoryTurns turns = new MemoryTurns();
        FakeHermesSessions sessions = new FakeHermesSessions();
        ReceptionOrchestrator orchestrator = new ReceptionOrchestrator(
                new HermesSessionService(sessions, new MemoryLinks(), clock),
                conversationGateway, facts, transcript, turns, policy,
                new ReceptionTurnCoordinator(), clock);
        orchestrator.setBriefingLinkDeliveryService(reissue);
        Instant turnAt = clock.instant().plusSeconds(5);

        var ambiguous = orchestrator.process(new InboundConversationEvent(
                "briefing-salas-ambiguo-103", CONTACT, ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing da sala?", turnAt));
        assertThat(ambiguous.output().message())
                .contains("sala (Decor Interiores)", "sala (Decor Pintura)",
                        "serviço", "link da ficha do ambiente")
                .doesNotContain("https://", "unit_", "charge-");
        assertThat(sessions.chatCalls).isZero();
        assertThat(jointCharges.findById(chargeId).orElseThrow()
                .itemByContractingUnitId(interioresUnit).orElseThrow().briefingTokenHash())
                .isEqualTo(interioresHash);
        assertThat(jointCharges.findById(chargeId).orElseThrow()
                .itemByContractingUnitId(pinturaUnit).orElseThrow().briefingTokenHash())
                .isEqualTo(pinturaHash);

        var selected = orchestrator.process(new InboundConversationEvent(
                "briefing-salas-pintura-103", CONTACT, ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing da sala do Decor Pintura?",
                turnAt.plusSeconds(1)));
        assertThat(selected.output().message())
                .contains("ficha do ambiente (briefing) — sala", "http://localhost:8080/briefing/");
        assertThat(sessions.chatCalls).isZero();
        String selectedLine = selected.output().message().lines().findFirst().orElseThrow();
        String selectedUrl = selectedLine.substring(selectedLine.indexOf("http://"));
        BriefingPageService.BriefingAccess selectedAccess = briefingPageService.access(
                selectedUrl.substring(selectedUrl.lastIndexOf('/') + 1));
        assertThat(selectedAccess.found()).isTrue();
        assertThat(selectedAccess.released()).isTrue();
        assertThat(selectedAccess.contractingUnitId()).isEqualTo(pinturaUnit);
        assertThat(selectedAccess.environmentLabel()).isEqualTo("sala");

        var other = orchestrator.process(new InboundConversationEvent(
                "briefing-salas-interiores-103", CONTACT, ReceptionMessageType.TEXT,
                "Pode reenviar o link do briefing do Decor Interiores?",
                turnAt.plusSeconds(2)));
        assertThat(other.output().message())
                .contains("ficha do ambiente (briefing) — sala", "http://localhost:8080/briefing/");
        assertThat(sessions.chatCalls).isZero();
        String otherLine = other.output().message().lines().findFirst().orElseThrow();
        String otherUrl = otherLine.substring(otherLine.indexOf("http://"));
        BriefingPageService.BriefingAccess otherAccess = briefingPageService.access(
                otherUrl.substring(otherUrl.lastIndexOf('/') + 1));
        assertThat(otherAccess.found()).isTrue();
        assertThat(otherAccess.released()).isTrue();
        assertThat(otherAccess.contractingUnitId()).isEqualTo(interioresUnit);
        assertThat(otherAccess.environmentLabel()).isEqualTo("sala");
    }

    @Test
    void paidSimpleOrderPendingRecurringPurchaseQueriesPendingAndDoesNotDuplicateCharge() {
        addItem("msg-sala", "Quero Decor Interiores para a sala.", "Decor Interiores", "sala");
        prepareAndAcceptFirstItem("terms-sala", TestTermsDocuments.fixtureResource("DECOR_INTERIORES"));
        submitFiscalData();
        Map<String, Object> firstPrepared = prepareOrderPayment();
        String firstChargeId = firstPrepared.get("chargeId").toString();
        String firstProviderId = firstPrepared.get("providerChargeId").toString();
        assertThat(firstPrepared.get("mode")).isEqualTo("SINGLE_UNIT");
        ContractingOrder firstOrder = orderGateway.findByConversationId(CONVERSATION).orElseThrow();
        assertThat(webhook.process(pixPaid("evt-single-paid", firstProviderId, firstChargeId,
                new BigDecimal("400.00")), "hash-single").name()).isEqualTo("RELEASED");
        assertThat(getOpenOrder()).containsEntry("status", "PAID")
                .containsEntry("nextAction", "OFFER_NEW_CONTRACT");

        addItem("msg-quarto", "Quero Decor Pintura para o quarto.", "Decor Pintura", "quarto",
                "NEW_CONTRACT", "ITEM_ADDED");
        prepareAndAcceptFirstItem("terms-quarto", TestTermsDocuments.fixtureResource("DECOR_PINTURA"));
        submitFiscalData();
        Map<String, Object> secondPrepared = prepareOrderPayment();
        String secondProviderId = secondPrepared.get("providerChargeId").toString();
        String secondChargeId = secondPrepared.get("chargeId").toString();
        assertThat(new BigDecimal(secondPrepared.get("amount").toString()))
                .isEqualByComparingTo("250.00");
        assertThat(getOpenOrder()).containsEntry("status", "PAYMENT_PENDING")
                .containsEntry("nextAction", "CHECK_PAYMENT_STATUS");
        assertThat(prepareOrderPayment().get("providerChargeId")).isEqualTo(secondProviderId);
        assertThat(fakeAsaas.requests).hasSize(2);

        DomainToolInvocationUseCase.DomainRejectionException blocked = rejection(
                DomainToolName.ADD_ORDER_ITEM, "msg-outro",
                Map.of("serviceType", "Decor Reforma", "environment", "cozinha",
                        "orderIntent", "NEW_CONTRACT"), "Quero Decor Reforma para a cozinha.");
        assertThat(blocked.code()).isEqualTo("OPEN_ORDER_EXISTS");
        assertThat(blocked.customerMessage()).contains("pedido em aberto", "outro")
                .doesNotContainIgnoringCase("pague novamente");
        assertThat(orderGateway.findAllByConversationId(CONVERSATION)).hasSize(2);
        assertThat(fakeAsaas.requests).hasSize(2);

        assertThat(webhook.process(pixPaid("evt-single-paid", firstProviderId, firstChargeId,
                new BigDecimal("400.00")), "hash-single").name()).isEqualTo("ALREADY_RELEASED");
        assertThat(unitCharges.findById(firstChargeId).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.RELEASED);
        assertThat(unitCharges.findById(secondChargeId).orElseThrow().status())
                .isEqualTo(PaymentChargeStatus.AWAITING_PAYMENT);
        assertThat(orderGateway.findById(firstOrder.id()).orElseThrow()).isEqualTo(firstOrder);
        assertThat(orderGateway.findByContractingUnitId(firstOrder.items().getFirst().contractingUnitId())
                .orElseThrow().id()).isEqualTo(firstOrder.id());
    }

    @Test
    void pendingJointOrderRepeatedEventDoesNotReleaseOrDuplicateAndBlocksAnotherOpenOrder() {
        addItem("msg-sala", "Quero Decor Interiores para a sala.", "Decor Interiores", "sala");
        addItem("msg-quarto", "Quero Decor Pintura para o quarto.", "Decor Pintura", "quarto");
        prepareAndAcceptFirstItem("terms-sala", TestTermsDocuments.fixtureResource("DECOR_INTERIORES"), 1);
        prepareAndAcceptFirstItem("terms-quarto", TestTermsDocuments.fixtureResource("DECOR_PINTURA"), 2);
        submitFiscalData();
        Map<String, Object> prepared = prepareOrderPayment();
        String chargeId = prepared.get("chargeId").toString();
        String providerId = prepared.get("providerChargeId").toString();
        assertThat(getOpenOrder()).containsEntry("status", "PAYMENT_PENDING")
                .containsEntry("nextAction", "CHECK_PAYMENT_STATUS");
        DomainToolInvocationUseCase.DomainRejectionException blocked = rejection(
                DomainToolName.ADD_ORDER_ITEM, "msg-cozinha",
                Map.of("serviceType", "Decor Reforma", "environment", "cozinha",
                        "orderIntent", "NEW_CONTRACT"), "Quero Decor Reforma para a cozinha.");
        assertThat(blocked.code()).isEqualTo("OPEN_ORDER_EXISTS");
        assertThat(blocked.customerMessage()).contains("pedido em aberto", "outro")
                .doesNotContainIgnoringCase("pague novamente");
        assertThat(fakeAsaas.requests).hasSize(1);
        assertThat(jointCharges.findById(chargeId).orElseThrow().status().name())
                .isEqualTo("AWAITING_PAYMENT");
        assertThat(webhook.process(new AsaasWebhookEvent("evt-pending-only", "PAYMENT_CREATED",
                new AsaasWebhookEvent.Payment(providerId, "cus_test_sandbox",
                        new BigDecimal("650.00"), "PIX", "PENDING", chargeId, false)),
                "hash-pending").name()).isEqualTo("NOT_APPROVED");
        assertThat(getOpenOrder()).containsEntry("status", "PAYMENT_PENDING");
        assertThat(webhook.process(new AsaasWebhookEvent("evt-pending-only", "PAYMENT_RECEIVED",
                new AsaasWebhookEvent.Payment(providerId, "cus_test_sandbox",
                        new BigDecimal("650.00"), "PIX", "RECEIVED", chargeId, false)),
                "hash-received").name()).isEqualTo("RELEASED");
        assertThat(getOpenOrder()).containsEntry("status", "PAID");
        assertThat(fakeAsaas.requests).hasSize(1);
        assertThat(jointCharges.findById(chargeId).orElseThrow().released()).isTrue();

        assertThatThrownBy(() -> orders.addItem(CONTACT, new OpenOrderService.ItemRequest(
                "DECOR_PINTURA", "Decor Pintura", "quarto", "msg-repetida",
                OpenOrderService.contractingUnitId(CONVERSATION, "msg-repetida", "quarto")),
                "ADD_TO_OPEN_ORDER", clock.instant().plusSeconds(5)))
                .isInstanceOfSatisfying(OrderToolException.class, error -> {
                    assertThat(error.code()).isEqualTo("ORDER_ALREADY_PAID");
                    assertThat(error.customerMessage()).contains("já foi pago", "contratar outro ambiente")
                            .doesNotContainIgnoringCase("pague novamente");
                });
        assertThat(orderGateway.findAllByConversationId(CONVERSATION)).hasSize(1);
        assertThat(fakeAsaas.requests).hasSize(1);
    }

    private void addItem(String messageId, String text, String service, String environment) {
        addItem(messageId, text, service, environment, null, "ITEM_ADDED");
    }

    private void addItem(String messageId, String text, String service, String environment,
                         String intent, String expectedStatus) {
        advance();
        appendInbound(messageId, text);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("serviceType", service);
        args.put("environment", environment);
        if (intent != null) {
            args.put("orderIntent", intent);
        }
        Map<String, Object> result = execute(DomainToolName.ADD_ORDER_ITEM, messageId, args);
        assertThat(result).containsEntry("status", expectedStatus);
    }

    private void prepareAndAcceptFirstItem(String presentationId, String expectedTermsPrefix) {
        prepareAndAcceptFirstItem(presentationId, expectedTermsPrefix, 1);
    }

    private void prepareAndAcceptFirstItem(String presentationId, String expectedTermsPrefix,
                                           int expectedItemNumber) {
        advance();
        Map<String, Object> outcome = execute(DomainToolName.PREPARE_ORDER_PAYMENT,
                "pay-" + presentationId, Map.of("method", "PIX"));
        assertThat(outcome).containsEntry("status", "ACCEPTANCE_REQUIRED");
        assertThat((String) outcome.get("termsUrl")).startsWith(expectedTermsPrefix);
        assertThat(outcome.get("itemNumber")).isEqualTo(expectedItemNumber);
        advance();
        acceptCurrentTerms(presentationId);
    }

    private void acceptCurrentTerms(String presentationId) {
        acceptCurrentTerms(presentationId, TestTermsDocuments.FIXTURE_VERSION);
    }

    private void acceptCurrentTerms(String presentationId, String version) {
        ReceptionConversation conversation = conversationGateway.findByContactId(CONTACT).orElseThrow();
        assertThat(conversation.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        Instant presentedAt = clock.instant().minusSeconds(1);
        String resource = policy.termsUrl(conversation.selectedService());
        TermsConsentAudit presentation = new TermsConsentAudit(presentationId, conversation.id(),
                CONTACT, "turn-" + presentationId, conversation.contractingUnitId(),
                conversation.environmentLabel(), conversation.environmentSourceMessageId(),
                conversation.selectedService(), resource, version, "invoke-" + presentationId,
                "outbound-" + presentationId, presentedAt, null, null, null, null, presentedAt,
                TermsConsentStatus.PRESENTED, conversation.version(), null);
        auditGateway.savePresentationIfAbsent(presentation);
        ReceptionConversation activated = conversation.activateTermsConsent(presentationId, presentedAt);
        activated = conversationGateway.saveExpected(activated, conversation.version());
        auditGateway.acceptIfPresented(presentationId, "event-" + presentationId,
                "message-" + presentationId, "Aceito os termos", activated.version(), clock.instant());
        ReceptionConversation accepted = policy.acceptTerms(activated, "Aceito", clock.instant());
        conversationGateway.saveExpected(accepted, activated.version());
    }

    private void submitFiscalData() {
        advance();
        orders.get(CONTACT);
        fiscalData.submit(CONTACT, new FiscalDataInput(FiscalPersonType.INDIVIDUAL,
                "Pessoa Fictícia", "52998224725", "ficticia@example.com", "01310000",
                "Rua Fictícia", "100", null, "Centro", "São Paulo", "SP", "Brasil"));
    }

    private Map<String, Object> prepareOrderPayment() {
        advance();
        return execute(DomainToolName.PREPARE_ORDER_PAYMENT, "pay-turn", Map.of("method", "PIX"));
    }

    private Map<String, Object> getOpenOrder() {
        advance();
        return execute(DomainToolName.GET_OPEN_ORDER, "consult-turn", Map.of());
    }

    private void advance() {
        clock.set(clock.instant().plusSeconds(5));
    }

    private Map<String, Object> execute(DomainToolName tool, String sourceMessageId,
                                        Map<String, Object> args) {
        Instant now = clock.instant();
        ToolExecutionContext context = new ToolExecutionContext(new ActiveTurnLease(
                "session-ficticia", "turn-" + sourceMessageId, CONTACT, sourceMessageId,
                ActiveTurnLeaseStatus.RUNNING, now, now.plusSeconds(120), null, 0,
                "claim-" + sourceMessageId, List.of(sourceMessageId)), now);
        return tools.execute(tool, CONTACT, args, context);
    }

    private DomainToolInvocationUseCase.DomainRejectionException rejection(
            DomainToolName tool, String sourceMessageId, Map<String, Object> args, String text) {
        appendInbound(sourceMessageId, text);
        try {
            execute(tool, sourceMessageId, args);
            throw new AssertionError("expected domain rejection");
        } catch (DomainToolInvocationUseCase.DomainRejectionException rejection) {
            return rejection;
        }
    }

    private void appendInbound(String messageId, String text) {
        ReceptionMessage message = new ReceptionMessage(messageId, messageId, "correlation-ficticia",
                CONVERSATION, CONTACT, ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, text, null,
                messageId, clock.instant());
        transcript.appendIfAbsent(message);
    }

    private TermsConsentStatus countAudit(String presentationId) {
        return auditGateway.findByPresentationId(presentationId).orElseThrow().status();
    }

    private AsaasWebhookEvent pixPaid(String eventId, String providerId, String reference,
                                      BigDecimal amount) {
        return new AsaasWebhookEvent(eventId, "PAYMENT_RECEIVED",
                new AsaasWebhookEvent.Payment(providerId, "cus_test_sandbox", amount, "PIX",
                        "RECEIVED", reference, false));
    }

    @SuppressWarnings("unchecked")
    private String briefingUrl(Map<String, Object> prepared, int index) {
        List<Map<String, Object>> items = (List<Map<String, Object>>) prepared.get("items");
        return items.get(index).get("briefingUrl").toString();
    }

    static final class MemoryTurns implements ReceptionTurnGateway {
        private final Map<String, ReceptionTurn> values = new LinkedHashMap<>();

        @Override
        public ReceptionTurn save(ReceptionTurn turn) {
            values.put(turn.id(), turn);
            return turn;
        }

        @Override
        public Optional<ReceptionTurn> findById(String turnId) {
            return Optional.ofNullable(values.get(turnId));
        }

        @Override
        public Optional<ReceptionTurn> findByInboundMessageId(String messageId) {
            return values.values().stream()
                    .filter(turn -> turn.inboundMessageIds().contains(messageId))
                    .findFirst();
        }
    }

    static final class FakeHermesSessions implements HermesSessionsGateway {
        int chatCalls;

        @Override
        public String createSession(String contactId) {
            return "session-briefing-103";
        }

        @Override
        public HermesChatResult chat(String sessionId, HermesChatRequest request) {
            chatCalls++;
            throw new AssertionError("briefing reissue must not call the model");
        }

        @Override
        public List<HermesHistoryMessage> history(String sessionId) {
            return List.of();
        }
    }

    static final class MemoryLinks implements AgentSessionLinkGateway {
        private AgentSessionLink value;

        @Override
        public Optional<AgentSessionLink> findActiveByContactId(String contactId) {
            return Optional.ofNullable(value);
        }

        @Override
        public Optional<AgentSessionLink> findBySessionId(String sessionId) {
            return Optional.ofNullable(value);
        }

        @Override
        public AgentSessionLink createIfAbsent(AgentSessionLink link) {
            if (value == null) {
                value = link;
            }
            return value;
        }

        @Override
        public AgentSessionLink touchActive(String contactId, String expectedSessionId, Instant lastUsedAt) {
            value = value.touch(lastUsedAt);
            return value;
        }

        @Override
        public AgentSessionLink replaceActive(String contactId, String expectedSessionId,
                                              AgentSessionLink replacement,
                                              br.com.urbana.connect.domain.reception.model.SessionLinkStatus previousStatus) {
            value = replacement;
            return value;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(NOW);
        }

        @Bean
        @Primary
        FakeAsaas fakeAsaas() {
            return new FakeAsaas();
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    static final class FakeAsaas implements AsaasPaymentGateway {
        private final List<PixChargeRequest> requests = new ArrayList<>();
        private final List<String> canceledProviderIds = new ArrayList<>();
        private final List<AsaasCustomerRequest> customerRequests = new ArrayList<>();
        private final List<String> phoneUpdates = new ArrayList<>();
        private boolean ambiguous;
        private int sequence;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public AsaasCustomer ensureCustomer(AsaasCustomerRequest request) {
            if (ambiguous) {
                throw new FiscalReviewRequiredException("duplicate");
            }
            customerRequests.add(request);
            return new AsaasCustomer("cus_fiscal_1", request.name(), request.taxId());
        }

        @Override
        public AsaasCustomer reconcileBoundCustomer(String customerId, AsaasCustomerRequest request) {
            throw new AssertionError("auto-bound lookup must not repeat after finance review");
        }

        @Override
        public void reconcileCustomerPhone(String customerId, String phone) {
            if (phone != null) {
                phoneUpdates.add(customerId + ":" + phone);
            }
        }

        @Override
        public boolean supportsCancellation() {
            return true;
        }

        @Override
        public AsaasPixCharge createPixCharge(PixChargeRequest request) {
            requests.add(request);
            sequence++;
            String providerId = "pay_rec_" + sequence;
            return new AsaasPixCharge(providerId, "PENDING",
                    "https://sandbox.asaas.com/i/" + providerId, "000201010212PIX-COPY-PASTE",
                    "encoded-image", Instant.parse("2026-12-30T23:59:59Z"));
        }

        @Override
        public void cancelCharge(String providerChargeId) {
            if (!canceledProviderIds.contains(providerChargeId)) {
                canceledProviderIds.add(providerChargeId);
            }
        }

        void reset() {
            requests.clear();
            canceledProviderIds.clear();
            customerRequests.clear();
            phoneUpdates.clear();
            ambiguous = false;
            sequence = 0;
        }
    }

    static final class MemoryTranscript implements ReceptionTranscriptGateway {
        private final Map<String, ReceptionMessage> messages = new LinkedHashMap<>();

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

    static final class MemoryFacts implements CustomerFactGateway {
        private final List<CustomerFact> values = new ArrayList<>();

        @Override
        public List<CustomerFact> findCurrentByContactId(String contactId, Instant at) {
            return values.stream().filter(fact -> fact.contactId().equals(contactId)
                    && fact.supersededBy() == null).toList();
        }

        @Override
        public List<CustomerFact> findByContactId(String contactId) {
            return values.stream().filter(fact -> fact.contactId().equals(contactId)).toList();
        }

        @Override
        public CustomerFact save(CustomerFact fact) {
            values.add(fact);
            return fact;
        }
    }

    static final class MemoryNoticePreferences implements NoticePreferenceGateway {
        private final Map<String, NoticePreference> values = new LinkedHashMap<>();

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

    static final class MemoryLocatorVault implements BriefingLocatorVault {
        private final Map<String, String> values = new LinkedHashMap<>();

        @Override
        public void record(String chargeId, String contractingUnitId, String briefingUrl, Instant now) {
            values.put(chargeId + ":" + contractingUnitId, briefingUrl);
        }

        @Override
        public Optional<String> resolve(String chargeId, String contractingUnitId) {
            return Optional.ofNullable(values.get(chargeId + ":" + contractingUnitId));
        }
    }
}
