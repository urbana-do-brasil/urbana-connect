package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.TestTermsDocuments;
import br.com.urbana.connect.application.reception.TermsDocumentPolicy;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.FiscalAddress;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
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
import br.com.urbana.connect.domain.servicecatalog.model.ServiceCatalogItem;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Public-API seam for T03: every approved Decor can be bought as one
 * contracting unit by Pix or by an Asaas-hosted single-payment credit card.
 * Mongo is isolated and the Asaas boundary is a controlled fake; no real
 * provider or card data is used.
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
class UnitCheckoutCatalogIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");
    private static final String POC_TOKEN = "test-poc-token";
    private static final String WEBHOOK_TOKEN = "test-webhook-token-0123456789abcdef";

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp72"));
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

    @Autowired
    private BriefingPageService briefingPageService;

    @Autowired
    private FakeAsaasPaymentGateway asaas;

    @MockitoBean
    private WhatsAppMessageGateway whatsapp;

    @BeforeEach
    void resetState() {
        mongoTemplate.remove(new Query(), "payment_charges");
        mongoTemplate.remove(new Query(), "payment_events");
        mongoTemplate.remove(new Query(), "payment_fiscal_profiles");
        mongoTemplate.remove(new Query(), "briefing_release_notices");
        mongoTemplate.remove(new Query(), "terms_consent_audits");
        mongoTemplate.remove(new Query(), "reception_conversations");
        mongoTemplate.remove(new Query(), "reception_messages");
        asaas.reset();
    }

    @Test
    void everyApprovedDecorCanBePaidByHostedSinglePaymentCreditCard() throws Exception {
        for (ServiceCatalogItem item : ServiceCatalogItem.canonicalCatalog()) {
            resetState();
            String alias = "card-" + item.type().name().toLowerCase().replace('_', '-');
            seedAcceptedConversation(alias, item);

            JsonNode charge = create(alias, "CARD");
            assertThat(charge.get("billingType").asText()).isEqualTo("CREDIT_CARD");
            assertThat(charge.get("amount").decimalValue()).isEqualByComparingTo(item.price());
            assertThat(charge.get("pixPayload").isNull()).isTrue();
            assertThat(charge.get("invoiceUrl").asText())
                    .startsWith("https://sandbox.asaas.com/checkoutSession/show/");
            assertThat(charge.get("briefingUrl").asText()).isNotBlank();

            assertThat(asaas.cardRequests).hasSize(1);
            HostedCardCheckoutRequest request = asaas.cardRequests.getFirst();
            assertThat(request.items()).singleElement().satisfies(line -> {
                assertThat(line.value()).isEqualByComparingTo(item.price());
                assertThat(line.name()).isEqualTo(item.name());
                assertThat(line.description()).contains(item.name(), environment(item));
            });
            assertThat(request.externalReference()).isEqualTo(charge.get("chargeId").asText());
            assertThat(request.customerId()).isEqualTo("cus_fiscal_1");

            String checkoutId = charge.get("providerChargeId").asText();
            asaas.paymentsByCheckout.put(checkoutId, List.of(cardPayment(checkoutId, "pay_card_1",
                    "CONFIRMED", item.price(), charge.get("chargeId").asText())));

            String briefingPath = URI.create(charge.get("briefingUrl").asText()).getPath();
            mvc.perform(get(briefingPath)).andExpect(status().isLocked());

            webhook(checkoutEvent("evt-checkout-paid-" + alias, checkoutId, "PAID",
                    charge.get("chargeId").asText()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result").value("RELEASED"));

            mvc.perform(get(briefingPath))
                    .andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.containsString(
                            "Pagamento confirmado")));
            assertThat(briefingPageService.access(tokenFrom(briefingPath)).scope())
                    .isEqualTo("SINGLE_UNIT");
            assertThat(briefingPageService.access(tokenFrom(briefingPath)).released()).isTrue();
            assertThat(briefingPageService.access(tokenFrom(briefingPath)).serviceType())
                    .isEqualTo(item.type().name());

            webhook(checkoutEvent("evt-checkout-paid-" + alias, checkoutId, "PAID",
                    charge.get("chargeId").asText())).andExpect(status().isOk());
            currentStatus(alias).andExpect(jsonPath("$.noticeCount").value(1))
                    .andExpect(jsonPath("$.released").value(true));
        }
    }

    @Test
    void everyApprovedDecorStillUsesTheServerOwnedPixCharge() throws Exception {
        for (ServiceCatalogItem item : ServiceCatalogItem.canonicalCatalog()) {
            resetState();
            String alias = "pix-" + item.type().name().toLowerCase().replace('_', '-');
            seedAcceptedConversation(alias, item);

            JsonNode charge = create(alias, "PIX");
            assertThat(charge.get("billingType").asText()).isEqualTo("PIX");
            assertThat(charge.get("amount").decimalValue()).isEqualByComparingTo(item.price());
            assertThat(charge.get("pixPayload").asText()).isEqualTo("000201010212PIX-COPY-PASTE");
            assertThat(asaas.pixRequests).hasSize(1);
            assertThat(asaas.cardRequests).isEmpty();
            assertThat(asaas.pixRequests.getFirst().value()).isEqualByComparingTo(item.price());

            String briefingPath = URI.create(charge.get("briefingUrl").asText()).getPath();
            mvc.perform(get(briefingPath)).andExpect(status().isLocked());

            webhook(paymentEvent("evt-pix-" + alias, "PAYMENT_RECEIVED",
                    charge.get("providerChargeId").asText(), "RECEIVED", item.price(),
                    charge.get("chargeId").asText(), "PIX"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result").value("RELEASED"));
            mvc.perform(get(briefingPath)).andExpect(status().isOk());
        }
    }

    @Test
    void pendingAuthorizationOnlyAndDeclinedCardNeverReleaseAndCaptureLaterCan() throws Exception {
        String alias = "card-pending";
        ServiceCatalogItem item = item("DECOR_INTERIORES");
        seedAcceptedConversation(alias, item);
        JsonNode charge = create(alias, "CARD");
        String checkoutId = charge.get("providerChargeId").asText();
        String chargeId = charge.get("chargeId").asText();
        String briefingPath = URI.create(charge.get("briefingUrl").asText()).getPath();

        asaas.paymentsByCheckout.put(checkoutId, List.of(cardPayment(checkoutId, "pay_pending",
                "PENDING", item.price(), chargeId)));
        webhook(checkoutEvent("evt-checkout-paid-pending", checkoutId, "PAID", chargeId))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.received").value(false))
                .andExpect(jsonPath("$.result").value("RETRY_VERIFICATION"));
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());

        webhook(paymentEvent("evt-authorized", "PAYMENT_AUTHORIZED", "pay_pending", "PENDING",
                item.price(), chargeId, "CREDIT_CARD", checkoutId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("NOT_APPROVED"));
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());

        webhook(paymentEvent("evt-card-refused", "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED",
                "pay_pending", "PENDING", item.price(), chargeId, "CREDIT_CARD", checkoutId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("NOT_APPROVED"));
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());
        currentStatus(alias).andExpect(jsonPath("$.released").value(false))
                .andExpect(jsonPath("$.noticeCount").value(0));

        webhook(paymentEvent("evt-card-confirmed", "PAYMENT_CONFIRMED", "pay_pending",
                "CONFIRMED", item.price(), chargeId, "CREDIT_CARD", checkoutId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("RELEASED"));
        mvc.perform(get(briefingPath)).andExpect(status().isOk());

        webhook(paymentEvent("evt-card-confirmed", "PAYMENT_CONFIRMED", "pay_pending",
                "CONFIRMED", item.price(), chargeId, "CREDIT_CARD", checkoutId))
                .andExpect(status().isOk());
        currentStatus(alias).andExpect(jsonPath("$.noticeCount").value(1))
                .andExpect(jsonPath("$.released").value(true));
    }

    @Test
    void checkoutPaidWithWrongAmountReferenceOrMethodRequiresReviewWithoutRelease() throws Exception {
        assertCheckoutVerificationRequiresReview("amount-mismatch");
        assertCheckoutVerificationRequiresReview("reference-mismatch");
        assertCheckoutVerificationRequiresReview("method-mismatch");
    }

    private void assertCheckoutVerificationRequiresReview(String suffix) throws Exception {
        resetState();
        String alias = "card-" + suffix;
        ServiceCatalogItem item = item("DECOR_PINTURA");
        seedAcceptedConversation(alias, item);
        JsonNode charge = create(alias, "CARD");
        String checkoutId = charge.get("providerChargeId").asText();
        String chargeId = charge.get("chargeId").asText();
        AsaasProviderPayment payment = switch (suffix) {
            case "amount-mismatch" -> cardPayment(checkoutId, "pay_amount", "CONFIRMED",
                    new BigDecimal("249.99"), chargeId);
            case "reference-mismatch" -> cardPayment(checkoutId, "pay_reference", "CONFIRMED",
                    item.price(), "other-charge");
            case "method-mismatch" -> new AsaasProviderPayment("pay_method", checkoutId, "CONFIRMED",
                    "PIX", item.price(), chargeId, false);
            default -> throw new IllegalStateException("unexpected scenario");
        };
        asaas.paymentsByCheckout.put(checkoutId, List.of(payment));

        webhook(checkoutEvent("evt-" + suffix, checkoutId, "PAID", chargeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("REVIEW_REQUIRED"));

        String briefingPath = URI.create(charge.get("briefingUrl").asText()).getPath();
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());
        currentStatus(alias).andExpect(jsonPath("$.released").value(false))
                .andExpect(jsonPath("$.requiresHumanReview").value(true))
                .andExpect(jsonPath("$.noticeCount").value(0));
    }

    @Test
    void aCardPaymentEventCannotReleaseAnExistingPixChargeAndNoSecondChargeIsCreated() throws Exception {
        String alias = "mixed-method";
        ServiceCatalogItem item = item("DECOR_FACHADA");
        seedAcceptedConversation(alias, item);

        JsonNode pix = create(alias, "PIX");
        mvc.perform(post("/api/poc/payments/unit-charges/" + alias)
                        .queryParam("method", "CARD")
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("PAYMENT_STATE_CONFLICT"));
        assertThat(asaas.cardRequests).isEmpty();

        webhook(paymentEvent("evt-card-on-pix", "PAYMENT_CONFIRMED", pix.get("providerChargeId").asText(),
                "CONFIRMED", item.price(), pix.get("chargeId").asText(), "CREDIT_CARD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("REVIEW_REQUIRED"));
        String briefingPath = URI.create(pix.get("briefingUrl").asText()).getPath();
        mvc.perform(get(briefingPath)).andExpect(status().isLocked());
    }

    @Test
    void theCardBoundaryNeverReadsCardOrCvvDataFromTheRequest() throws Exception {
        String alias = "card-no-data";
        ServiceCatalogItem item = item("DECOR_REFORMA");
        seedAcceptedConversation(alias, item);

        String response = mvc.perform(post("/api/poc/payments/unit-charges/" + alias)
                        .header("Authorization", "Bearer " + POC_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"method":"CARD","creditCardNumber":"4111111111111111",
                                 "creditCardCcv":"123","creditCardHolderName":"Fake Holder"}
                                """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        assertThat(response).doesNotContain("4111111111111111", "creditCard", "creditCardCcv",
                "Fake Holder");
        assertThat(asaas.cardRequests).hasSize(1);
        HostedCardCheckoutRequest request = asaas.cardRequests.getFirst();
        assertThat(request.toString()).doesNotContain("4111111111111111", "creditCard", "creditCardCcv",
                "Fake Holder");
    }

    @Test
    void cardConfirmationDuringHumanOwnershipUpdatesThePanelWithoutAnOutboundMessage()
            throws Exception {
        String alias = "card-human";
        ServiceCatalogItem item = item("DECOR_INTERIORES");
        seedAcceptedConversation(alias, item);
        JsonNode charge = create(alias, "CARD");
        String checkoutId = charge.get("providerChargeId").asText();
        String chargeId = charge.get("chargeId").asText();
        asaas.paymentsByCheckout.put(checkoutId, List.of(cardPayment(checkoutId, "pay_human",
                "CONFIRMED", item.price(), chargeId)));

        ReceptionConversation conversation = conversations.findByContactId("poc:" + alias).orElseThrow();
        conversation = conversations.save(conversation.requestHumanHandoff(
                "cliente pediu a arquiteta", NOW.plusSeconds(20)));
        conversations.save(conversation.beginResume("resume-card", "idem-card", "sha256:abc", 1,
                NOW.plusSeconds(21)));

        webhook(checkoutEvent("evt-card-human-paid", checkoutId, "PAID", chargeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("RELEASED"));

        ReceptionConversation updated = conversations.findByContactId("poc:" + alias).orElseThrow();
        assertThat(updated.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(updated.paymentStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(updated.commercialStage()).isEqualTo(CommercialStage.BRIEFING);
        assertThat(updated.handoffReason()).isEqualTo("cliente pediu a arquiteta");
        assertThat(updated.resumeStatus()).isEqualTo(ResumeStatus.SYNCHRONIZING);
        assertThat(updated.resumeId()).isEqualTo("resume-card");
        assertThat(transcript.findByConversationId(updated.id()))
                .noneMatch(message -> message.direction() == ReceptionMessageDirection.OUTBOUND);
        verifyNoInteractions(whatsapp);
    }

    private ServiceCatalogItem item(String serviceType) {
        return ServiceCatalogItem.canonicalCatalog().stream()
                .filter(candidate -> candidate.type().name().equals(serviceType))
                .findFirst()
                .orElseThrow();
    }

    private static String environment(ServiceCatalogItem item) {
        return item.type().name().equals("DECOR_FACHADA") ? "muro" : "sala";
    }

    private void seedAcceptedConversation(String alias, ServiceCatalogItem item) {
        String contactId = "poc:" + alias;
        String presentationId = "terms-" + alias;
        ReceptionConversation conversation = conversations.save(ReceptionConversation.start(
                "conversation-" + alias, contactId, NOW));
        conversation = conversations.save(conversation.bindContractingUnit("unit-" + alias, environment(item),
                "environment-message-" + alias, NOW.plusSeconds(1)));
        conversation = conversations.save(conversation.selectService(item.type().name(),
                NOW.plusSeconds(2)));
        conversation = conversations.save(conversation.presentTerms(NOW.plusSeconds(3)));
        conversation = conversations.save(conversation.activateTermsConsent(presentationId,
                NOW.plusSeconds(4)));
        TermsConsentAudit presented = new TermsConsentAudit(presentationId, conversation.id(), contactId,
                "turn-" + alias, conversation.contractingUnitId(), conversation.environmentLabel(),
                conversation.environmentSourceMessageId(), conversation.selectedService(),
                item.termsResource(), "v1", "invoke-" + alias, "outbound-" + alias, NOW.plusSeconds(3),
                null, null, null, null, NOW.plusSeconds(3), TermsConsentStatus.PRESENTED,
                conversation.version(), null);
        audits.savePresentationIfAbsent(presented);
        TermsConsentAudit accepted = audits.acceptIfPresented(presentationId,
                "acceptance-event-" + alias, "acceptance-message-" + alias, "Aceito os termos",
                conversation.version(), NOW.plusSeconds(5));
        assertThat(accepted.status()).isEqualTo(TermsConsentStatus.ACCEPTED);
        ReceptionConversation current = conversations.save(conversation.acceptTerms(NOW.plusSeconds(5)));
        fiscalProfiles.save(FiscalProfile.create("fiscal-" + alias, current.id(), contactId,
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                new FiscalAddress("01310-000", "Av. Paulista", "150", null, "Bela Vista",
                        "São Paulo", "SP", "Brasil"), NOW));
    }

    private JsonNode create(String alias, String method) throws Exception {
        String body = mvc.perform(post("/api/poc/payments/unit-charges/" + alias)
                        .queryParam("method", method)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private ResultActions currentStatus(String alias) throws Exception {
        return mvc.perform(get("/api/poc/payments/unit-charges/" + alias)
                        .header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isOk());
    }

    private ResultActions webhook(JsonNode event) throws Exception {
        return mvc.perform(post("/api/payments/asaas/webhook")
                .header("asaas-access-token", WEBHOOK_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(event)));
    }

    private JsonNode paymentEvent(String eventId, String eventType, String providerId, String status,
                                  BigDecimal value, String externalReference, String billingType) {
        return paymentEvent(eventId, eventType, providerId, status, value, externalReference,
                billingType, null);
    }

    private JsonNode paymentEvent(String eventId, String eventType, String providerId, String status,
                                  BigDecimal value, String externalReference, String billingType,
                                  String checkoutSession) {
        var payment = objectMapper.createObjectNode();
        payment.put("object", "payment");
        payment.put("id", providerId);
        payment.put("customer", "cus_test_sandbox");
        payment.put("value", value);
        payment.put("billingType", billingType);
        payment.put("status", status);
        payment.put("externalReference", externalReference);
        payment.put("deleted", false);
        if (checkoutSession != null) {
            payment.put("checkoutSession", checkoutSession);
        }
        var event = objectMapper.createObjectNode();
        event.put("id", eventId);
        event.put("event", eventType);
        event.set("payment", payment);
        return event;
    }

    private JsonNode checkoutEvent(String eventId, String checkoutId, String status,
                                   String externalReference) {
        var checkout = objectMapper.createObjectNode();
        checkout.put("id", checkoutId);
        checkout.put("status", status);
        checkout.put("externalReference", externalReference);
        checkout.put("customer", "cus_test_sandbox");
        checkout.set("billingTypes", objectMapper.createArrayNode().add("CREDIT_CARD"));
        checkout.set("chargeTypes", objectMapper.createArrayNode().add("DETACHED"));
        var event = objectMapper.createObjectNode();
        event.put("id", eventId);
        event.put("event", "CHECKOUT_PAID");
        event.set("checkout", checkout);
        return event;
    }

    private static AsaasProviderPayment cardPayment(String checkoutId, String paymentId, String status,
                                                    BigDecimal value, String externalReference) {
        return new AsaasProviderPayment(paymentId, checkoutId, status, "CREDIT_CARD", value,
                externalReference, false);
    }

    private static String tokenFrom(String briefingPath) {
        return briefingPath.substring(briefingPath.lastIndexOf('/') + 1);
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
        private final List<PixChargeRequest> pixRequests = new ArrayList<>();
        private final List<HostedCardCheckoutRequest> cardRequests = new ArrayList<>();
        private final Map<String, List<AsaasProviderPayment>> paymentsByCheckout = new HashMap<>();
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
            pixRequests.add(request);
            sequence++;
            String providerId = "pay_pix_" + sequence;
            return new AsaasPixCharge(providerId, "PENDING",
                    "https://sandbox.asaas.com/i/" + providerId, "000201010212PIX-COPY-PASTE",
                    "encoded-image", Instant.parse("2026-11-20T23:59:59Z"));
        }

        @Override
        public AsaasHostedCheckout createCardCheckout(HostedCardCheckoutRequest request) {
            cardRequests.add(request);
            sequence++;
            String checkoutId = "checkout_" + sequence;
            return new AsaasHostedCheckout(checkoutId, "ACTIVE",
                    "https://sandbox.asaas.com/checkoutSession/show/" + checkoutId,
                    request.externalReference());
        }

        @Override
        public List<AsaasProviderPayment> findCheckoutPayments(String checkoutId) {
            return paymentsByCheckout.getOrDefault(checkoutId, List.of());
        }

        void reset() {
            pixRequests.clear();
            cardRequests.clear();
            paymentsByCheckout.clear();
            sequence = 0;
        }
    }
}
