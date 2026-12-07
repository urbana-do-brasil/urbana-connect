package br.com.urbana.connect.application.minorsconsent;

import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentDecision;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.BriefingRetentionDocument;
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
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end seam for the minors consent slice. The page is private by an
 * unguessable locator, acceptance is stored apart from the general terms, and
 * Mongo is the only external dependency. No provider, WhatsApp or e-mail call
 * is made.
 */
@SpringBootTest(properties = {
        "management.health.mail.enabled=false",
        "urbana.minors-consent.internal-token=minors-internal-test-token",
        "urbana.minors-consent.token-ttl=1d",
        "urbana.minors-consent.page-base-url=https://homolog.example"
})
@AutoConfigureMockMvc
@Testcontainers
class MinorConsentIntegrationTest {
    private static final Instant START = Instant.parse("2026-11-29T12:00:00Z");
    private static final String INTERNAL_TOKEN = "minors-internal-test-token";
    private static final String CONTACT_ID = "contact-minor-1";
    private static final String CONVERSATION_ID = "conversation-minor-1";
    private static final String UNIT = "unit-minor-1";
    private static final String SERVICE = "DECOR_INTERIORES";
    private static final String ENVIRONMENT = "quarto";
    private static final long ORDER_REVISION = 7L;
    private static final String VALID_CPF = "52998224725";
    private static final String FORMATTED_CPF = "529.982.247-25";
    private static final String BIRTH_DATE = "2015-05-04";

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvpconsent"));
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
    private ContractingOrderGateway orders;

    @Autowired
    private MinorConsentGate gate;

    @Autowired
    private MutableClock clock;

    @BeforeEach
    void resetState() {
        for (String collection : new String[]{"reception_conversations", "reception_contracting_orders", "briefing_retention_dispositions",
                "minor_consent_requests", "minor_consent_acceptances"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        clock.set(START);
    }

    @Test
    void opensPrivateConsentForASingleOrderItemBeforeGeneralTerms() throws Exception {
        conversations.save(ReceptionConversation.start(CONVERSATION_ID, CONTACT_ID, START));
        ContractingOrder order = orders.save(ContractingOrder.open("order-minor-1", CONVERSATION_ID, CONTACT_ID, START)
                .addItem("item-minor-1", SERVICE, "Decor Interiores", ENVIRONMENT, "message-room", UNIT,
                        new BigDecimal("400.00"), START.plusSeconds(1)));

        JsonNode opened = openRequest(CONTACT_ID, CONVERSATION_ID, order.revision());

        assertThat(opened.path("contractingUnitId").asText()).isEqualTo(UNIT);
        assertThat(opened.path("orderRevision").asLong()).isEqualTo(order.revision());
        mvc.perform(get(opened.path("pagePath").asText())).andExpect(status().isOk());

        orders.saveExpected(order.addItem("item-minor-2", SERVICE, "Decor Interiores", "sala",
                "message-living-room", "unit-minor-2", new BigDecimal("400.00"), START.plusSeconds(2)),
                order.version());

        mvc.perform(get(opened.path("pagePath").asText())).andExpect(status().isGone());
        accept(opened.path("token").asText(), opened.path("termsVersion").asText(),
                opened.path("termsHash").asText(), VALID_CPF, BIRTH_DATE, true)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_REVISION"));
    }

    @Test
    void checksTheOrderRevisionAndRequiresAnIdentifiedUnitForMultipleItems() throws Exception {
        ReceptionConversation conversation = conversations.save(
                ReceptionConversation.start(CONVERSATION_ID, CONTACT_ID, START));
        ContractingOrder order = orders.save(ContractingOrder.open("order-minor-1", CONVERSATION_ID, CONTACT_ID, START)
                .addItem("item-minor-1", SERVICE, "Decor Interiores", ENVIRONMENT, "message-room", UNIT,
                        new BigDecimal("400.00"), START.plusSeconds(1))
                .addItem("item-minor-2", SERVICE, "Decor Interiores", "sala", "message-living-room", "unit-minor-2",
                        new BigDecimal("400.00"), START.plusSeconds(2)));

        mvc.perform(post("/internal/minors-consent/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(openBody(CONTACT_ID, CONVERSATION_ID, order.revision() - 1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_REVISION"));
        mvc.perform(post("/internal/minors-consent/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(openBody(CONTACT_ID, CONVERSATION_ID, order.revision())))
                .andExpect(status().isBadRequest());
        conversations.save(conversation.bindContractingUnit(
                "unit-minor-2", "sala", "message-living-room", START.plusSeconds(3)));

        JsonNode opened = openRequest(CONTACT_ID, CONVERSATION_ID, order.revision());
        assertThat(opened.path("contractingUnitId").asText()).isEqualTo("unit-minor-2");
    }

    @Test
    void privatePageAndApiRecordTheSeparateAcceptanceWithDigitsOnly() throws Exception {
        seedConversation(CONTACT_ID, CONVERSATION_ID, UNIT);
        JsonNode opened = openRequest(CONTACT_ID, CONVERSATION_ID, ORDER_REVISION);
        String token = opened.path("token").asText();
        String requestId = opened.path("requestId").asText();
        String termsVersion = opened.path("termsVersion").asText();
        String termsHash = opened.path("termsHash").asText();

        assertThat(opened.path("pagePath").asText()).isEqualTo("/consentimento-menores/" + token);
        assertThat(opened.path("pageUrl").asText())
                .isEqualTo("https://homolog.example/consentimento-menores/" + token);
        assertThat(opened.path("requestRevision").asLong()).isEqualTo(1);
        assertThat(termsHash).hasSize(64).matches("[0-9a-f]{64}");

        Map<String, Object> requestDocument = mongoTemplate.findOne(
                Query.query(Criteria.where("_id").is(requestId)), Map.class, "minor_consent_requests");
        assertThat(requestDocument).isNotNull();
        assertThat(requestDocument.get("tokenHash")).isEqualTo(sha256(token));
        assertThat(requestDocument).doesNotContainKey("token");
        assertThat(String.valueOf(requestDocument.get("guardianCpf"))).isEqualTo("null");

        mvc.perform(get("/consentimento-menores/" + token))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Robots-Tag", "noindex"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(content().string(containsString("Termo de Consentimento Informado")))
                .andExpect(content().string(containsString("juridico@urbanadobrasil.com")))
                .andExpect(content().string(containsString("(83) 98213-9699")))
                .andExpect(content().string(containsString("três meses")))
                .andExpect(content().string(containsString("000.000.000-00")))
                .andExpect(content().string(containsString("11 dígitos")));

        mvc.perform(get("/consentimento-menores/" + token + "/api/state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.contractingUnitId").value(UNIT))
                .andExpect(jsonPath("$.serviceType").value(SERVICE))
                .andExpect(jsonPath("$.environmentLabel").value(ENVIRONMENT))
                .andExpect(jsonPath("$.orderRevision").value(ORDER_REVISION))
                .andExpect(jsonPath("$.requestRevision").value(1))
                .andExpect(jsonPath("$.termsVersion").value(termsVersion))
                .andExpect(jsonPath("$.termsHash").value(termsHash))
                .andExpect(jsonPath("$.officialEmail").value("juridico@urbanadobrasil.com"))
                .andExpect(jsonPath("$.officialPhone").value("(83) 98213-9699"))
                .andExpect(jsonPath("$.declarationText").isNotEmpty());

        mvc.perform(post("/consentimento-menores/" + token + "/api/acceptance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(acceptanceBody(token, termsVersion, termsHash, FORMATTED_CPF, BIRTH_DATE, true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.contractingUnitId").value(UNIT))
                .andExpect(jsonPath("$.orderRevision").value(ORDER_REVISION))
                .andExpect(jsonPath("$.requestRevision").value(1))
                .andExpect(jsonPath("$.termsVersion").value(termsVersion))
                .andExpect(jsonPath("$.termsHash").value(termsHash))
                .andExpect(jsonPath("$.cpfMasked").value("***.***.***-25"))
                .andExpect(content().string(not(containsString(VALID_CPF))));

        Map<String, Object> acceptanceDocument = mongoTemplate.findOne(
                Query.query(Criteria.where("requestId").is(requestId)), Map.class,
                "minor_consent_acceptances");
        assertThat(acceptanceDocument).isNotNull();
        assertThat(acceptanceDocument.get("guardianCpf")).isEqualTo(VALID_CPF);
        assertThat(String.valueOf(acceptanceDocument.get("guardianCpf"))).doesNotContain(".");
        assertThat(acceptanceDocument.get("termsHash")).isEqualTo(termsHash);
        assertThat(String.valueOf(acceptanceDocument.get("contractingUnitId"))).isEqualTo(UNIT);
        assertThat(String.valueOf(acceptanceDocument.get("orderRevision"))).isEqualTo("7");

        MinorConsentDecision decision = gate.requireAccepted(UNIT, ORDER_REVISION);
        assertThat(decision.acceptanceId()).isNotEmpty();
        assertThat(decision.maskedCpf()).isEqualTo("***.***.***-25");
        assertThatThrownBy(() -> gate.requireAccepted(UNIT, ORDER_REVISION + 1))
                .isInstanceOf(MinorConsentException.class)
                .extracting(failure -> ((MinorConsentException) failure).code())
                .isEqualTo(MinorConsentException.Code.STALE_REVISION);

        mvc.perform(get("/consentimento-menores/" + token))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Consentimento registrado")))
                .andExpect(content().string(containsString("***.***.***-25")))
                .andExpect(content().string(not(containsString(VALID_CPF))));
    }

    @Test
    void wrongTermsInvalidCpfAdultChildAndMissingDeclarationNeverCreateAcceptance() throws Exception {
        seedConversation(CONTACT_ID, CONVERSATION_ID, UNIT);
        JsonNode opened = openRequest(CONTACT_ID, CONVERSATION_ID, ORDER_REVISION);
        String token = opened.path("token").asText();
        String termsVersion = opened.path("termsVersion").asText();
        String termsHash = opened.path("termsHash").asText();

        mvc.perform(post("/consentimento-menores/" + token + "/api/acceptance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(acceptanceBody(token, termsVersion, "0".repeat(64), FORMATTED_CPF,
                                BIRTH_DATE, true)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TERMS_STALE"));

        mvc.perform(post("/consentimento-menores/" + token + "/api/acceptance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(acceptanceBody(token, termsVersion, termsHash, "529.982.247-24",
                                BIRTH_DATE, true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID"));

        mvc.perform(post("/consentimento-menores/" + token + "/api/acceptance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(acceptanceBody(token, termsVersion, termsHash, FORMATTED_CPF,
                                "2000-01-01", true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID"));

        mvc.perform(post("/consentimento-menores/" + token + "/api/acceptance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(acceptanceBody(token, termsVersion, termsHash, FORMATTED_CPF,
                                BIRTH_DATE, false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID"));

        assertThat(mongoTemplate.count(new Query(), "minor_consent_acceptances")).isZero();
    }

    @Test
    void expiredAndReissuedLinksFailClosedAndKeepOnlyOneDurableRequest() throws Exception {
        seedConversation(CONTACT_ID, CONVERSATION_ID, UNIT);
        String firstToken = openRequest(CONTACT_ID, CONVERSATION_ID, ORDER_REVISION).path("token").asText();

        clock.advance(Duration.ofDays(2));
        mvc.perform(get("/consentimento-menores/" + firstToken))
                .andExpect(status().isGone());
        mvc.perform(get("/consentimento-menores/" + firstToken + "/api/state"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("UNAVAILABLE"));

        JsonNode reissued = openRequest(CONTACT_ID, CONVERSATION_ID, ORDER_REVISION);
        String secondToken = reissued.path("token").asText();
        assertThat(secondToken).isNotEqualTo(firstToken);
        assertThat(reissued.path("requestRevision").asLong()).isEqualTo(2);

        mvc.perform(get("/consentimento-menores/" + firstToken))
                .andExpect(status().isNotFound());
        mvc.perform(get("/consentimento-menores/" + secondToken))
                .andExpect(status().isOk());
        assertThat(mongoTemplate.count(new Query(), "minor_consent_requests")).isEqualTo(1);
    }

    @Test
    void aNewOrderRevisionRequiresFreshAcceptanceForTheSameUnit() throws Exception {
        seedConversation(CONTACT_ID, CONVERSATION_ID, UNIT);
        JsonNode first = openRequest(CONTACT_ID, CONVERSATION_ID, ORDER_REVISION);
        accept(first.path("token").asText(), first.path("termsVersion").asText(),
                first.path("termsHash").asText(), FORMATTED_CPF, BIRTH_DATE, true)
                .andExpect(status().isOk());

        JsonNode second = openRequest(CONTACT_ID, CONVERSATION_ID, ORDER_REVISION + 1);
        assertThat(second.path("token").asText()).isNotEqualTo(first.path("token").asText());
        assertThatThrownBy(() -> gate.requireAccepted(UNIT, ORDER_REVISION + 1))
                .isInstanceOf(MinorConsentException.class)
                .extracting(failure -> ((MinorConsentException) failure).code())
                .isEqualTo(MinorConsentException.Code.STALE_REVISION);

        accept(second.path("token").asText(), second.path("termsVersion").asText(),
                second.path("termsHash").asText(), FORMATTED_CPF, BIRTH_DATE, true)
                .andExpect(status().isOk());
        assertThat(gate.requireAccepted(UNIT, ORDER_REVISION + 1).orderRevision())
                .isEqualTo(ORDER_REVISION + 1);
        assertThat(mongoTemplate.count(new Query(), "minor_consent_acceptances")).isEqualTo(2);
    }

    @Test
    void aDisposalTombstoneBlocksThePageAcceptanceRequestAndGate() throws Exception {
        String unit = "unit-minor-disposed";
        String conversationId = "conversation-minor-disposed";
        seedConversation(CONTACT_ID, conversationId, unit);
        JsonNode opened = openRequest(CONTACT_ID, conversationId, ORDER_REVISION);
        String token = opened.path("token").asText();
        String termsVersion = opened.path("termsVersion").asText();
        String termsHash = opened.path("termsHash").asText();
        storeDisposedTombstone(unit);

        mvc.perform(get("/consentimento-menores/" + token))
                .andExpect(status().isGone());
        mvc.perform(get("/consentimento-menores/" + token + "/api/state"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("UNAVAILABLE"));
        accept(token, termsVersion, termsHash, FORMATTED_CPF, BIRTH_DATE, true)
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("UNAVAILABLE"));
        assertThat(mongoTemplate.count(new Query(), "minor_consent_acceptances")).isZero();

        mvc.perform(post("/internal/minors-consent/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(openBody(CONTACT_ID, conversationId, ORDER_REVISION)))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("UNAVAILABLE"));

        assertThatThrownBy(() -> gate.requireAccepted(unit, ORDER_REVISION))
                .isInstanceOf(MinorConsentException.class)
                .extracting(failure -> ((MinorConsentException) failure).code())
                .isEqualTo(MinorConsentException.Code.PURGED);
    }

    @Test
    void theInternalRequestNeedsItsOwnCredentialAndAMatchingConversation() throws Exception {
        seedConversation(CONTACT_ID, CONVERSATION_ID, UNIT);

        mvc.perform(post("/internal/minors-consent/requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(openBody(CONTACT_ID, CONVERSATION_ID, ORDER_REVISION)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/minors-consent/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(openBody(CONTACT_ID, CONVERSATION_ID, ORDER_REVISION)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/minors-consent/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(openBody(CONTACT_ID, "another-conversation", ORDER_REVISION)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/internal/minors-consent/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(openBody("unknown-contact", CONVERSATION_ID, ORDER_REVISION)))
                .andExpect(status().isNotFound());
    }

    private JsonNode openRequest(String contactId, String conversationId, long orderRevision)
            throws Exception {
        MvcResult result = mvc.perform(post("/internal/minors-consent/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(openBody(contactId, conversationId, orderRevision)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private ResultActions accept(String token, String termsVersion, String termsHash,
                                 String cpf, String birthDate, boolean declaration) throws Exception {
        return mvc.perform(post("/consentimento-menores/" + token + "/api/acceptance")
                .contentType(MediaType.APPLICATION_JSON)
                .content(acceptanceBody(token, termsVersion, termsHash, cpf, birthDate, declaration)));
    }

    private String openBody(String contactId, String conversationId, long orderRevision)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contactId", contactId);
        body.put("conversationId", conversationId);
        body.put("orderRevision", orderRevision);
        return objectMapper.writeValueAsString(body);
    }

    private String acceptanceBody(String token, String termsVersion, String termsHash, String cpf,
                                  String birthDate, boolean declaration) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("verificationCode", br.com.urbana.connect.application.security.PrivateLinkCode
                 .issue("private-link-test-fixture", token));
        body.put("guardianName", "Ana Responsável");
        body.put("guardianCpf", cpf);
        body.put("guardianAddress", "Rua das Flores, 10, João Pessoa/PB");
        body.put("guardianContact", "(83) 98800-0000");
        body.put("guardianEmail", "ana.responsavel@example.com");
        body.put("childName", "Bia");
        body.put("childBirthDate", birthDate);
        body.put("declarationAccepted", declaration);
        body.put("termsVersion", termsVersion);
        body.put("termsHash", termsHash);
        return objectMapper.writeValueAsString(body);
    }

    private void seedConversation(String contactId, String conversationId, String unit)
            throws Exception {
        ReceptionConversation conversation = ReceptionConversation.start(conversationId, contactId, START);
        conversation = conversations.save(conversation);
        conversation = conversations.save(conversation.bindContractingUnit(unit, ENVIRONMENT,
                "message-environment-" + unit, START.plusSeconds(1)));
        conversations.save(conversation.selectService(SERVICE, START.plusSeconds(2)));
    }

    private void storeDisposedTombstone(String unit) {
        BriefingRetentionDocument document = new BriefingRetentionDocument();
        document.setId("retention:" + unit);
        document.setBriefingId("briefing:" + unit);
        document.setChargeId("charge:" + unit);
        document.setContractingUnitId(unit);
        document.setStatus(BriefingRetention.DISPOSED);
        document.setRetentionBasis(BriefingRetention.BASIS_NONE);
        document.setCancellationStatus(BriefingRetention.CANCELLATION_NONE);
        document.setHoldActive(false);
        document.setDisposalStartedBy("retention-ops");
        document.setDisposalStartedAt(START.plusSeconds(10));
        document.setDisposalReason("test disposal");
        document.setDisposedBy("retention-ops");
        document.setDisposedAt(START.plusSeconds(20));
        document.setCreatedAt(START);
        document.setUpdatedAt(START.plusSeconds(20));
        document.setVersion(2);
        mongoTemplate.insert(document);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfiguration {
        @Bean
        @Primary
        MutableClock minorConsentTestClock() {
            return new MutableClock(START);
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

        void advance(Duration duration) {
            this.instant = this.instant.plus(duration);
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
}
