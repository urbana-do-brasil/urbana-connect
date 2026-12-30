package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.application.reception.TestTermsDocuments;
import br.com.urbana.connect.application.reception.TermsDocumentPolicy;
import br.com.urbana.connect.application.briefing.BriefingDraftService;
import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.application.scheduling.SchedulingHandoffService;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.funds.model.AiFundsState;
import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryMode;
import br.com.urbana.connect.domain.notice.model.NoticeKind;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.model.NoticeStatus;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.FiscalAddress;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import br.com.urbana.connect.domain.scheduling.port.out.UnitSchedulingHandoffGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataReceptionMessageRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T09 public application seam with Mongo isolated, a fake Asaas provider and a
 * recording notice transport. No Meta, Google, SMTP or paid provider is called.
 */
@SpringBootTest(properties = {
        "management.health.mail.enabled=false",
        "urbana.notices.enabled=true",
        "urbana.notices.dispatch-enabled=true",
        "urbana.notices.locator-key=" + OperationalNoticeIntegrationTest.LOCATOR_KEY,
        "urbana.notices.customer-service-window=24h",
        "urbana.notices.reconcile-interval-ms=3600000",
        "urbana.notices.initial-delay-ms=3600000",
        "urbana.payments.asaas.enabled=true",
        "urbana.payments.asaas.transport=fake",
        "urbana.payments.asaas.customer-id=cus_test_sandbox",
        "urbana.payments.asaas.api-key=test-api-key-not-used",
        "urbana.payments.asaas.webhook-token=test-webhook-token-0123456789abcdef",
        "urbana.payments.briefing-base-url=https://briefing.urbana.test",
        "urbana.payments.poc-api.enabled=true",
        "urbana.payments.poc-api.token=test-poc-token",
        "whatsapp.webhook.verify-token=test-subscribe-verify-token",
        "whatsapp.webhook.app-secret=test-meta-app-secret-0123456789abcdef",
        "urbana.briefing.challenge-ttl=10m",
        "urbana.briefing.session-ttl=7d",
        "urbana.briefing.max-attempts=3",
        "urbana.briefing.default-architect-id=arch-demo",
        "urbana.briefing.architect.mode=local-simulated",
        "urbana.briefing.architect.principals[0].id=arch-demo",
        "urbana.briefing.architect.principals[0].token=arch-demo-token",
        "urbana.briefing.review-base-url=https://painel.urbana.test",
        "urbana.scheduling.enabled=true",
        "urbana.scheduling.booking-url=" + OperationalNoticeIntegrationTest.BOOKING_URL,
        "urbana.scheduling.dispatch-enabled=true",
        "urbana.scheduling.scheduler-enabled=false",
        "operator.panel.api-token=operator-secret"
})
@AutoConfigureMockMvc
@Testcontainers
class OperationalNoticeIntegrationTest {
    static final String BOOKING_URL = "https://calendar.app.google/fixture-unit-booking";
    static final String LOCATOR_KEY = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";
    private static final Instant START = Instant.parse("2026-11-20T12:00:00Z");
    private static final String CONTACT_A = "poc:ana";
    private static final String CONTACT_B = "poc:bia";
    private static final String ARCHITECT = "arch-demo";
    private static final String TERMS_URL = "https://fixtures.urbana.local/terms/decor-interiores";
    private static final String POC_TOKEN = "test-poc-token";
    private static final String WEBHOOK_TOKEN = "test-webhook-token-0123456789abcdef";
    private static final RecordingTransport TRANSPORT = new RecordingTransport();
    private static final MutableFundsState FUNDS = new MutableFundsState();

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp78"));
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private MongoTemplate mongoTemplate;
    @Autowired
    private ReceptionConversationGateway conversations;
    @Autowired
    private ReceptionTranscriptGateway transcript;
    @Autowired
    private TermsConsentAuditGateway audits;
    @Autowired
    private FiscalProfileGateway fiscalProfiles;
    @Autowired
    private ChannelAddressGateway addresses;
    @Autowired
    private BriefingDraftGateway drafts;
    @Autowired
    private BriefingDraftService briefingDrafts;
    @Autowired
    private PaymentChargeGateway charges;
    @Autowired
    private UnitSchedulingHandoffGateway handoffs;
    @Autowired
    private SchedulingHandoffService scheduling;
    @Autowired
    private NoticePreferenceService preferences;
    @Autowired
    private OperationalNoticeService notices;
    @Autowired
    private BriefingLocatorVault locators;
    @Autowired
    private MutableClock clock;
    @Autowired
    private FakeAsaasPaymentGateway asaas;

    @BeforeEach
    void resetState() {
        for (String collection : new String[]{"payment_charges", "payment_events",
                "payment_fiscal_profiles", "briefing_release_notices", "terms_consent_audits",
                "reception_conversations",
                "reception_messages", "reception_channel_addresses", "briefing_drafts",
                "briefing_attachments", "unit_scheduling_handoffs", "operational_notices",
                "notice_preferences", "briefing_locators"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        clock.set(START);
        FUNDS.exhausted = false;
        TRANSPORT.clear();
        asaas.reset();
    }

    @Test
    void paidNoticeSendsTheCorrectEncryptedBriefingLocator() throws Exception {
        String unit = acceptedConversation("terms-paid", "unit-paid", "Sala");
        grant(unit);
        inbound("conversation-terms-paid", CONTACT_A, START.minus(Duration.ofMinutes(1)));

        JsonNode chargeResult = createCharge();
        String briefingUrl = chargeResult.get("briefingUrl").asText();
        assertThat(briefingUrl).startsWith("https://briefing.urbana.test/briefing/");
        String locatorDocument = mongoTemplate.findAll(org.bson.Document.class, "briefing_locators")
                .getFirst().toJson();
        assertThat(locatorDocument).doesNotContain(briefingUrl, URI.create(briefingUrl).getPath());

        release(chargeResult);
        assertThat(notices.dispatchPending()).isEqualTo(1);

        assertThat(TRANSPORT.sent).singleElement().satisfies(outbound -> {
            assertThat(outbound.kind()).isEqualTo(NoticeKind.PAYMENT_APPROVED);
            assertThat(outbound.deliveryMode()).isEqualTo(NoticeDeliveryMode.FREE_TEXT);
            assertThat(outbound.body()).contains(briefingUrl, "Decor Interiores", "Sala");
            assertThat(outbound.body()).doesNotContain("medida", "foto", "anexo", "notas");
        });
    }

    @Test
    void correctionNoticeReusesTheSameUnitLocatorWithoutBriefingContent() throws Exception {
        String unit = acceptedConversation("terms-correction", "unit-correction", "Quarto");
        grant(unit);
        inbound("conversation-terms-correction", CONTACT_A, START.minus(Duration.ofMinutes(1)));
        JsonNode chargeResult = createCharge();
        String briefingUrl = chargeResult.get("briefingUrl").asText();

        String briefingId = awaitingReview("correction", chargeResult.get("chargeId").asText(),
                unit, "conversation-terms-correction", CONTACT_A, "Quarto",
                "segredo do cliente: porta azul");
        briefingDrafts.review(new BriefingArchitectPrincipal(ARCHITECT, "Arquiteta"), briefingId,
                "CHANGES_REQUESTED", List.of("Confirme a largura."), List.of("MEASUREMENTS"));

        assertThat(notices.dispatchPending()).isEqualTo(1);
        assertThat(TRANSPORT.sent).singleElement().satisfies(outbound -> {
            assertThat(outbound.kind()).isEqualTo(NoticeKind.CORRECTION_REQUESTED);
            assertThat(outbound.body()).contains(briefingUrl, "Decor Interiores", "Quarto")
                    .doesNotContain("segredo do cliente", "3.5", "4.2", "porta azul");
        });
    }

    @Test
    void approvedNoticeUsesTheUnitCalendarLinkAndRecoversWithoutResending() throws Exception {
        String unit = acceptedConversation("terms-approved", "unit-approved", "Sala");
        grant(unit);
        inbound("conversation-terms-approved", CONTACT_A, START.minus(Duration.ofMinutes(1)));
        String briefingId = awaitingReview("approved", "charge-approved", unit,
                "conversation-terms-approved", CONTACT_A, "Sala", "notas privadas");

        briefingDrafts.review(new BriefingArchitectPrincipal(ARCHITECT, "Arquiteta"), briefingId,
                "APPROVED", List.of(), List.of());
        assertThat(scheduling.reconcileApproved()).isEqualTo(1);

        UnitSchedulingHandoff queued = handoffs.findByBriefingRevision(briefingId, 1).orElseThrow();
        OperationalNotice notice = notices.find("notice:approved:" + queued.id()).orElseThrow();
        assertThat(notice.status()).isEqualTo(NoticeStatus.SENT);
        assertThat(queued.isHandoffReady()).isTrue();

        // Simulate the crash after provider acceptance but before the handoff
        // CAS by putting the duplicate handoff back into QUEUED. The notice is
        // already SENT, so recovery must promote without a second provider call.
        mongoTemplate.updateFirst(
                org.springframework.data.mongodb.core.query.Query.query(
                        org.springframework.data.mongodb.core.query.Criteria.where("_id")
                                .is(queued.id())),
                new org.springframework.data.mongodb.core.query.Update()
                        .set("status", UnitSchedulingHandoff.QUEUED)
                        .set("sentAt", null)
                        .set("handoffReadyAt", null)
                        .set("deliveryBlockedReason", null)
                        .inc("version", 1),
                "unit_scheduling_handoffs");

        assertThat(scheduling.dispatchPending()).isEqualTo(1);
        UnitSchedulingHandoff ready = handoffs.findById(queued.id()).orElseThrow();
        assertThat(ready.isHandoffReady()).isTrue();
        assertThat(ready.sentAt()).isNotNull();
        assertThat(TRANSPORT.sent).singleElement().satisfies(outbound -> {
            assertThat(outbound.kind()).isEqualTo(NoticeKind.BRIEFING_APPROVED);
            assertThat(outbound.body()).contains(BOOKING_URL)
                    .doesNotContain("briefing/", "notas privadas");
        });
    }

    @Test
    void humanTakeoverBeforeDispatchLeavesTheHandoffQueuedAndSendsNothing() throws Exception {
        String unit = acceptedConversation("terms-human-notice", "unit-human-notice", "Sala");
        grant(unit);
        inbound("conversation-terms-human-notice", CONTACT_A, START.minus(Duration.ofMinutes(1)));
        String briefingId = awaitingReview("human-notice", "charge-human-notice", unit,
                "conversation-terms-human-notice", CONTACT_A, "Sala", "notas privadas");
        briefingDrafts.review(new BriefingArchitectPrincipal(ARCHITECT, "Arquiteta"), briefingId,
                "APPROVED", List.of(), List.of());
        ReceptionConversation current = conversations.findByContactId(CONTACT_A).orElseThrow();
        conversations.save(current.requestHumanHandoff("cliente pediu a arquiteta",
                START.minus(Duration.ofSeconds(10))));
        scheduling.reconcileApproved();
        scheduling.dispatchPending();

        UnitSchedulingHandoff handoff = handoffs.findByBriefingRevision(briefingId, 1).orElseThrow();
        assertThat(handoff.isQueued()).isTrue();
        assertThat(handoff.deliveryBlockedReason()).isEqualTo("HUMAN_PAUSE");
        assertThat(handoff.sentAt()).isNull();
        assertThat(TRANSPORT.sent).isEmpty();
    }

    @Test
    void withdrawingNoticesDoesNotBlockThePurchaseOrRelease() throws Exception {
        String unit = acceptedConversation("terms-withdraw", "unit-withdraw", "Sala");
        preferences.offer(CONTACT_A, unit, "conversation-terms-withdraw", "terms-withdraw",
                "outbound-terms-withdraw", START);
        preferences.recordChoice(CONTACT_A, unit, NoticePreferenceStatus.WITHDRAWN,
                "message-no", "event-no", "AVISOS NÃO", START.plusSeconds(1));
        inbound("conversation-terms-withdraw", CONTACT_A, START.minus(Duration.ofMinutes(1)));

        JsonNode chargeResult = createCharge();
        release(chargeResult);

        assertThat(notices.dispatchPending()).isZero();
        assertThat(TRANSPORT.sent).isEmpty();
        assertThat(charges.findById(chargeResult.get("chargeId").asText()).orElseThrow().released())
                .isTrue();
    }

    @Test
    void twoUnitsNeverReceiveEachOthersLocator() {
        for (String[] unit : new String[][]{{CONTACT_A, "unit-a", "Sala"},
                {CONTACT_B, "unit-b", "Quarto"}}) {
            conversation(unit[0], "conversation-" + unit[1], unit[1], unit[2],
                    START.minus(Duration.ofMinutes(1)));
            grant(unit[1]);
            String chargeId = "charge-" + unit[1];
            charges.create(PaymentCharge.pendingCreation(chargeId, "conversation-" + unit[1],
                    unit[0], unit[1], "DECOR_INTERIORES", "terms-" + unit[1], TERMS_URL,
                    new BigDecimal("400.00"), "hash-" + unit[1], "idem-" + unit[1], START));
            locators.record(chargeId, unit[1],
                    "https://briefing.urbana.test/briefing/token-" + unit[1], START);
            notices.paymentApproved(charges.findById(chargeId).orElseThrow());
        }

        assertThat(notices.dispatchPending()).isEqualTo(2);
        assertThat(TRANSPORT.sent).hasSize(2);
        OutboundNotice first = TRANSPORT.sent.get(0);
        OutboundNotice second = TRANSPORT.sent.get(1);
        assertThat(first.body()).contains("token-unit-a").doesNotContain("token-unit-b");
        assertThat(second.body()).contains("token-unit-b").doesNotContain("token-unit-a");
    }

    private String acceptedConversation(String presentationId, String unitId, String environment)
            throws Exception {
        conversation(CONTACT_A, "conversation-" + presentationId, unitId, environment,
                START.minus(Duration.ofMinutes(1)));
        ReceptionConversation conversation = conversations.findByContactId(CONTACT_A).orElseThrow();
        conversation = conversations.save(conversation.presentTerms(START.plusSeconds(1)));
        conversation = conversations.save(conversation.activateTermsConsent(presentationId,
                START.plusSeconds(1)));
        TermsConsentAudit presented = new TermsConsentAudit(presentationId, conversation.id(),
                CONTACT_A, "turn-" + presentationId, unitId, environment,
                "environment-" + presentationId, conversation.selectedService(), TERMS_URL, "v1",
                "invoke-" + presentationId, "outbound-" + presentationId, START.plusSeconds(1),
                null, null, null, null, START.plusSeconds(1), TermsConsentStatus.PRESENTED,
                conversation.version(), null);
        audits.savePresentationIfAbsent(presented);
        audits.acceptIfPresented(presentationId, "acceptance-event-" + presentationId,
                "acceptance-message-" + presentationId, "Aceito os termos",
                conversation.version(), START.plusSeconds(2));
        ReceptionConversation current = conversations.save(conversation.acceptTerms(START.plusSeconds(2)));
        fiscalProfiles.save(FiscalProfile.create("fiscal-" + presentationId, current.id(), CONTACT_A,
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                new FiscalAddress("01310-000", "Av. Paulista", "150", null, "Bela Vista",
                        "São Paulo", "SP", "Brasil"), START));
        return unitId;
    }

    private void conversation(String contactId, String conversationId, String unitId,
                              String environment, Instant lastInbound) {
        ReceptionConversation conversation = conversations.save(
                ReceptionConversation.start(conversationId, contactId,
                        START.minus(Duration.ofHours(2))));
        conversation = conversations.save(conversation.bindContractingUnit(unitId, environment,
                "environment-" + unitId, START.minus(Duration.ofHours(1))));
        conversations.save(conversation.selectService("DECOR_INTERIORES",
                START.minus(Duration.ofMinutes(50))));
        addresses.remember(contactId, contactId.equals(CONTACT_A)
                ? "5511999999999" : "5511888888888");
        inbound(conversationId, contactId, lastInbound);
    }

    private void inbound(String conversationId, String contactId, Instant at) {
        String id = UUID.randomUUID().toString();
        transcript.appendIfAbsent(new ReceptionMessage(id, "event-" + id, "correlation-" + id,
                conversationId, contactId, ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "olá", null, null, at));
    }

    private void grant(String unitId) {
        for (String contact : List.of(CONTACT_A, CONTACT_B)) {
            Optional<ReceptionConversation> found = conversations.findByContactId(contact)
                    .filter(conversation -> unitId.equals(conversation.contractingUnitId()));
            if (found.isPresent()) {
                ReceptionConversation conversation = found.orElseThrow();
                preferences.offer(contact, unitId, conversation.id(), "terms-" + unitId,
                        "outbound-terms-" + unitId, START);
                preferences.recordChoice(contact, unitId, NoticePreferenceStatus.GRANTED,
                        "message-yes-" + unitId, "event-yes-" + unitId, "AVISOS SIM", START);
                return;
            }
        }
    }

    private String awaitingReview(String suffix, String chargeId, String unitId,
                                  String conversationId, String contactId, String environment,
                                  String notes) {
        BriefingDraft draft = new BriefingDraft("briefing-" + suffix, chargeId, unitId,
                conversationId, contactId, "DECOR_INTERIORES", ARCHITECT, environment,
                new BigDecimal("3.5"), new BigDecimal("4.2"), null, notes,
                BriefingDraft.AWAITING_REVIEW, START.minus(Duration.ofMinutes(20)), null, null,
                List.of(), List.of(), 1, START.minus(Duration.ofHours(1)),
                START.minus(Duration.ofMinutes(20)), 1);
        return drafts.create(draft).id();
    }

    private JsonNode createCharge() throws Exception {
        String body = mvc.perform(post("/api/poc/payments/pix-charges/ana")
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().is2xxSuccessful())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private void release(JsonNode charge) throws Exception {
        String event = objectMapper.createObjectNode()
                .put("id", "evt-paid-" + UUID.randomUUID())
                .put("event", "PAYMENT_RECEIVED")
                .set("payment", objectMapper.createObjectNode()
                        .put("object", "payment")
                        .put("id", charge.get("providerChargeId").asText())
                        .put("customer", "cus_test_sandbox")
                        .put("value", new BigDecimal("400.00"))
                        .put("billingType", "PIX")
                        .put("status", "RECEIVED")
                        .put("externalReference", charge.get("chargeId").asText())
                        .put("deleted", false)).toString();
        mvc.perform(post("/api/payments/asaas/webhook")
                        .header("asaas-access-token", WEBHOOK_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(event))
                .andExpect(status().isOk());
    }

    static final class RecordingTransport implements
            br.com.urbana.connect.domain.notice.port.out.NoticeTransport {
        private final List<OutboundNotice> sent = new ArrayList<>();

        @Override
        public br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt send(
                OutboundNotice notice) {
            sent.add(notice);
            return br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt
                    .accepted("fake-" + sent.size());
        }

        void clear() {
            sent.clear();
        }
    }

    static final class MutableFundsState implements AiFundsStateGateway {
        private boolean exhausted;

        @Override
        public Optional<AiFundsState> find() {
            if (!exhausted) {
                return Optional.empty();
            }
            return Optional.of(new AiFundsState(AiFundsState.SINGLETON_ID, 1L, BigDecimal.ZERO,
                    new BigDecimal("10.00"), new BigDecimal("10.00"), "2026-11", BigDecimal.ZERO,
                    new BigDecimal("10.00"), false, false, START, 0));
        }

        @Override
        public AiFundsState save(AiFundsState state) {
            return state;
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant value) {
            this.instant = value;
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

    static final class FakeAsaasPaymentGateway implements AsaasPaymentGateway {
        private final List<PixChargeRequest> requests = new ArrayList<>();
        private int sequence;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public AsaasCustomer ensureCustomer(AsaasCustomerRequest request) {
            return new AsaasCustomer("cus_fiscal_1", request.name(), request.taxId());
        }

        @Override
        public AsaasPixCharge createPixCharge(PixChargeRequest request) {
            requests.add(request);
            sequence++;
            String providerId = "pay_test_" + sequence;
            return new AsaasPixCharge(providerId, "PENDING",
                    "https://sandbox.asaas.com/i/" + providerId, "000201010212PIX",
                    "encoded-image", Instant.parse("2026-11-21T23:59:59Z"));
        }

        void reset() {
            requests.clear();
            sequence++;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestNoticeConfiguration {
        @Bean
        @Primary
        TermsDocumentPolicy testTermsDocumentPolicy() {
            return TestTermsDocuments.policy();
        }

        @Bean
        @Primary
        MutableClock noticeTestClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        br.com.urbana.connect.domain.notice.port.out.NoticeTransport noticeTestTransport() {
            return TRANSPORT;
        }

        @Bean
        @Primary
        AiFundsGate noticeTestFundsGate() {
            return new AiFundsGate(FUNDS);
        }

        @Bean
        @Primary
        FakeAsaasPaymentGateway fakeAsaasPaymentGateway() {
            return new FakeAsaasPaymentGateway();
        }

        @Bean
        ReceptionTranscriptGateway noticeTestTranscript(SpringDataReceptionMessageRepository repository) {
            return new MongoReceptionTranscriptGateway(repository);
        }

        @Bean
        ReceptionTurnCoordinator noticeTestCoordinator() {
            return new ReceptionTurnCoordinator();
        }
    }
}
