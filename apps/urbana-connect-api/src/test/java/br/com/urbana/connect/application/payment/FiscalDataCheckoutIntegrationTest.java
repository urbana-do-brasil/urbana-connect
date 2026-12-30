package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.TestTermsDocuments;
import br.com.urbana.connect.application.reception.TermsDocumentPolicy;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end fiscal slice: one collection block after the acceptances, before
 * any Pix/card charge, reusing the Asaas customer across units. No provider is
 * contacted; the gateway is a controlled fake and no invoice is issued.
 */
@SpringBootTest(properties = {
        "hermes.poc.enabled=true",
        "hermes.poc.batch-flush-interval=24h",
        "urbana.payments.finance-token=test-finance-token",
        "urbana.payments.asaas.enabled=true",
        "urbana.payments.asaas.transport=fake",
        "urbana.payments.asaas.customer-id=cus_legacy_not_used",
        "urbana.payments.asaas.api-key=test-api-key-not-used",
        "urbana.payments.asaas.webhook-token=test-webhook-token-0123456789abcdef",
        "urbana.payments.briefing-base-url=http://localhost:8080",
        "urbana.payments.poc-api.enabled=true",
        "urbana.payments.poc-api.token=test-poc-token"
})
@AutoConfigureMockMvc
@Testcontainers
class FiscalDataCheckoutIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String POC_TOKEN = "test-poc-token";

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp69fiscal"));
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
    private SwitchableFiscalProfileGateway switchableFiscalProfiles;

    @Autowired
    private FakeAsaasPaymentGateway asaas;

    @BeforeEach
    void resetState() {
        mongoTemplate.remove(new Query(), "payment_charges");
        mongoTemplate.remove(new Query(), "payment_events");
        mongoTemplate.remove(new Query(), "payment_fiscal_profiles");
        mongoTemplate.remove(new Query(), "joint_charges");
        mongoTemplate.remove(new Query(), "briefing_release_notices");
        mongoTemplate.remove(new Query(), "terms_consent_audits");
        mongoTemplate.remove(new Query(), "reception_conversations");
        switchableFiscalProfiles.reset();
        asaas.reset();
    }

    @Test
    void onlyFinanceMayReleaseTheExistingProfileOnceWithoutCharging() throws Exception {
        seedAcceptedConversation("ana", "terms-ana", "unit-ana", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        asaas.ambiguous = true;
        submitFiscal("ana", "52998224725", "Ana Souza")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_REVIEW_REQUIRED"));
        var profile = fiscalProfiles.pendingReviews().getFirst();
        assertThat(profile.asaasCustomerId()).isNull();
        String path = "/internal/finance/fiscal-reviews";
        String bearer = "Bearer test-finance-token";
        mvc.perform(get(path).header("Authorization", "Bearer " + POC_TOKEN))
                .andExpect(status().isForbidden());
        mvc.perform(get(path).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].profileId").value(profile.id()))
                .andExpect(jsonPath("$[0].taxId").doesNotExist());
        String review = path + "/" + profile.id();
        mvc.perform(get(review).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$[1]").value("cus_b"));
        mvc.perform(post(review).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content("{\"customerId\":\"cus_wrong\"}")).andExpect(status().isConflict());
        String selection = "{\"customerId\":\"cus_b\"}";
        mvc.perform(post(review).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content(selection)).andExpect(status().isOk()).andExpect(jsonPath("$.notification").value("SIMULATED"));
        mvc.perform(post(review).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content(selection)).andExpect(status().isConflict());
        assertThat(fiscalProfiles.pendingReviews()).isEmpty();
        assertThat(fiscalProfiles.bindCustomer(profile.withAsaasCustomer("cus_a", Instant.now()), true)).isFalse();
        submitFiscal("ana", "52998224725", "Ana Souza").andExpect(status().isOk());
        assertThat(asaas.pixRequests).isEmpty();
        assertThat(asaas.cardRequests).isEmpty();
        createUnit("ana", "PIX").andExpect(status().isCreated());
        assertThat(asaas.pixRequests).singleElement().satisfies(r -> assertThat(r.customerId()).isEqualTo("cus_b"));
    }

    @Test
    void releasedProfileWithPhoneResumesTheSameOrderWithoutDuplicatingProfileOrCharge() throws Exception {
        seedAcceptedConversation("ana", "terms-ana", "unit-ana", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        asaas.ambiguous = true;
        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 99999-8888")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_REVIEW_REQUIRED"));
        var profile = fiscalProfiles.pendingReviews().getFirst();
        long profilesBefore = mongoTemplate.getCollection("payment_fiscal_profiles").countDocuments();

        String review = "/internal/finance/fiscal-reviews/" + profile.id();
        mvc.perform(post(review).header("Authorization", "Bearer test-finance-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"cus_b\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notification").value("SIMULATED"));

        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 99999-8888")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALREADY_RECORDED"))
                .andExpect(jsonPath("$.taxIdMasked").value("529.***.***-25"));
        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 99999-8888")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALREADY_RECORDED"));
        submitFiscalWithPhone("ana", "11144477735", "Outra Pessoa", "(11) 99999-8888")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_DATA_LOCKED"));
        assertThat(fiscalProfiles.pendingReviews()).isEmpty();
        assertThat(mongoTemplate.getCollection("payment_fiscal_profiles").countDocuments())
                .isEqualTo(profilesBefore);
        assertThat(asaas.phoneUpdates).hasSize(2).allSatisfy(update -> {
            assertThat(update.customerId()).isEqualTo("cus_b");
            assertThat(update.phone()).isEqualTo("11999998888");
        });
        assertThat(asaas.boundLookups).isEmpty();

        createUnit("ana", "PIX").andExpect(status().isCreated());
        createUnit("ana", "PIX").andExpect(status().isOk());
        assertThat(asaas.pixRequests).singleElement()
                .satisfies(request -> assertThat(request.customerId()).isEqualTo("cus_b"));
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.cardRequests).isEmpty();
    }

    @Test
    void newDuplicateOnAutoBoundProfileRequiresFinanceAndThenResumesTheSameOrderIdempotently()
            throws Exception {
        seedAcceptedConversation("ana", "terms-ana", "unit-ana", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 98888-7777")
                .andExpect(status().isCreated());
        var bound = fiscalProfiles.findByConversationId("conversation-ana").orElseThrow();
        assertThat(bound.asaasCustomerId()).isEqualTo("cus_fiscal_1");
        assertThat(fiscalProfiles.reviewedByFinance(bound.id())).isFalse();
        long profilesBefore = mongoTemplate.getCollection("payment_fiscal_profiles").countDocuments();

        asaas.ambiguous = true;
        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 99999-8888")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_REVIEW_REQUIRED"));

        var reopened = fiscalProfiles.findByConversationId("conversation-ana").orElseThrow();
        assertThat(reopened.id()).isEqualTo(bound.id());
        assertThat(reopened.asaasCustomerId()).isNull();
        assertThat(fiscalProfiles.pendingReviews()).singleElement()
                .satisfies(profile -> assertThat(profile.id()).isEqualTo(bound.id()));
        assertThat(mongoTemplate.getCollection("payment_fiscal_profiles").countDocuments())
                .isEqualTo(profilesBefore);
        assertThat(asaas.customerRequests).hasSize(1);
        assertThat(asaas.phoneUpdates).isEmpty();
        createUnit("ana", "PIX").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("PAYMENT_PROVIDER_UNAVAILABLE"));
        assertThat(asaas.pixRequests).isEmpty();

        String review = "/internal/finance/fiscal-reviews/" + bound.id();
        mvc.perform(post(review).header("Authorization", "Bearer test-finance-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"cus_b\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notification").value("SIMULATED"));
        assertThat(fiscalProfiles.pendingReviews()).isEmpty();
        assertThat(fiscalProfiles.reviewedByFinance(bound.id())).isTrue();
        assertThat(asaas.boundLookups).containsExactly("cus_fiscal_1");
        asaas.boundLookups.clear();

        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 99999-8888")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALREADY_RECORDED"));
        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 99999-8888")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALREADY_RECORDED"));

        assertThat(mongoTemplate.getCollection("payment_fiscal_profiles").countDocuments())
                .isEqualTo(profilesBefore);
        assertThat(asaas.customerRequests).hasSize(1);
        assertThat(asaas.boundLookups).isEmpty();
        assertThat(asaas.phoneUpdates).hasSize(2).allSatisfy(update -> {
            assertThat(update.customerId()).isEqualTo("cus_b");
            assertThat(update.phone()).isEqualTo("11999998888");
        });
        createUnit("ana", "PIX").andExpect(status().isCreated());
        createUnit("ana", "PIX").andExpect(status().isOk());
        assertThat(asaas.pixRequests).singleElement()
                .satisfies(request -> assertThat(request.customerId()).isEqualTo("cus_b"));
        assertThat(asaas.pixRequests).hasSize(1);
        assertThat(asaas.cardRequests).isEmpty();
    }

    @Test
    void pixChargeIsBlockedUntilTheFiscalProfileIsRecorded() throws Exception {
        seedAcceptedConversation("ana", "terms-ana", "unit-ana", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));

        createUnit("ana", "PIX")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_DATA_REQUIRED"));

        assertThat(asaas.pixRequests).isEmpty();
        assertThat(fiscalProfiles.findByConversationId("conversation-ana")).isEmpty();
    }

    @Test
    void collectsOncePerOrderAndReusesTheSameAsaasCustomerForPixAndCard() throws Exception {
        seedAcceptedConversation("ana", "terms-ana", "unit-ana", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));

        submitFiscal("ana", "529.982.247-25", "Ana Souza")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECORDED"))
                .andExpect(jsonPath("$.taxIdMasked").value("529.***.***-25"));

        createUnit("ana", "PIX")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.billingType").value("PIX"));

        submitFiscal("ana", "52998224725", "Ana Souza")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALREADY_RECORDED"));

        seedAcceptedConversation("bia", "terms-bia", "unit-bia", "quarto", "DECOR_PINTURA",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        submitFiscal("bia", "52998224725", "Ana Souza")
                .andExpect(status().isCreated());
        createUnit("bia", "CARD")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.billingType").value("CREDIT_CARD"));

        assertThat(asaas.customerRequests).hasSize(2);
        assertThat(asaas.customerRequests).allSatisfy(request ->
                assertThat(request.taxId()).isEqualTo("52998224725"));
        assertThat(asaas.pixRequests).singleElement()
                .satisfies(request -> assertThat(request.customerId()).isEqualTo("cus_fiscal_1"));
        assertThat(asaas.cardRequests).singleElement()
                .satisfies(request -> assertThat(request.customerId()).isEqualTo("cus_fiscal_1"));
        assertThat(fiscalProfiles.findByConversationId("conversation-ana")).get()
                .satisfies(profile -> assertThat(profile.asaasCustomerId()).isEqualTo("cus_fiscal_1"));
    }

    @Test
    void jointChargeReusesTheSameTakerWithoutAskingAgain() throws Exception {
        seedAcceptedConversation("ana", "terms-sala", "unit-sala", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("ana", "terms-quarto", "unit-quarto", "quarto", "DECOR_PINTURA",
                NOW.minusSeconds(19), NOW.minusSeconds(9));

        submitFiscal("ana", "11.222.333/0001-81", "Urbana do Brasil Ltda")
                .andExpect(status().isCreated());

        ObjectNode request = objectMapper.createObjectNode();
        ArrayNode ids = request.putArray("termsPresentationIds");
        ids.add("terms-sala");
        ids.add("terms-quarto");
        request.put("method", "PIX");

        mvc.perform(post("/api/poc/payments/joint-charges/ana")
                        .header("Authorization", "Bearer " + POC_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalAmount").value(650.00));

        assertThat(asaas.customerRequests).hasSize(1);
        assertThat(asaas.pixRequests).singleElement()
                .satisfies(pix -> assertThat(pix.customerId()).isEqualTo("cus_fiscal_1"));
    }

    @Test
    void pixCheckoutRejectsReviewBindingChangedAfterProfileReadAndNeverChargesTheStaleCustomer()
            throws Exception {
        seedAcceptedConversation("ana", "terms-ana", "unit-ana", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 99999-8888")
                .andExpect(status().isCreated());

        switchBindingDuringNextPendingCheck("ana", "cus_fiscal_1", "cus_b");

        createUnit("ana", "PIX")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("PAYMENT_PROVIDER_UNAVAILABLE"));

        assertThat(asaas.pixRequests).isEmpty();
        assertThat(asaas.cardRequests).isEmpty();
        assertThat(asaas.phoneUpdates).isEmpty();
        assertThat(fiscalProfiles.findByConversationId("conversation-ana").orElseThrow()
                .asaasCustomerId()).isEqualTo("cus_b");
    }

    @Test
    void jointCheckoutRejectsReviewBindingChangedAfterProfileReadAndNeverChargesTheStaleCustomer()
            throws Exception {
        seedAcceptedConversation("ana", "terms-sala", "unit-sala", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));
        acceptedEvidence("ana", "terms-quarto", "unit-quarto", "quarto", "DECOR_PINTURA",
                NOW.minusSeconds(19), NOW.minusSeconds(9));
        submitFiscalWithPhone("ana", "52998224725", "Ana Souza", "(11) 99999-8888")
                .andExpect(status().isCreated());

        switchBindingDuringNextPendingCheck("ana", "cus_fiscal_1", "cus_b");
        ObjectNode request = objectMapper.createObjectNode();
        ArrayNode ids = request.putArray("termsPresentationIds");
        ids.add("terms-sala");
        ids.add("terms-quarto");
        request.put("method", "PIX");

        mvc.perform(post("/api/poc/payments/joint-charges/ana")
                        .header("Authorization", "Bearer " + POC_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(request)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("PAYMENT_PROVIDER_UNAVAILABLE"));

        assertThat(asaas.pixRequests).isEmpty();
        assertThat(asaas.cardRequests).isEmpty();
        assertThat(asaas.phoneUpdates).isEmpty();
        assertThat(fiscalProfiles.findByConversationId("conversation-ana").orElseThrow()
                .asaasCustomerId()).isEqualTo("cus_b");
    }

    private void switchBindingDuringNextPendingCheck(String alias, String oldCustomerId, String chosenCustomerId) {
        var stale = fiscalProfiles.findByConversationId("conversation-" + alias).orElseThrow();
        assertThat(stale.asaasCustomerId()).isEqualTo(oldCustomerId);
        Instant switchAt = Instant.now().plusSeconds(1);
        switchableFiscalProfiles.beforeNextPendingReview(() -> {
            assertThat(fiscalProfiles.reopenReview(stale.id(), oldCustomerId, switchAt)).isTrue();
            assertThat(fiscalProfiles.bindCustomer(stale.withAsaasCustomer(chosenCustomerId,
                    switchAt.plusSeconds(1)), true)).isTrue();
        });
    }

    @Test
    void invalidFiscalDataIsRejectedBeforeTheProvider() throws Exception {
        seedAcceptedConversation("ana", "terms-ana", "unit-ana", "sala", "DECOR_INTERIORES",
                NOW.minusSeconds(20), NOW.minusSeconds(10));

        submitFiscal("ana", "529.982.247-26", "Ana Souza")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_FISCAL_DATA"));

        assertThat(asaas.customerRequests).isEmpty();
        assertThat(fiscalProfiles.findByConversationId("conversation-ana")).isEmpty();
    }

    @Test
    void fiscalDataIsOnlyAcceptedAfterTheCurrentTermsAcceptance() throws Exception {
        ReceptionConversation conversation = conversations.save(
                ReceptionConversation.start("conversation-ana", "poc:ana", NOW));

        submitFiscal("ana", "52998224725", "Ana Souza")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("TERMS_NOT_ACCEPTED"));

        assertThat(conversation.termsStatus().name()).isEqualTo("NOT_PRESENTED");
        assertThat(asaas.customerRequests).isEmpty();
    }

    private ResultActions createUnit(String alias, String method) throws Exception {
        return mvc.perform(post("/api/poc/payments/unit-charges/" + alias)
                .queryParam("method", method)
                .header("Authorization", "Bearer " + POC_TOKEN));
    }

    private ResultActions submitFiscal(String alias, String taxId, String name) throws Exception {
        return submitFiscalWithPhone(alias, taxId, name, null);
    }

    private ResultActions submitFiscalWithPhone(String alias, String taxId, String name, String phone)
            throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("personType", taxId.replaceAll("\\D", "").length() == 14 ? "PJ" : "PF");
        body.put("name", name);
        body.put("taxId", taxId);
        body.put("email", "financeiro@example.com");
        if (phone != null) {
            body.put("phone", phone);
        }
        body.put("postalCode", "01310-000");
        body.put("street", "Av. Paulista");
        body.put("number", "150");
        body.put("complement", "Sala 201");
        body.put("district", "Bela Vista");
        body.put("city", "São Paulo");
        body.put("state", "SP");
        return mvc.perform(post("/api/poc/payments/fiscal-data/" + alias)
                .header("Authorization", "Bearer " + POC_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(body)));
    }

    private void seedAcceptedConversation(String alias, String presentationId, String unitId,
                                          String environment, String serviceType,
                                          Instant presentedAt, Instant acceptedAt) {
        ReceptionConversation conversation = conversations.save(ReceptionConversation.start(
                "conversation-" + alias, "poc:" + alias, NOW.minusSeconds(30)));
        conversation = conversations.save(conversation.bindContractingUnit(unitId, environment,
                "environment-message-" + unitId, NOW.minusSeconds(29)));
        conversation = conversations.save(conversation.selectService(serviceType,
                NOW.minusSeconds(28)));
        conversation = conversations.save(conversation.presentTerms(NOW.minusSeconds(27)));
        conversation = conversations.save(conversation.activateTermsConsent(presentationId,
                NOW.minusSeconds(26)));
        conversations.save(conversation.acceptTerms(NOW.minusSeconds(25)));
        acceptedEvidence(alias, presentationId, unitId, environment, serviceType, presentedAt,
                acceptedAt);
    }

    private TermsConsentAudit acceptedEvidence(String alias, String presentationId, String unitId,
                                               String environment, String serviceType,
                                               Instant presentedAt, Instant acceptedAt) {
        String contactId = "poc:" + alias;
        ReceptionConversation conversation = conversations.findByContactId(contactId).orElseThrow();
        TermsConsentAudit presented = new TermsConsentAudit(presentationId, conversation.id(),
                contactId, "turn-" + presentationId, unitId, environment,
                "environment-message-" + unitId, serviceType, termsUrl(serviceType), "v1",
                "invoke-" + presentationId, "outbound-" + presentationId, presentedAt, null, null,
                null, null, presentedAt, TermsConsentStatus.PRESENTED, conversation.version(), null);
        audits.savePresentationIfAbsent(presented);
        return audits.acceptIfPresented(presentationId, "acceptance-event-" + presentationId,
                "acceptance-message-" + presentationId, "Aceito os termos",
                conversation.version(), acceptedAt);
    }

    private static String termsUrl(String serviceType) {
        return "https://fixtures.urbana.local/terms/"
                + serviceType.toLowerCase().replace('_', '-');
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
        @Primary
        SwitchableFiscalProfileGateway switchableFiscalProfileGateway(
                br.com.urbana.connect.infrastructure.persistence.mongodb.payment.SpringDataFiscalProfileRepository repository) {
            return new SwitchableFiscalProfileGateway(
                    new br.com.urbana.connect.infrastructure.persistence.mongodb.payment.MongoFiscalProfileGateway(repository));
        }
    }

    static final class SwitchableFiscalProfileGateway implements FiscalProfileGateway {
        private final FiscalProfileGateway delegate;
        private Runnable beforeNextPendingReview = () -> { };

        SwitchableFiscalProfileGateway(FiscalProfileGateway delegate) {
            this.delegate = delegate;
        }

        void beforeNextPendingReview(Runnable action) {
            this.beforeNextPendingReview = action;
        }

        void reset() {
            this.beforeNextPendingReview = () -> { };
        }

        @Override
        public java.util.Optional<br.com.urbana.connect.domain.payment.model.FiscalProfile> findByConversationId(
                String conversationId) {
            return delegate.findByConversationId(conversationId);
        }

        @Override
        public br.com.urbana.connect.domain.payment.model.FiscalProfile save(
                br.com.urbana.connect.domain.payment.model.FiscalProfile profile) {
            return delegate.save(profile);
        }

        @Override
        public boolean updatePhone(String profileId, String phone, Instant now) {
            return delegate.updatePhone(profileId, phone, now);
        }

        @Override
        public void flagReview(String id) {
            delegate.flagReview(id);
        }

        @Override
        public java.util.Optional<br.com.urbana.connect.domain.payment.model.FiscalProfile> findPendingReview(String id) {
            return delegate.findPendingReview(id);
        }

        @Override
        public boolean pendingReview(String id) {
            Runnable action = beforeNextPendingReview;
            beforeNextPendingReview = () -> { };
            action.run();
            return delegate.pendingReview(id);
        }

        @Override
        public boolean reviewedByFinance(String id) {
            return delegate.reviewedByFinance(id);
        }

        @Override
        public java.util.Optional<br.com.urbana.connect.domain.payment.model.FiscalProfile> findReviewedByFinance(String id) {
            return delegate.findReviewedByFinance(id);
        }

        @Override
        public java.util.List<br.com.urbana.connect.domain.payment.model.FiscalProfile> pendingReviews() {
            return delegate.pendingReviews();
        }

        @Override
        public boolean reopenReview(String id, String expectedCustomerId, Instant now) {
            return delegate.reopenReview(id, expectedCustomerId, now);
        }

        @Override
        public boolean bindCustomer(
                br.com.urbana.connect.domain.payment.model.FiscalProfile profile, boolean reviewed) {
            return delegate.bindCustomer(profile, reviewed);
        }
    }

    static final class FakeAsaasPaymentGateway implements AsaasPaymentGateway {
        private final List<AsaasCustomerRequest> customerRequests = new ArrayList<>();
        private final Map<String, AsaasCustomer> customers = new LinkedHashMap<>();
        private final List<PixChargeRequest> pixRequests = new ArrayList<>();
        private final List<HostedCardCheckoutRequest> cardRequests = new ArrayList<>();
        private final List<String> boundLookups = new ArrayList<>();
        private final List<PhoneUpdate> phoneUpdates = new ArrayList<>();
        private int sequence;
        private boolean ambiguous;

        record PhoneUpdate(String customerId, String phone) {}

        @Override
        public List<String> matchingCustomerIds(String taxId) {
            return List.of("cus_a", "cus_b");
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public AsaasCustomer ensureCustomer(AsaasCustomerRequest request) {
            if (ambiguous) {
                throw new br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException("duplicate");
            }
            customerRequests.add(request);
            return customers.computeIfAbsent(request.taxId(), taxId -> {
                sequence++;
                return new AsaasCustomer("cus_fiscal_" + sequence, request.name(), taxId);
            });
        }

        @Override
        public AsaasCustomer reconcileBoundCustomer(String customerId, AsaasCustomerRequest request) {
            boundLookups.add(customerId);
            if (ambiguous) {
                throw new br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException("duplicate");
            }
            AsaasCustomer bound = customers.get(request.taxId());
            if (bound == null || !customerId.equals(bound.customerId())) {
                throw new br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException(
                        "bound customer differs");
            }
            if (request.phone() != null) {
                phoneUpdates.add(new PhoneUpdate(customerId, request.phone()));
            }
            return bound;
        }

        @Override
        public void reconcileCustomerPhone(String customerId, String phone) {
            if (phone != null) {
                phoneUpdates.add(new PhoneUpdate(customerId, phone));
            }
        }

        @Override
        public AsaasPixCharge createPixCharge(PixChargeRequest request) {
            pixRequests.add(request);
            sequence++;
            String providerId = "pay_pix_" + sequence;
            return new AsaasPixCharge(providerId, "PENDING",
                    "https://sandbox.asaas.com/i/" + providerId, "000201PIX", "encoded-image",
                    Instant.parse("2026-11-30T23:59:59Z"));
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

        void reset() {
            ambiguous = false;
            customerRequests.clear();
            customers.clear();
            pixRequests.clear();
            cardRequests.clear();
            boundLookups.clear();
            phoneUpdates.clear();
            sequence = 0;
        }
    }
}
