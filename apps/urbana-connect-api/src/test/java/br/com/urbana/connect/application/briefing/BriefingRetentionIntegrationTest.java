package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.reception.TestTermsDocuments;
import br.com.urbana.connect.application.reception.TermsDocumentPolicy;
import br.com.urbana.connect.application.conversation.ConversationFlowService;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.BriefingAttachmentDocument;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.BriefingDraftDocument;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T10 public API seam. The assigned architect records the real delivery date;
 * support expiry, definitive cancellation, holds, operations approval and the
 * expunge itself are exercised through HTTP. Mongo is isolated, attachment
 * files live in a temporary directory and the clock is simulated. No real
 * customer data, backup mount or provider is touched.
 */
@SpringBootTest(properties = {
        "management.health.mail.enabled=false",
        "urbana.payments.asaas.enabled=true",
        "urbana.payments.asaas.transport=fake",
        "urbana.payments.asaas.customer-id=cus_test_sandbox",
        "urbana.payments.asaas.api-key=test-api-key-not-used",
        "urbana.payments.asaas.webhook-token=test-webhook-token-0123456789abcdef",
        "whatsapp.webhook.verify-token=test-subscribe-verify-token",
        "whatsapp.webhook.app-secret=test-meta-app-secret-0123456789abcdef",
        "urbana.briefing.challenge-ttl=10m",
        "urbana.briefing.session-ttl=3650d",
        "urbana.briefing.max-attempts=3",
        "urbana.briefing.max-photo-bytes=4096",
        "urbana.briefing.max-video-bytes=4096",
        "urbana.briefing.default-architect-id=arch-demo",
        "urbana.briefing.architect.mode=local-simulated",
        "urbana.briefing.architect.principals[0].id=arch-demo",
        "urbana.briefing.architect.principals[0].token=arch-demo-token",
        "urbana.briefing.architect.principals[1].id=arch-other",
        "urbana.briefing.architect.principals[1].token=arch-other-token",
        "urbana.briefing.retention.operations-enabled=true",
        "urbana.briefing.retention.operations-token=retention-operations-token",
        "urbana.briefing.retention.operations-principal-id=retention-ops-test",
        "urbana.briefing.retention.scheduler-enabled=false",
        "operator.panel.api-token=operator-secret-not-for-briefing"
})
@AutoConfigureMockMvc
@Testcontainers
class BriefingRetentionIntegrationTest {
    private static final Instant START = Instant.parse("2026-11-19T12:00:00Z");
    private static final String TERMS_URL = "https://fixtures.urbana.local/terms/decor-interiores";
    private static final String CUSTOMER_PHONE = "5511999999999";
    private static final String OTHER_PHONE = "5511888888888";
    private static final String ARCHITECT_TOKEN = "arch-demo-token";
    private static final String OTHER_ARCHITECT_TOKEN = "arch-other-token";
    private static final String OPERATIONS_TOKEN = "retention-operations-token";
    private static final String APP_SECRET = "test-meta-app-secret-0123456789abcdef";

    private static final Path STORAGE;
    static {
        try {
            STORAGE = Files.createTempDirectory("urbana-briefing-retention-test-");
        } catch (IOException failure) {
            throw new IllegalStateException("unable to create briefing test storage", failure);
        }
    }

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp79"));
        registry.add("urbana.briefing.storage-dir", STORAGE::toString);
    }

    @AfterAll
    static void removeStorage() throws IOException {
        try (var paths = Files.walk(STORAGE)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best-effort cleanup of the isolated test directory
                }
            });
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private PaymentChargeGateway charges;

    @Autowired
    private JointChargeGateway jointCharges;

    @Autowired
    private TermsConsentAuditGateway termsAudits;

    @Autowired
    private BriefingAttachmentGateway briefingAttachments;

    @Autowired
    private ChannelAddressGateway addresses;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private MutableClock clock;

    @MockitoBean
    private WhatsAppMessageGateway whatsapp;

    @MockitoBean
    private ConversationFlowService conversationFlowService;

    @BeforeEach
    void resetState() throws IOException {
        for (String collection : new String[]{"payment_charges", "joint_charges", "briefing_drafts",
                "briefing_attachments", "briefing_access_challenges", "briefing_access_sessions",
                "briefing_retention_dispositions", "reception_terms_consent_audits"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        clock.set(START);
        ((MemoryAddresses) addresses).clear();
        clearStorage();
    }

    @Test
    void assignedArchitectRecordsTheActualDeliveryAndCalendarMonthsAreCalculated() throws Exception {
        String token = "delivery-token";
        releasedCharge("poc:ana", "unit-delivery", token);
        Cookie browser = verifiedBrowser(token);
        String briefingId = approvedBriefing(token, browser, "Sala");

        String draftToken = "delivery-draft-token";
        releasedCharge("poc:ana", "unit-delivery-draft", draftToken);
        Cookie draftBrowser = verifiedBrowser(draftToken);
        saveDraft(draftToken, draftBrowser, "Cozinha", 3, 4, null);
        String draftBriefingId = objectMapper.readTree(mvc.perform(get(briefingPath(draftToken)
                        + "/api/session").cookie(draftBrowser))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("briefingId").asText();
        deliveryAs(ARCHITECT_TOKEN, draftBriefingId, "2026-11-19")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RETENTION_NOT_ELIGIBLE"));

        mvc.perform(post("/api/briefing/architect/" + briefingId + "/delivery")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryDate\":\"2026-11-19\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("PRINCIPAL_REQUIRED"));
        deliveryAs(OTHER_ARCHITECT_TOKEN, briefingId, "2026-11-19")
                .andExpect(status().isNotFound());
        deliveryAs(OPERATIONS_TOKEN, briefingId, "2026-11-19")
                .andExpect(status().isUnauthorized());

        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-20")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("RETENTION_INVALID"));
        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-18")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("RETENTION_INVALID"));

        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-19")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryDate").value("2026-11-19"))
                .andExpect(jsonPath("$.supportEndsOn").value("2027-02-19"))
                .andExpect(jsonPath("$.retentionStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.duplicate").value(false));

        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-19")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supportEndsOn").value("2027-02-19"))
                .andExpect(jsonPath("$.duplicate").value(true));

        clock.set(Instant.parse("2026-11-22T12:00:00Z"));
        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-21")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RETENTION_DELIVERY_CONFLICT"));

        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryDate").value("2026-11-19"))
                .andExpect(jsonPath("$.supportEndsOn").value("2027-02-19"))
                .andExpect(jsonPath("$.retentionStatus").value("ACTIVE"));

        assertThat(context.containsBean("retentionDisposalScheduler"))
                .as("the destructive scheduler is default-off and is not created by this context")
                .isFalse();
    }

    @Test
    void expiryUsesCalendarMonthsAndOnlyPurgesWhenTheExactDateArrives() throws Exception {
        String token = "expiry-token";
        PaymentCharge charge = releasedCharge("poc:ana", "unit-expiry", token);
        acceptedTerms("unit-expiry");
        var consent = new org.bson.Document("_id", "consent-expiry")
                .append("requestId", "request-expiry").append("contractingUnitId", "unit-expiry")
                .append("termsVersion", "v1").append("acceptedAt", java.util.Date.from(START))
                .append("guardianName", "Responsável fictício").append("childName", "Menor fictício");
        var request = new org.bson.Document("_id", "request-expiry")
                .append("contractingUnitId", "unit-expiry").append("tokenHash", "fixture-hash");
        mongoTemplate.getCollection("minor_consent_acceptances").insertOne(consent);
        mongoTemplate.getCollection("minor_consent_requests").insertOne(request);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, "segredo do cliente");
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        upload(token, browser, "VIDEO", "sala.mp4", "video/mp4", mp4());
        String briefingId = briefingId(submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        reviewWithFields(briefingId, "APPROVED", List.of(), List.of())
                .andExpect(status().isOk());
        List<String> storageKeys = mongoTemplate.find(Query.query(
                        Criteria.where("briefingId").is(briefingId)),
                        BriefingAttachmentDocument.class).stream()
                .map(BriefingAttachmentDocument::getStorageKey)
                .toList();
        assertThat(storageKeys).hasSize(2);

        clock.set(Instant.parse("2027-01-31T12:00:00Z"));
        deliveryAs(ARCHITECT_TOKEN, briefingId, "2027-01-31")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supportEndsOn").value("2027-04-30"));

        mvc.perform(get("/api/briefing/retention/operations"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("RETENTION_PRINCIPAL_REQUIRED"));
        mvc.perform(get("/api/briefing/retention/operations")
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/briefing/retention/operations")
                        .header("Authorization", "Bearer " + OPERATIONS_TOKEN))
                .andExpect(status().isOk());

        JsonNode before = operationsList();
        assertThat(before.path("operations").get(0).path("supportEndsOn").asText())
                .isEqualTo("2027-04-30");
        assertThat(before.path("operations").get(0).path("eligibleNow").asBoolean()).isFalse();
        assertThat(texts(before.path("operations").get(0).path("blockingReasons")))
                .containsExactly("SUPPORT_PERIOD_NOT_FINISHED");

        clock.set(Instant.parse("2027-04-29T23:59:59Z"));
        purge(briefingId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RETENTION_NOT_ELIGIBLE"))
                .andExpect(jsonPath("$.blockingReasons", hasItem("SUPPORT_PERIOD_NOT_FINISHED")));

        clock.set(Instant.parse("2027-04-30T00:00:00Z"));
        JsonNode due = operationsList();
        assertThat(due.path("operations").get(0).path("eligibleNow").asBoolean()).isTrue();
        assertThat(texts(due.path("operations").get(0).path("blockingReasons"))).isEmpty();

        purge(briefingId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISPOSED"))
                .andExpect(jsonPath("$.disposedAt").isNotEmpty());

        assertThat(chargeExists(charge.id())).isTrue();
        assertThat(charges.findById(charge.id()).orElseThrow().released()).isTrue();
        TermsConsentAudit audit = termsAudits.findByPresentationId("terms-unit-expiry").orElseThrow();
        assertThat(audit.status()).isEqualTo(TermsConsentStatus.ACCEPTED);
        assertThat(audit.acceptanceTextExact()).isEqualTo("Aceito os termos");

        assertThat(draftExists(briefingId)).isFalse();
        assertThat(mongoTemplate.findById("consent-expiry", org.bson.Document.class,
                "minor_consent_acceptances")).isNull();
        assertThat(mongoTemplate.findById("request-expiry", org.bson.Document.class,
                "minor_consent_requests")).isNull();
        var evidence = mongoTemplate.findById("consent-expiry", org.bson.Document.class,
                "minor_consent_acceptance_evidence");
        assertThat(evidence).containsOnlyKeys("_id", "contractingUnitId", "termsVersion", "acceptedAt")
                .containsEntry("contractingUnitId", "unit-expiry").containsEntry("termsVersion", "v1");
        assertThat(attachmentCount(briefingId)).isZero();
        assertThat(storageKeys).allSatisfy(key -> assertThat(Files.exists(STORAGE.resolve(key))).isFalse());
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isNotFound());
        verifyNoInteractions(conversationFlowService, whatsapp);
    }

    @Test
    void cancellationUnderReviewNeverExpungesAndOnlyAnAuthorizedDefinitiveDecisionDoes() throws Exception {
        String token = "cancellation-token";
        releasedCharge("poc:ana", "unit-cancellation", token);
        Cookie browser = verifiedBrowser(token);
        String briefingId = approvedBriefing(token, browser, "Sala");

        requestCancellation(briefingId, "Cliente pediu cancelamento; análise em andamento.")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.cancellationStatus").value("UNDER_REVIEW"))
                .andExpect(jsonPath("$.blockingReasons", hasItem("CANCELLATION_UNDER_REVIEW")));

        clock.set(Instant.parse("2027-11-19T12:00:00Z"));
        JsonNode reviewing = operationsList();
        assertThat(reviewing.path("operations").get(0).path("eligibleNow").asBoolean()).isFalse();
        assertThat(texts(reviewing.path("operations").get(0).path("blockingReasons")))
                .contains("CANCELLATION_UNDER_REVIEW");
        purge(briefingId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RETENTION_NOT_ELIGIBLE"))
                .andExpect(jsonPath("$.blockingReasons", hasItem("CANCELLATION_UNDER_REVIEW")));
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));

        decideCancellation(briefingId, "REJECTED", "Análise concluída: cancelamento não autorizado.")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.cancellationStatus").value("REJECTED"));
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk());

        requestCancellation(briefingId, "Cliente reabriu o pedido com a operação.")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancellationStatus").value("UNDER_REVIEW"));
        decideCancellation(briefingId, "DEFINITIVE", "Cancelamento definitivo autorizado sem entrega.")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISPOSED"))
                .andExpect(jsonPath("$.cancellationStatus").value("DEFINITIVE"))
                .andExpect(jsonPath("$.disposedAt").isNotEmpty());

        assertThat(draftExists(briefingId)).isFalse();
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isNotFound());
    }

    @Test
    void anActiveJustifiedHoldBlocksExpiryAndIsNeverSilentlyOverridden() throws Exception {
        String token = "hold-token";
        releasedCharge("poc:ana", "unit-hold", token);
        Cookie browser = verifiedBrowser(token);
        String briefingId = approvedBriefing(token, browser, "Sala");
        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-19").andExpect(status().isOk());

        clock.set(Instant.parse("2027-02-19T12:00:00Z"));
        placeHold(briefingId, "Retenção necessária para tratar uma disputa documentada.")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.holdActive").value(true))
                .andExpect(jsonPath("$.blockingReasons", hasItem("ACTIVE_HOLD")));
        purge(briefingId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RETENTION_NOT_ELIGIBLE"))
                .andExpect(jsonPath("$.blockingReasons", hasItem("ACTIVE_HOLD")));

        clock.set(Instant.parse("2030-11-19T12:00:00Z"));
        JsonNode held = operationsList();
        assertThat(held.path("operations").get(0).path("holdActive").asBoolean()).isTrue();
        assertThat(held.path("operations").get(0).path("eligibleNow").asBoolean()).isFalse();
        purge(briefingId).andExpect(status().isConflict());
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk());

        releaseHold(briefingId, "Disputa encerrada; guarda pode seguir o prazo.")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.holdActive").value(false))
                .andExpect(jsonPath("$.eligibleNow").value(true));
        purge(briefingId).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISPOSED"));
    }

    @Test
    void sharedChargeUnitsAreExpungedIndependentlyAndNoScopeLeaks() throws Exception {
        String salaToken = "opaque-sala-token-84f2";
        String quartoToken = "opaque-quarto-token-84f2";
        JointCharge joint = jointReleased(salaToken, quartoToken);
        Cookie salaBrowser = verifiedBrowser(salaToken);
        Cookie quartoBrowser = verifiedBrowser(quartoToken);
        String salaId = approvedBriefing(salaToken, salaBrowser, "Sala");
        String quartoId = approvedBriefing(quartoToken, quartoBrowser, "Quarto");
        String quartoFile = storedFileId(quartoToken, quartoId);
        String quartoKey = briefingAttachments.findById(quartoFile).orElseThrow().storageKey();

        deliveryAs(ARCHITECT_TOKEN, salaId, "2026-11-19").andExpect(status().isOk());
        clock.set(Instant.parse("2027-02-19T12:00:00Z"));
        purge(salaId).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISPOSED"));

        assertThat(draftExists(salaId)).isFalse();
        assertThat(draftExists(quartoId)).isTrue();
        assertThat(attachmentCount(quartoId)).isEqualTo(1);
        assertThat(Files.exists(STORAGE.resolve(quartoKey))).isTrue();

        mvc.perform(get(briefingPath(salaToken) + "/api/session").cookie(salaBrowser))
                .andExpect(status().isNotFound());
        mvc.perform(get(briefingPath(quartoToken) + "/api/session").cookie(quartoBrowser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.draft.environmentName").value("Quarto"));
        mvc.perform(get(briefingPath(quartoToken) + "/api/files/" + quartoFile).cookie(quartoBrowser))
                .andExpect(status().isOk())
                .andExpect(content().bytes(quartoPhoto()));
        mvc.perform(get("/api/briefing/architect/" + quartoId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.environmentName").value("Quarto"));

        JointCharge reloaded = jointCharges.findById(joint.id()).orElseThrow();
        assertThat(reloaded.released()).isTrue();
        assertThat(reloaded.items()).hasSize(2);

        JsonNode operations = operationsList();
        String serialized = objectMapper.writeValueAsString(operations);
        assertThat(serialized).doesNotContain("Sala", "segredo", CUSTOMER_PHONE, salaToken);
        assertThat(operations.path("operations")).hasSize(1);
    }

    @Test
    void purgeStopsStaleCookieForwardedAndRestoredOldBriefingReadsAndWrites() throws Exception {
        String token = "restore-token";
        releasedCharge("poc:ana", "unit-restore", token);
        Cookie oldBrowser = verifiedBrowser(token);
        String briefingId = approvedBriefing(token, oldBrowser, "Sala");
        String fileId = storedFileId(token, briefingId);
        String storageKey = briefingAttachments.findById(fileId).orElseThrow().storageKey();

        BriefingDraftDocument oldDraft = mongoTemplate.findById(briefingId, BriefingDraftDocument.class);
        BriefingAttachmentDocument oldAttachment = mongoTemplate.findById(fileId,
                BriefingAttachmentDocument.class);
        assertThat(oldDraft).isNotNull();
        assertThat(oldAttachment).isNotNull();

        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-19").andExpect(status().isOk());
        clock.set(Instant.parse("2027-02-19T12:00:00Z"));
        purge(briefingId).andExpect(status().isOk());

        // Direct, stale-cookie and forwarded access all fail closed.
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(oldBrowser))
                .andExpect(status().isNotFound());
        mvc.perform(get(briefingPath(token) + "/api/session"))
                .andExpect(status().isNotFound());
        mvc.perform(get(briefingPath(token) + "/api/files/" + fileId).cookie(oldBrowser))
                .andExpect(status().isNotFound());
        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(oldBrowser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"environmentName":"restaurado","widthMeters":1,"lengthMeters":1}
                                """))
                .andExpect(status().isNotFound());
        mvc.perform(post(briefingPath(token) + "/api/submission").cookie(oldBrowser))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/briefing/architect/queue")
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        // Simulate a backup restore that brings back the pre-expunge documents
        // and objects while the durable disposition remains in place.
        mongoTemplate.insert(oldDraft);
        mongoTemplate.insert(oldAttachment);
        Files.write(STORAGE.resolve(storageKey), jpeg());
        assertThat(draftExists(briefingId)).isTrue();
        assertThat(Files.exists(STORAGE.resolve(storageKey))).isTrue();

        mvc.perform(get(briefingPath(token) + "/api/session").cookie(oldBrowser))
                .andExpect(status().isNotFound());
        mvc.perform(post(briefingPath(token) + "/api/verification").cookie(oldBrowser))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isNotFound());
        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(oldBrowser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"environmentName":"resurrection","widthMeters":1,"lengthMeters":1}
                                """))
                .andExpect(status().isNotFound());

        // The same isolated operation can be retried after a restore and
        // removes only the exact briefing objects recorded by the tombstone.
        Path unrelated = Files.writeString(STORAGE.resolve("unrelated-object.bin"), "keep");
        purge(briefingId).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISPOSED"));
        assertThat(draftExists(briefingId)).isFalse();
        assertThat(attachmentCount(briefingId)).isZero();
        assertThat(Files.exists(STORAGE.resolve(storageKey))).isFalse();
        assertThat(Files.exists(unrelated)).isTrue();
    }

    @Test
    void concurrentPurgeAndReadsLeaveNoResurrectedBriefingContent() throws Exception {
        String token = "race-token";
        releasedCharge("poc:ana", "unit-race-retention", token);
        Cookie browser = verifiedBrowser(token);
        String briefingId = approvedBriefing(token, browser, "Sala");
        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-19").andExpect(status().isOk());
        clock.set(Instant.parse("2027-02-19T12:00:00Z"));

        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Integer> statuses = new ArrayList<>();
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int index = 0; index < 4; index++) {
                calls.add(() -> purge(briefingId).andReturn().getResponse().getStatus());
                calls.add(() -> mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                        .andReturn().getResponse().getStatus());
            }
            for (Future<Integer> result : pool.invokeAll(calls)) {
                statuses.add(result.get());
            }
        } finally {
            pool.shutdownNow();
        }

        // 503 is the fail-closed retry while another disposal holds the unit lock.
        assertThat(statuses).allSatisfy(value -> assertThat(value).isIn(200, 404, 503));
        assertThat(draftExists(briefingId)).isFalse();
        assertThat(attachmentCount(briefingId)).isZero();
        JsonNode operations = operationsList();
        assertThat(operations.path("operations").get(0).path("status").asText())
                .isEqualTo("DISPOSED");
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isNotFound());
    }

    @Test
    void purgeRemovesReplacementOrphansOnlyWhenTheyAreAttributableToTheBriefing() throws Exception {
        String token = "orphan-token";
        releasedCharge("poc:ana", "unit-orphan", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, "segredo do cliente");
        String fileId = upload(token, browser, "PHOTO", "foto.jpg", "image/jpeg", jpeg())
                .get("id").asText();
        String briefingId = briefingId(submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("Substitua a foto."), List.of("PHOTOS"))
                .andExpect(status().isOk());
        String oldKey = briefingAttachments.findById(fileId).orElseThrow().storageKey();
        replaceFile(token, browser, fileId, "nova.jpg", "image/jpeg", replacementJpeg())
                .andExpect(status().isOk());
        String currentKey = briefingAttachments.findById(fileId).orElseThrow().storageKey();
        org.bson.Document replaced = mongoTemplate.findById(fileId, org.bson.Document.class,
                "briefing_attachments");
        assertThat(replaced).isNotNull();
        assertThat(replaced.getList("supersededStorageKeys", String.class)).contains(oldKey);

        submit(token, browser).andExpect(status().isOk());
        reviewWithFields(briefingId, "APPROVED", List.of(), List.of())
                .andExpect(status().isOk());
        deliveryAs(ARCHITECT_TOKEN, briefingId, "2026-11-19").andExpect(status().isOk());
        clock.set(Instant.parse("2027-02-19T12:00:00Z"));

        // The earlier best-effort delete could have failed; the metadata still
        // attributes the object to this exact briefing and its retention pass.
        Files.write(STORAGE.resolve(oldKey), jpeg());
        Path unrelated = Files.writeString(STORAGE.resolve("another-tenant.bin"), "keep");
        purge(briefingId).andExpect(status().isOk());

        assertThat(Files.exists(STORAGE.resolve(oldKey))).isFalse();
        assertThat(Files.exists(STORAGE.resolve(currentKey))).isFalse();
        assertThat(Files.exists(unrelated)).isTrue();
        assertThat(attachmentCount(briefingId)).isZero();
    }

    private String approvedBriefing(String token, Cookie browser, String environment) throws Exception {
        saveDraft(token, browser, environment, 3, 4, null);
        upload(token, browser, "PHOTO", environment + ".jpg", "image/jpeg", jpeg());
        String briefingId = briefingId(submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        reviewWithFields(briefingId, "APPROVED", List.of(), List.of())
                .andExpect(status().isOk());
        return briefingId;
    }

    private void saveDraft(String token, Cookie browser, String environment, Number width,
                           Number length, String notes) throws Exception {
        StringBuilder body = new StringBuilder("{");
        body.append("\"environmentName\":\"").append(environment).append("\",")
                .append("\"widthMeters\":").append(width).append(",")
                .append("\"lengthMeters\":").append(length);
        if (notes != null) {
            body.append(",\"notes\":\"").append(notes).append("\"");
        }
        body.append(",\"answers\":")
                .append(BriefingFormFixtures.requiredAnswersJson(objectMapper, "DECOR_INTERIORES"))
                .append("}");
        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.toString()))
                .andExpect(status().isOk());
    }

    private JsonNode upload(String token, Cookie browser, String kind, String filename,
                            String contentType, byte[] bytes) throws Exception {
        MvcResult result = mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", filename, contentType, bytes))
                        .param("kind", kind)
                        .param("questionId", BriefingFormFixtures.measurementQuestionId())
                        .cookie(browser))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private ResultActions submit(String token, Cookie browser) throws Exception {
        return mvc.perform(post(briefingPath(token) + "/api/submission").cookie(browser));
    }

    private ResultActions reviewWithFields(String briefingId, String decision,
                                           List<String> missingItems,
                                           List<String> correctionFields) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "decision", decision, "missingItems", missingItems,
                "correctionFields", correctionFields));
        return mvc.perform(post("/api/briefing/architect/" + briefingId + "/review")
                .header("Authorization", "Bearer " + ARCHITECT_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions replaceFile(String token, Cookie browser, String fileId, String filename,
                                      String contentType, byte[] bytes) throws Exception {
        return mvc.perform(multipart(briefingPath(token) + "/api/files/" + fileId)
                .file(new MockMultipartFile("file", filename, contentType, bytes))
                .with(request -> {
                    request.setMethod("PUT");
                    return request;
                })
                .cookie(browser));
    }

    private ResultActions deliveryAs(String token, String briefingId, String date) throws Exception {
        return mvc.perform(post("/api/briefing/architect/" + briefingId + "/delivery")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"deliveryDate\":\"" + date + "\"}"));
    }

    private JsonNode operationsList() throws Exception {
        MvcResult result = mvc.perform(get("/api/briefing/retention/operations")
                        .header("Authorization", "Bearer " + OPERATIONS_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policy.supportMonths").value(3))
                .andExpect(jsonPath("$.policy.calendarMonths").value(true))
                .andExpect(jsonPath("$.policy.activeHoldBlocksDisposal").value(true))
                .andExpect(jsonPath("$.policy.underReviewCancellationBlocksDisposal").value(true))
                .andExpect(jsonPath("$.policy.contractualAndFinancialHistoryPreserved").value(true))
                .andExpect(jsonPath("$.policy.automaticSchedulerEnabled").value(false))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private ResultActions purge(String briefingId) throws Exception {
        return mvc.perform(post("/api/briefing/retention/operations/" + briefingId + "/purge")
                .header("Authorization", "Bearer " + OPERATIONS_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"approved\":true,\"reason\":\"Operação isolada aprovada para teste.\"}"));
    }

    private ResultActions requestCancellation(String briefingId, String reason) throws Exception {
        return mvc.perform(post("/api/briefing/retention/operations/" + briefingId
                        + "/cancellation-requests")
                .header("Authorization", "Bearer " + OPERATIONS_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", reason))));
    }

    private ResultActions decideCancellation(String briefingId, String decision, String reason)
            throws Exception {
        return mvc.perform(post("/api/briefing/retention/operations/" + briefingId
                        + "/cancellation-decisions")
                .header("Authorization", "Bearer " + OPERATIONS_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "decision", decision, "reason", reason))));
    }

    private ResultActions placeHold(String briefingId, String reason) throws Exception {
        return mvc.perform(post("/api/briefing/retention/operations/" + briefingId + "/holds")
                .header("Authorization", "Bearer " + OPERATIONS_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", reason))));
    }

    private ResultActions releaseHold(String briefingId, String reason) throws Exception {
        return mvc.perform(post("/api/briefing/retention/operations/" + briefingId
                        + "/holds/release")
                .header("Authorization", "Bearer " + OPERATIONS_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", reason))));
    }

    private Cookie verifiedBrowser(String token) throws Exception {
        Cookie browser = browserCookie(token);
        String code = verificationCode(token, browser);
        sendSignedWhatsAppFrom(CUSTOMER_PHONE, code);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk());
        return browser;
    }

    private Cookie browserCookie(String token) throws Exception {
        MvcResult page = mvc.perform(get(briefingPath(token)))
                .andExpect(status().isOk())
                .andReturn();
        Cookie cookie = page.getResponse().getCookie("BRIEFING_BROWSER");
        assertThat(cookie).as("browser cookie").isNotNull();
        return cookie;
    }

    private String verificationCode(String token, Cookie browser) throws Exception {
        MvcResult result = mvc.perform(post(briefingPath(token) + "/api/verification").cookie(browser))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("code").asText();
    }

    private String storedFileId(String token, String briefingId) throws Exception {
        MvcResult result = mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attachments").isNotEmpty())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("attachments").get(0).path("id").asText();
    }

    private String briefingId(String json) throws Exception {
        return objectMapper.readTree(json).get("briefingId").asText();
    }

    private void sendSignedWhatsAppFrom(String phone, String text) throws Exception {
        byte[] body = whatsAppPayload(phone, text).getBytes(StandardCharsets.UTF_8);
        mvc.perform(post("/api/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature(body))
                        .content(body))
                .andExpect(status().isOk());
    }

    private static String whatsAppPayload(String phone, String text) {
        return """
                {
                  "object":"whatsapp_business_account",
                  "entry":[{"changes":[{"value":{"messages":[{
                    "id":"wamid-%s",
                    "from":"%s",
                    "type":"text",
                    "text":{"body":"%s"}
                  }]}}]}]
                }
                """.formatted(Instant.now().toEpochMilli(), phone, text);
    }

    private static String signature(byte[] body) throws Exception {
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(APP_SECRET.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }

    private PaymentCharge releasedCharge(String contactId, String unitId, String token) {
        PaymentCharge pending = PaymentCharge.pendingCreation("charge-" + unitId,
                "conversation-" + unitId, contactId, unitId, "DECOR_INTERIORES",
                "terms-" + unitId, TERMS_URL, new BigDecimal("400.00"), sha256(token),
                "idem-" + unitId, START);
        PaymentCharge active = charges.save(charges.create(pending).activate(new AsaasPixCharge("pay-" + unitId,
                "PENDING", "https://fixtures.urbana.local/invoice/" + unitId, "pix-payload",
                "pix-image", START.plus(Duration.ofDays(1))), START));
        addresses.remember(contactId, CUSTOMER_PHONE);
        return charges.save(active.release("RECEIVED", START));
    }

    private JointCharge jointReleased(String firstToken, String secondToken) {
        JointChargeItemDraft sala = jointItem("unit-joint-retention-sala", "Sala");
        JointChargeItemDraft quarto = jointItem("unit-joint-retention-quarto", "Quarto");
        JointCharge pending = JointCharge.pendingCreation("joint-charge-retention", "poc:ana",
                "conv-joint-retention", List.of(sala, quarto),
                Map.of(sala.contractingUnitId(), sha256(firstToken),
                        quarto.contractingUnitId(), sha256(secondToken)),
                "idem-joint-retention", START);
        JointCharge active = jointCharges.create(pending.activate(new AsaasPixCharge(
                "pay-joint-retention", "PENDING", "https://fixtures.urbana.local/invoice/joint",
                "pix-payload", "pix-image", START.plus(Duration.ofDays(1))), START));
        active = jointCharges.save(active.makeCurrent(START));
        addresses.remember("poc:ana", CUSTOMER_PHONE);
        return jointCharges.save(active.release(START));
    }

    private static JointChargeItemDraft jointItem(String unitId, String environment) {
        return new JointChargeItemDraft(unitId, "conv-joint-retention", "DECOR_INTERIORES",
                "Decor Interiores", environment, "env-" + unitId, "terms-" + unitId, TERMS_URL,
                "v1", "acc-msg-" + unitId, "acc-event-" + unitId, "Aceito os termos", START,
                new BigDecimal("400.00"));
    }

    private void acceptedTerms(String unitId) {
        String presentationId = "terms-" + unitId;
        TermsConsentAudit presented = new TermsConsentAudit(presentationId,
                "conversation-" + unitId, "poc:ana", "turn-" + unitId, unitId, "Sala",
                "env-msg-" + unitId, "DECOR_INTERIORES", TERMS_URL, "v1",
                "prepare-" + unitId, "outbound-" + unitId, START, null, null, null, null,
                START, TermsConsentStatus.PRESENTED, 1, null);
        termsAudits.savePresentationIfAbsent(presented);
        termsAudits.acceptIfPresented(presentationId, "acc-event-" + unitId,
                "acc-msg-" + unitId, "Aceito os termos", 2, START);
    }

    private boolean draftExists(String briefingId) {
        return mongoTemplate.exists(Query.query(Criteria.where("_id").is(briefingId)),
                BriefingDraftDocument.class);
    }

    private boolean chargeExists(String chargeId) {
        return mongoTemplate.exists(Query.query(Criteria.where("_id").is(chargeId)),
                "payment_charges");
    }

    private long attachmentCount(String briefingId) {
        return mongoTemplate.count(Query.query(Criteria.where("briefingId").is(briefingId)),
                BriefingAttachmentDocument.class);
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }

    private static String briefingPath(String token) {
        return "/briefing/" + token;
    }

    private static byte[] jpeg() {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 'J',
                'F', 'I', 'F', 0x00, 0x01};
    }

    private static byte[] replacementJpeg() {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0x00, 0x10, 'J',
                'F', 'I', 'F', 0x00, 0x01};
    }

    private static byte[] mp4() {
        return new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'm', 'p', '4', '2', 0x00,
                0x00, 0x00, 0x00};
    }

    private static byte[] quartoPhoto() {
        return jpeg();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void clearStorage() throws IOException {
        if (!Files.exists(STORAGE)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(STORAGE)) {
            paths.filter(Files::isRegularFile).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException failure) {
                    throw new IllegalStateException("unable to clear briefing test storage", failure);
                }
            });
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockAndAddressConfiguration {
        @Bean
        @Primary
        TermsDocumentPolicy testTermsDocumentPolicy() {
            return TestTermsDocuments.policy();
        }

        @Bean
        @Primary
        MutableClock briefingRetentionTestClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        ChannelAddressGateway briefingRetentionTestAddresses() {
            return new MemoryAddresses();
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

    static final class MemoryAddresses implements ChannelAddressGateway {
        private final Map<String, String> byContact = new ConcurrentHashMap<>();

        @Override
        public void remember(String contactId, String normalizedAddress) {
            byContact.put(contactId, normalizedAddress);
        }

        @Override
        public java.util.Optional<String> findAddress(String contactId) {
            return java.util.Optional.ofNullable(byContact.get(contactId));
        }

        void clear() {
            byContact.clear();
        }
    }
}
