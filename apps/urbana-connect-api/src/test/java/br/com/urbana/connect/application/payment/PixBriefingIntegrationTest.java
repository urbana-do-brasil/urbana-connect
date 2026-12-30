package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.TestTermsDocuments;
import br.com.urbana.connect.application.reception.TermsDocumentPolicy;
import br.com.urbana.connect.application.operator.OperatorPanelService;
import br.com.urbana.connect.application.reception.ReceptionOrchestrator;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.FiscalAddress;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.reception.model.CommercialStage;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Public-API seam for the first MVP slice: explicit current terms acceptance,
 * a server-owned Pix charge, provider-authoritative release and the minimal
 * briefing page. Mongo is isolated; the Asaas boundary is a controlled fake.
 */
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
@AutoConfigureMockMvc
@Testcontainers
class PixBriefingIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");
    private static final String CONTACT_ALIAS = "ana";
    private static final String CONTACT_ID = "poc:" + CONTACT_ALIAS;
    private static final String TERMS_URL = "https://fixtures.urbana.local/terms/decor-interiores";
    private static final String POC_TOKEN = "test-poc-token";
    private static final String WEBHOOK_TOKEN = "test-webhook-token-0123456789abcdef";

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp70"));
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
    private TermsConsentAuditGateway audits;

    @Autowired
    private FiscalProfileGateway fiscalProfiles;

    @Autowired
    private ReceptionTranscriptGateway transcript;

    @MockitoBean
    private WhatsAppMessageGateway whatsapp;

    @Autowired
    private FakeAsaasPaymentGateway asaas;

    @BeforeEach
    void resetState() {
        mongoTemplate.remove(new Query(), "payment_charges");
        mongoTemplate.remove(new Query(), "payment_events");
        mongoTemplate.remove(new Query(), "payment_fiscal_profiles");
        mongoTemplate.remove(new Query(), "briefing_release_notices");
        mongoTemplate.remove(new Query(), "terms_consent_audits");
        mongoTemplate.remove(new Query(), "reception_conversations");
        asaas.reset();
    }

    @Test
    void currentAcceptedTermsAreRequiredBeforeAChargeIsCreated() throws Exception {
        presentedConversation("presentation-without-acceptance");

        mvc.perform(post("/api/poc/payments/pix-charges/" + CONTACT_ALIAS)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("TERMS_NOT_ACCEPTED"));

        assertThat(asaas.requests).isEmpty();
    }

    @Test
    void staleOrReplacedTermsResourceCannotAuthorizeANewCharge() throws Exception {
        acceptedConversation("presentation-stale",
                "https://fixtures.urbana.local/terms/decor-pintura");

        mvc.perform(post("/api/poc/payments/pix-charges/" + CONTACT_ALIAS)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("TERMS_NOT_ACCEPTED"));

        assertThat(asaas.requests).isEmpty();
    }

    @Test
    void chargeCreationIsIdempotentForTheSameCurrentConsent() throws Exception {
        acceptedConversation("presentation-1");

        JsonNode first = createCharge();
        JsonNode second = createCharge();

        assertThat(second.get("chargeId").asText()).isEqualTo(first.get("chargeId").asText());
        assertThat(second.get("duplicate").asBoolean()).isTrue();
        assertThat(asaas.requests).hasSize(1);
        assertThat(asaas.requests.getFirst().value()).isEqualByComparingTo("400.00");
        assertThat(asaas.requests.getFirst().customerId()).isEqualTo("cus_fiscal_1");
        assertThat(asaas.requests.getFirst().externalReference()).isEqualTo(first.get("chargeId").asText());
    }

    @Test
    void pageStaysBlockedUntilTheFullCurrentChargeIsApprovedAndDuplicateEventsDoNotRepeatReleaseOrNotice()
            throws Exception {
        acceptedConversation("presentation-1");
        JsonNode charge = createCharge();
        String chargeId = charge.get("chargeId").asText();
        String providerId = charge.get("providerChargeId").asText();
        String briefingPath = URI.create(charge.get("briefingUrl").asText()).getPath();

        mvc.perform(get(briefingPath))
                .andExpect(status().isLocked())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("bloqueado")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("<form"))));

        webhook(event("evt-pending-1", "PAYMENT_CREATED", providerId, "PENDING", "400.00", chargeId,
                "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());

        // Asaas may expose CONFIRMED temporarily for Pix on some accounts;
        // this slice waits for the terminal RECEIVED event.
        webhook(event("evt-confirmed-1", "PAYMENT_CONFIRMED", providerId, "CONFIRMED", "400.00",
                chargeId, "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());

        webhook(event("evt-received-1", "PAYMENT_RECEIVED", providerId, "RECEIVED", "400.00", chargeId,
                "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());

        mvc.perform(get(briefingPath))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Pagamento confirmado")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("<form"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("<input"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("type=\"file\""))));

        mvc.perform(get("/api/poc/payments/pix-charges/" + CONTACT_ALIAS)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.noticeCount").value(1))
                .andExpect(jsonPath("$.released").value(true));

        webhook(event("evt-received-1", "PAYMENT_RECEIVED", providerId, "RECEIVED", "400.00", chargeId,
                "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());
        webhook(event("evt-received-other-id", "PAYMENT_RECEIVED", providerId, "RECEIVED", "400.00",
                chargeId, "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());

        mvc.perform(get("/api/poc/payments/pix-charges/" + CONTACT_ALIAS)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.noticeCount").value(1))
                .andExpect(jsonPath("$.released").value(true));
        assertThat(asaas.requests).hasSize(1);
    }

    @Test
    void pendingDivergentWrongReferenceAndNonPixEventsNeverReleaseThePage() throws Exception {
        acceptedConversation("presentation-1");
        JsonNode charge = createCharge();
        String chargeId = charge.get("chargeId").asText();
        String providerId = charge.get("providerChargeId").asText();
        String briefingPath = URI.create(charge.get("briefingUrl").asText()).getPath();

        webhook(event("evt-divergent", "PAYMENT_RECEIVED", providerId, "RECEIVED", "399.99", chargeId,
                "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());

        webhook(event("evt-wrong-reference", "PAYMENT_RECEIVED", providerId, "RECEIVED", "400.00",
                "other-charge", "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());

        webhook(event("evt-card", "PAYMENT_RECEIVED", providerId, "RECEIVED", "400.00", chargeId,
                "CREDIT_CARD"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());

        mvc.perform(get("/api/poc/payments/pix-charges/" + CONTACT_ALIAS)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.released").value(false))
                .andExpect(jsonPath("$.requiresHumanReview").value(true))
                .andExpect(jsonPath("$.noticeCount").value(0));
    }

    @Test
    void unknownBriefingTokenReturnsNotFoundWithoutContent() throws Exception {
        mvc.perform(get("/briefing/abcdefghijklmnopqrstuvwxyzABCDEFG"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("<form"))));
    }

    @Test
    void rejectsEventsWithoutTheConfiguredProviderOriginToken() throws Exception {
        acceptedConversation("presentation-1");
        JsonNode charge = createCharge();

        webhook(event("evt-unauthorized", "PAYMENT_RECEIVED", charge.get("providerChargeId").asText(),
                "RECEIVED", "400.00", charge.get("chargeId").asText(), "PIX"), "Bearer wrong-token")
                .andExpect(status().isUnauthorized());

        String briefingPath = URI.create(charge.get("briefingUrl").asText()).getPath();
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());
    }

    @Test
    void aPaymentOnASupersededChargeIsRecordedForReviewWithoutReleasingEitherPage() throws Exception {
        acceptedConversation("presentation-old");
        JsonNode oldCharge = createCharge();
        String oldBriefingPath = URI.create(oldCharge.get("briefingUrl").asText()).getPath();

        supersedeTerms("presentation-new");
        JsonNode newCharge = createCharge();
        assertThat(newCharge.get("chargeId").asText()).isNotEqualTo(oldCharge.get("chargeId").asText());
        String newBriefingPath = URI.create(newCharge.get("briefingUrl").asText()).getPath();

        webhook(event("evt-superseded-paid", "PAYMENT_RECEIVED",
                oldCharge.get("providerChargeId").asText(), "RECEIVED", "400.00",
                oldCharge.get("chargeId").asText(), "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());

        mvc.perform(get(oldBriefingPath)).andExpect(status().isLocked());
        mvc.perform(get(newBriefingPath)).andExpect(status().isLocked());
        mvc.perform(get("/api/poc/payments/pix-charges/" + CONTACT_ALIAS)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.released").value(false))
                .andExpect(jsonPath("$.requiresHumanReview").value(true))
                .andExpect(jsonPath("$.noticeCount").value(0));
    }

    @Test
    void providerConfirmationDuringHumanOwnershipUpdatesPanelStatusWithoutOutboundMessage()
            throws Exception {
        acceptedConversation("presentation-human");
        JsonNode charge = createCharge();

        ReceptionConversation ai = conversations.findByContactId(CONTACT_ID).orElseThrow();
        ReceptionConversation human = conversations.save(ai.requestHumanHandoff(
                "cliente pediu a arquiteta", NOW.plusSeconds(20)));
        conversations.save(human.beginResume("resume-1", "idem-1", "sha256:abc", 1,
                NOW.plusSeconds(21)));

        webhook(event("evt-human-paid", "PAYMENT_RECEIVED",
                charge.get("providerChargeId").asText(), "RECEIVED", "400.00",
                charge.get("chargeId").asText(), "PIX"), "Bearer " + WEBHOOK_TOKEN)
                .andExpect(status().isOk());

        ReceptionConversation updated = conversations.findByContactId(CONTACT_ID).orElseThrow();
        assertThat(updated.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(updated.paymentStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(updated.commercialStage()).isEqualTo(CommercialStage.BRIEFING);
        assertThat(updated.handoffReason()).isEqualTo("cliente pediu a arquiteta");
        assertThat(updated.resumeStatus()).isEqualTo(ResumeStatus.SYNCHRONIZING);
        assertThat(updated.resumeId()).isEqualTo("resume-1");

        OperatorPanelService panel = panelService();
        assertThat(panel.queue().conversations()).singleElement().satisfies(item -> {
            assertThat(item.contactId()).isEqualTo(CONTACT_ID);
            assertThat(item.status()).isEqualTo("WAITING");
            assertThat(item.paymentStatus()).isEqualTo("CONFIRMED");
            assertThat(item.commercialStage()).isEqualTo("BRIEFING");
            assertThat(item.reason()).isEqualTo("cliente pediu a arquiteta");
        });
        assertThat(panel.history(CONTACT_ID).ownership()).isEqualTo("HUMAN");
        assertThat(panel.history(CONTACT_ID).conversation().paymentStatus())
                .isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(transcript.findByConversationId(updated.id()))
                .noneMatch(message -> message.direction() == ReceptionMessageDirection.OUTBOUND);
        verifyNoInteractions(whatsapp);
    }

    private OperatorPanelService panelService() {
        return new OperatorPanelService(conversations, transcript,
                mock(HumanAttendanceGateway.class), mock(ChannelAddressGateway.class), whatsapp,
                mock(ReceptionOrchestrator.class), mock(HermesResumeGateway.class),
                new ReceptionTurnCoordinator(),
                Clock.fixed(NOW.plusSeconds(60), ZoneOffset.UTC));
    }

    private JsonNode createCharge() throws Exception {
        String body = mvc.perform(post("/api/poc/payments/pix-charges/" + CONTACT_ALIAS)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().is2xxSuccessful())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private org.springframework.test.web.servlet.ResultActions webhook(JsonNode event, String authorization)
            throws Exception {
        return mvc.perform(post("/api/payments/asaas/webhook")
                .header("asaas-access-token", authorization.replace("Bearer ", ""))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(event)));
    }

    private JsonNode event(String eventId, String eventType, String providerId, String status,
                           String value, String externalReference, String billingType) {
        return objectMapper.createObjectNode()
                .put("id", eventId)
                .put("event", eventType)
                .set("payment", objectMapper.createObjectNode()
                        .put("object", "payment")
                        .put("id", providerId)
                        .put("customer", "cus_test_sandbox")
                        .put("value", new BigDecimal(value))
                        .put("billingType", billingType)
                        .put("status", status)
                        .put("externalReference", externalReference)
                        .put("deleted", false));
    }

    private ReceptionConversation presentedConversation(String presentationId) {
        return presentedConversation(presentationId, TERMS_URL);
    }

    private ReceptionConversation presentedConversation(String presentationId, String termsResource) {
        String unitId = "unit-" + presentationId;
        ReceptionConversation conversation = conversations.save(ReceptionConversation.start(
                "conversation-" + presentationId, CONTACT_ID, NOW));
        conversation = conversations.save(conversation.bindContractingUnit(unitId, "sala",
                "env-message-" + presentationId, NOW.plusSeconds(1)));
        conversation = conversations.save(conversation.selectService("DECOR_INTERIORES", NOW.plusSeconds(2)));
        conversation = conversations.save(conversation.presentTerms(NOW.plusSeconds(3)));
        conversation = conversations.save(conversation.activateTermsConsent(presentationId,
                NOW.plusSeconds(4)));
        savePresentation(presentationId, conversation, termsResource);
        return conversation;
    }

    private void acceptedConversation(String presentationId) {
        acceptedConversation(presentationId, TERMS_URL);
    }

    private void acceptedConversation(String presentationId, String termsResource) {
        ReceptionConversation conversation = presentedConversation(presentationId, termsResource);
        TermsConsentAudit accepted = audits.acceptIfPresented(presentationId,
                "acceptance-event-" + presentationId, "acceptance-message-" + presentationId,
                "Aceito os termos", conversation.version(), NOW.plusSeconds(5));
        assertThat(accepted.status()).isEqualTo(TermsConsentStatus.ACCEPTED);
        ReceptionConversation current = conversations.save(conversation.acceptTerms(NOW.plusSeconds(5)));
        seedFiscalProfile(current);
    }

    private void seedFiscalProfile(ReceptionConversation conversation) {
        if (fiscalProfiles.findByConversationId(conversation.id()).isPresent()) {
            return;
        }
        fiscalProfiles.save(FiscalProfile.create("fiscal-" + conversation.id(), conversation.id(),
                conversation.contactId(), FiscalPersonType.INDIVIDUAL, "Ana Souza",
                "52998224725", "ana@example.com",
                new FiscalAddress("01310-000", "Av. Paulista", "150", null, "Bela Vista",
                        "São Paulo", "SP", "Brasil"), NOW));
    }

    private void supersedeTerms(String presentationId) {
        ReceptionConversation current = conversations.findByContactId(CONTACT_ID).orElseThrow();
        ReceptionConversation reopened = conversations.save(current.presentTerms(NOW.plusSeconds(10)));
        reopened = conversations.save(reopened.activateTermsConsent(presentationId, NOW.plusSeconds(11)));
        savePresentation(presentationId, reopened);
        audits.acceptIfPresented(presentationId, "acceptance-event-" + presentationId,
                "acceptance-message-" + presentationId, "Aceito os termos", reopened.version(),
                NOW.plusSeconds(12));
        conversations.save(reopened.acceptTerms(NOW.plusSeconds(12)));
    }

    private void savePresentation(String presentationId, ReceptionConversation conversation) {
        savePresentation(presentationId, conversation, TERMS_URL);
    }

    private void savePresentation(String presentationId, ReceptionConversation conversation,
                                  String termsResource) {
        TermsConsentAudit presented = new TermsConsentAudit(presentationId, conversation.id(), CONTACT_ID,
                "turn-" + presentationId, conversation.contractingUnitId(), conversation.environmentLabel(),
                conversation.environmentSourceMessageId(), conversation.selectedService(), termsResource, "v1",
                "invoke-" + presentationId, "outbound-" + presentationId, NOW.plusSeconds(3),
                null, null, null, null, NOW.plusSeconds(3), TermsConsentStatus.PRESENTED,
                conversation.version(), null);
        audits.savePresentationIfAbsent(presented);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeProviderConfiguration {
        @Bean
        @Primary
        TermsDocumentPolicy testTermsDocumentPolicy() {
            return TestTermsDocuments.policy();
        }

        @Bean
        @Primary
        FakeAsaasPaymentGateway fakeAsaasPaymentGateway() {
            return new FakeAsaasPaymentGateway();
        }

        @Bean
        ReceptionTranscriptGateway receptionTranscriptGateway(
                SpringDataReceptionMessageRepository repository) {
            return new MongoReceptionTranscriptGateway(repository);
        }
    }

    static final class FakeAsaasPaymentGateway implements AsaasPaymentGateway {
        private final List<PixChargeRequest> requests = new ArrayList<>();
        private final List<String> cancelled = new ArrayList<>();
        private int sequence;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public boolean supportsCancellation() {
            return true;
        }

        @Override
        public void cancelCharge(String providerChargeId) {
            cancelled.add(providerChargeId);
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
                    "https://sandbox.asaas.com/i/" + providerId, "000201010212PIX-COPY-PASTE",
                    "encoded-image", Instant.parse("2026-11-20T23:59:59Z"));
        }

        void reset() {
            requests.clear();
            cancelled.clear();
            sequence = 0;
        }
    }

    @SuppressWarnings("unused")
    private static LocalDate dueDate() {
        return LocalDate.of(2026, 11, 20);
    }
}
