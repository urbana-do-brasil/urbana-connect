package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.conversation.ConversationFlowService;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.briefing.BriefingAttachmentDocument;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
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

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T05 public API seam. Submission, queue and review are exercised through the
 * same HTTP boundaries used by the customer page and the architect panel.
 * Mongo is isolated, identities are synthetic and SMTP is a Mockito fake.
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
        "urbana.briefing.session-ttl=7d",
        "urbana.briefing.max-attempts=3",
        "urbana.briefing.max-photo-bytes=4096",
        "urbana.briefing.max-video-bytes=4096",
        "urbana.briefing.default-architect-id=arch-demo",
        "urbana.briefing.architect.mode=local-simulated",
        "urbana.briefing.architect.principals[0].id=arch-demo",
        "urbana.briefing.architect.principals[0].token=arch-demo-token",
        "urbana.briefing.architect.principals[1].id=arch-other",
        "urbana.briefing.architect.principals[1].token=arch-other-token",
        "urbana.briefing.review-base-url=https://painel.urbana.test",
        "urbana.briefing.review-notifications.enabled=true",
        "urbana.briefing.review-notifications.recipient=arquiteta@example.test",
        "urbana.briefing.correction-notifications.mode=simulated",
        "operator.panel.api-token=operator-secret-not-for-briefing"
})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class BriefingReviewIntegrationTest {
    private static final Instant START = Instant.parse("2026-11-19T12:00:00Z");
    private static final String TERMS_URL = "https://fixtures.urbana.local/terms/decor-interiores";
    private static final String CUSTOMER_PHONE = "5511999999999";
    private static final String OTHER_PHONE = "5511888888888";
    private static final String ARCHITECT_TOKEN = "arch-demo-token";
    private static final String OTHER_ARCHITECT_TOKEN = "arch-other-token";
    private static final String OPERATOR_TOKEN = "operator-secret-not-for-briefing";
    private static final String APP_SECRET = "test-meta-app-secret-0123456789abcdef";

    private static final Path STORAGE;
    static {
        try {
            STORAGE = Files.createTempDirectory("urbana-briefing-review-test-");
        } catch (IOException failure) {
            throw new IllegalStateException("unable to create briefing test storage", failure);
        }
    }

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp74"));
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
    private ChannelAddressGateway addresses;

    @Autowired
    private BriefingAttachmentGateway briefingAttachments;

    @Autowired
    private MutableClock clock;

    @Autowired
    private LocalSimulatedBriefingCorrectionNotifier correctionNotifier;

    @MockitoBean
    private JavaMailSender mailSender;

    @MockitoBean
    private WhatsAppMessageGateway whatsapp;

    @MockitoBean
    private ConversationFlowService conversationFlowService;

    @BeforeEach
    void resetState() {
        for (String collection : new String[]{"payment_charges", "joint_charges", "briefing_drafts",
                "briefing_attachments", "briefing_access_challenges", "briefing_access_sessions"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        clock.set(START);
        ((MemoryAddresses) addresses).clear();
        correctionNotifier.clear();
        clearInvocations(mailSender);
    }

    @Test
    void draftsNeverNotifyAndMissingMeasurementsOrPhotosBlockSubmission() throws Exception {
        String token = "draft-token";
        releasedCharge("poc:ana", "unit-draft", token);
        Cookie browser = verifiedBrowser(token);

        saveDraft(token, browser, "Sala", 3.5, 4.2, "A porta fica à direita da janela.");

        // A draft, its answers and its files never generate an internal notice.
        assertThat(internalEmails()).isEmpty();
        submit(token, browser)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_INCOMPLETE"))
                .andExpect(jsonPath("$.missingItems", hasItem("PHOTOS")));
        assertThat(internalEmails()).isEmpty();

        // The draft remains editable while the customer fixes what is missing.
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"));
        saveDraft(token, browser, "Sala", 3.5, 4.2, "A porta fica à direita da janela.");

        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        assertThat(internalEmails()).isEmpty();

        // Another unit with photos but no measurements is also blocked.
        String measureToken = "measure-token";
        releasedCharge("poc:ana", "unit-measure", measureToken);
        Cookie measureBrowser = verifiedBrowser(measureToken);
        upload(measureToken, measureBrowser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        submit(measureToken, measureBrowser)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_INCOMPLETE"))
                .andExpect(jsonPath("$.missingItems", hasItem("MEASUREMENTS")));
        assertThat(internalEmails()).isEmpty();
        verifyNoInteractions(conversationFlowService, whatsapp);
    }

    @Test
    void explicitSubmissionWithoutVideoQueuesTheUnitAndSendsOnePrivateInternalNotice() throws Exception {
        String token = "submit-token";
        releasedCharge("poc:ana", "unit-submit", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3.5, 4.2, "segredo do cliente: porta azul");
        String fileId = upload(token, browser, "PHOTO", "foto-sala.jpg", "image/jpeg", jpeg())
                .get("id").asText();

        MvcResult submitted = submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.submittedAt").isNotEmpty())
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.missingItems").isEmpty())
                .andReturn();
        String briefingId = objectMapper.readTree(submitted.getResponse().getContentAsString())
                .get("briefingId").asText();

        List<SimpleMailMessage> emails = internalEmails();
        assertThat(emails).singleElement().satisfies(message -> {
            assertThat(message.getTo()).containsExactly("arquiteta@example.test");
            assertThat(message.getSubject()).contains("briefing", "revisão");
            assertThat(message.getText())
                    .contains("https://painel.urbana.test/painel/revisao?briefingId=" + briefingId,
                            "Decor Interiores")
                    .doesNotContain(CUSTOMER_PHONE, "poc:ana", token, "Sala",
                            "segredo do cliente", "3.5", "4.2", fileId, "foto-sala.jpg");
        });

        // Repeating the same deliberate action is idempotent: no second
        // transition, notice or review entry.
        submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.revision").value(1));
        assertThat(internalEmails()).hasSize(1);

        // Draft and files are locked while the unit awaits human review.
        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"environmentName":"outro","widthMeters":1,"lengthMeters":1}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_LOCKED"));
        mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", "outra.jpg", "image/jpeg", jpeg()))
                        .param("kind", "PHOTO")
                        .cookie(browser))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_LOCKED"));
        replaceFile(token, browser, fileId, "outra.jpg", "image/jpeg", jpeg())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_LOCKED"));

        // The content and private files remain readable to the customer and
        // the queue is durable across a newly verified browser.
        Cookie resumed = verifiedBrowser(token);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(resumed))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.attachments[0].id").value(fileId));
        mvc.perform(get(briefingPath(token) + "/api/files/" + fileId).cookie(resumed))
                .andExpect(status().isOk());

        mvc.perform(get("/api/briefing/architect/queue")
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.items[0].briefingId").value(briefingId))
                .andExpect(jsonPath("$.items[0].status").value("AWAITING_REVIEW"))
                .andExpect(content().string(not(containsString(CUSTOMER_PHONE))));
        verifyNoInteractions(conversationFlowService, whatsapp);
    }

    @Test
    void assignedArchitectApprovesOrRecordsMissingItemsPerUnitWithoutCrossingUnits() throws Exception {
        String salaToken = "joint-sala-token";
        String quartoToken = "joint-quarto-token";
        jointReleased(salaToken, quartoToken);
        Cookie salaBrowser = verifiedBrowser(salaToken);
        Cookie quartoBrowser = verifiedBrowser(quartoToken);

        saveDraft(salaToken, salaBrowser, "Sala", 3, 4, null);
        upload(salaToken, salaBrowser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        String salaId = submit(salaToken, salaBrowser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        saveDraft(quartoToken, quartoBrowser, "Quarto", 2.5, 3.5, null);
        upload(quartoToken, quartoBrowser, "PHOTO", "quarto.jpg", "image/jpeg", jpeg());
        String quartoId = submit(quartoToken, quartoBrowser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        assertThat(internalEmails()).hasSize(2);

        mvc.perform(get("/api/briefing/architect/queue")
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(2));

        review(salaId, "APPROVED", List.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.reviewedBy").value("arch-demo"))
                .andExpect(jsonPath("$.reviewedAt").isNotEmpty())
                .andExpect(jsonPath("$.readyForScheduling").value(true));

        review(quartoId, "CHANGES_REQUESTED", List.of("Falta uma foto da parede oposta."))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.reviewedBy").value("arch-demo"))
                .andExpect(jsonPath("$.missingItems[0]").value("Falta uma foto da parede oposta."))
                .andExpect(jsonPath("$.readyForScheduling").value(false));

        // One pending unit does not clear or block the other unit's approval.
        mvc.perform(get("/api/briefing/architect/queue")
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(0))
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/briefing/architect/" + salaId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.missingItems").isEmpty());
        mvc.perform(get("/api/briefing/architect/" + quartoId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.missingItems[0]").value("Falta uma foto da parede oposta."));

        // Customer-facing states preserve unit isolation.
        mvc.perform(get(briefingPath(salaToken) + "/api/session").cookie(salaBrowser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.readyForScheduling").value(true));
        mvc.perform(get(briefingPath(quartoToken) + "/api/session").cookie(quartoBrowser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.readyForScheduling").value(false))
                .andExpect(jsonPath("$.missingItems[0]").value("Falta uma foto da parede oposta."));

        // Repeating the same decision is idempotent; a different decision
        // after the unit was decided fails closed.
        review(salaId, "APPROVED", List.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.duplicate").value(true));
        review(salaId, "CHANGES_REQUESTED", List.of("Trocar foto"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("REVIEW_ALREADY_DECIDED"));
        mvc.perform(put(briefingPath(salaToken) + "/api/draft")
                        .cookie(salaBrowser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"environmentName":"alterado","widthMeters":1,"lengthMeters":1}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_LOCKED"));

        assertThat(internalEmails()).hasSize(2);
    }

    @Test
    void onlyTheAssignedArchitectCanListViewOrDecide() throws Exception {
        String token = "assigned-token";
        releasedCharge("poc:ana", "unit-assigned", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, null);
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        mvc.perform(get("/api/briefing/architect/queue"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/briefing/architect/queue")
                        .header("Authorization", "Bearer " + OPERATOR_TOKEN))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/briefing/architect/queue")
                        .header("Authorization", "Bearer " + OTHER_ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(0))
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + OTHER_ARCHITECT_TOKEN))
                .andExpect(status().isNotFound());
        reviewAs(OTHER_ARCHITECT_TOKEN, briefingId, "APPROVED", List.of())
                .andExpect(status().isNotFound());

        // The rejected attempts did not change the pending state.
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"));
    }

    @Test
    void anonymousCustomerCannotSubmitForReview() throws Exception {
        String token = "anonymous-token";
        releasedCharge("poc:ana", "unit-anonymous", token);

        mvc.perform(post(briefingPath(token) + "/api/submission"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("WHATSAPP_VERIFICATION_REQUIRED"));
        assertThat(internalEmails()).isEmpty();
    }

    @Test
    void invalidReviewRequestsFailClosedWithoutChangingTheUnit() throws Exception {
        String token = "validation-token";
        releasedCharge("poc:ana", "unit-validation", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, null);
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        review(briefingId, "APPROVED", List.of("Foto ilegível"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));
        review(briefingId, "CHANGES_REQUESTED", List.of())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));
        review(briefingId, "CHANGES_REQUESTED", List.of("   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));
        review(briefingId, "UNKNOWN", List.of("Foto"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));
        reviewWithFields(briefingId, "APPROVED", List.of(), List.of("PHOTOS"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));
        reviewWithFields(briefingId, "CHANGES_REQUESTED", List.of("Foto"),
                List.of("NOT_A_FIELD"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));
        reviewWithQuestions(briefingId, "CHANGES_REQUESTED", List.of("Estilo"),
                List.of("FORM_ANSWERS"), List.of())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));
        reviewWithQuestions(briefingId, "CHANGES_REQUESTED", List.of("Estilo"),
                List.of("FORM_ANSWERS"), List.of("s99-q1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));
        reviewWithQuestions(briefingId, "APPROVED", List.of(),
                List.of(), List.of("s6-q2"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REVIEW"));

        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.reviewedAt").isEmpty());
        assertThat(internalEmails()).hasSize(1);
    }

    @Test
    void concurrentSubmissionsTransitionAndNotifyExactlyOnce() throws Exception {
        String token = "race-token";
        releasedCharge("poc:ana", "unit-race", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, null);
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int index = 0; index < 6; index++) {
                calls.add(() -> submit(token, browser).andReturn().getResponse().getStatus());
            }
            List<Future<Integer>> results = pool.invokeAll(calls);
            for (Future<Integer> result : results) {
                assertThat(result.get()).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(internalEmails()).hasSize(1);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.revision").value(1));
        mvc.perform(get("/api/briefing/architect/queue")
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.items[0].revision").value(1));
    }

    @Test
    void correctionUnlocksOnlyRequestedFieldsAndResubmissionReturnsToReviewOnce() throws Exception {
        String token = "correction-measure-token";
        releasedCharge("poc:ana", "unit-correction-measure", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3.5, 4.2, "segredo do cliente: parede azul");
        String photoId = upload(token, browser, "PHOTO", "foto-sala.jpg", "image/jpeg", jpeg())
                .get("id").asText();
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("Confirme a largura da parede."), List.of("MEASUREMENTS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.correctionFields[0]").value("MEASUREMENTS"))
                .andExpect(jsonPath("$.readyForScheduling").value(false));

        assertThat(correctionNotifier.notices()).singleElement().satisfies(notice -> {
            assertThat(notice.briefingId()).isEqualTo(briefingId);
            assertThat(notice.revision()).isEqualTo(1);
            assertThat(notice.correctionFields()).containsExactly("MEASUREMENTS");
            assertThat(notice.requestedAt()).isEqualTo(START);
            assertThat(notice.toString())
                    .doesNotContain(CUSTOMER_PHONE, token, "Sala", "segredo do cliente",
                            "3.5", "4.2", photoId, "foto-sala.jpg");
        });
        assertThat(internalEmails()).hasSize(1);

        // Repeating the exact same decision is idempotent and does not emit a
        // second correction guidance notice.
        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("Confirme a largura da parede."), List.of("MEASUREMENTS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"));
        assertThat(correctionNotifier.notices()).hasSize(1);

        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.correctionFields[0]").value("MEASUREMENTS"))
                .andExpect(jsonPath("$.missingItems[0]").value("Confirme a largura da parede."))
                .andExpect(jsonPath("$.readyForScheduling").value(false));

        // A field the architect did not request stays byte-for-byte immutable.
        saveDraftAttempt(token, browser, "Sala", 3.5, 4.2, "outra observação")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_FIELD_NOT_REQUESTED"))
                .andExpect(jsonPath("$.fields[0]").value("notes"));
        saveDraftAttempt(token, browser, "Cozinha", 3.5, 4.2, "segredo do cliente: parede azul")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_FIELD_NOT_REQUESTED"))
                .andExpect(jsonPath("$.fields[0]").value("environmentName"));
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.environmentName").value("Sala"))
                .andExpect(jsonPath("$.draft.notes").value("segredo do cliente: parede azul"))
                .andExpect(jsonPath("$.draft.widthMeters").value(3.5));

        // Attachments that were not requested remain the same; no silent
        // replacement or deletion is exposed by this slice.
        mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", "outra.jpg", "image/jpeg", jpeg()))
                        .param("kind", "PHOTO")
                        .cookie(browser))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_FIELD_NOT_REQUESTED"))
                .andExpect(jsonPath("$.fields[0]").value("PHOTOS"));

        saveDraftAttempt(token, browser, "Sala", 3.6, 4.2, "segredo do cliente: parede azul")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.draft.widthMeters").value(3.6))
                .andExpect(jsonPath("$.draft.notes").value("segredo do cliente: parede azul"))
                .andExpect(jsonPath("$.attachments[0].id").value(photoId))
                .andExpect(jsonPath("$.readyForScheduling").value(false));

        submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.submittedAt").isNotEmpty())
                .andExpect(jsonPath("$.reviewedAt").isEmpty())
                .andExpect(jsonPath("$.missingItems").isEmpty())
                .andExpect(jsonPath("$.correctionFields").isEmpty())
                .andExpect(jsonPath("$.readyForScheduling").value(false));

        // One new internal notice for the new revision, still without any
        // customer answer, measure, file or customer token.
        List<SimpleMailMessage> emails = internalEmails();
        assertThat(emails).hasSize(2);
        assertThat(emails.get(1).getText())
                .contains("https://painel.urbana.test/painel/revisao?briefingId=" + briefingId,
                        "Decor Interiores")
                .doesNotContain(CUSTOMER_PHONE, token, "Sala", "segredo do cliente",
                        "3.5", "3.6", "4.2", photoId, "foto-sala.jpg");

        submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.revision").value(2));
        assertThat(internalEmails()).hasSize(2);

        // The corrected unit is still not schedulable until a new human
        // approval; the previous approval was never reused.
        review(briefingId, "APPROVED", List.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.readyForScheduling").value(true));
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.readyForScheduling").value(true));
        assertThat(correctionNotifier.notices()).hasSize(1);
    }

    @Test
    void requestedVideoCanBeAddedDuringCorrectionAndIsRequiredBeforeResubmission() throws Exception {
        String token = "correction-video-token";
        releasedCharge("poc:ana", "unit-correction-video", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, null);
        String photoId = upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg())
                .get("id").asText();
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("Envie um vídeo curto mostrando a janela."), List.of("VIDEO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correctionFields[0]").value("VIDEO"));

        submit(token, browser)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_INCOMPLETE"))
                .andExpect(jsonPath("$.missingItems[0]").value("VIDEO"));
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.revision").value(1));

        mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", "outra.jpg", "image/jpeg", jpeg()))
                        .param("kind", "PHOTO")
                        .cookie(browser))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_FIELD_NOT_REQUESTED"));

        String videoId = upload(token, browser, "VIDEO", "sala.mp4", "video/mp4", mp4())
                .get("id").asText();
        submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.attachments[0].id").value(photoId))
                .andExpect(jsonPath("$.attachments[1].id").value(videoId))
                .andExpect(jsonPath("$.attachments[1].kind").value("VIDEO"))
                .andExpect(jsonPath("$.readyForScheduling").value(false));

        mvc.perform(get(briefingPath(token) + "/api/files/" + photoId).cookie(browser))
                .andExpect(status().isOk())
                .andExpect(content().bytes(jpeg()));
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correctionFields").isEmpty())
                .andExpect(jsonPath("$.attachments[1].kind").value("VIDEO"));
        assertThat(internalEmails()).hasSize(2);
        assertThat(correctionNotifier.notices()).hasSize(1);
    }

    @Test
    void freeTextCorrectionWithoutReleasedFieldsFailsClosed() throws Exception {
        String token = "correction-legacy-token";
        releasedCharge("poc:ana", "unit-correction-legacy", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, null);
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        // The free-text guidance accepted by T05 is preserved for
        // compatibility, but it cannot safely constrain a field by itself.
        review(briefingId, "CHANGES_REQUESTED", List.of("Falta uma foto da parede oposta."))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.missingItems[0]").value("Falta uma foto da parede oposta."))
                .andExpect(jsonPath("$.correctionFields").isEmpty());

        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correctionFields").isEmpty());

        saveDraftAttempt(token, browser, "Sala", 3.1, 4, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_CORRECTION_NOT_AVAILABLE"));
        mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", "outra.jpg", "image/jpeg", jpeg()))
                        .param("kind", "PHOTO")
                        .cookie(browser))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_CORRECTION_NOT_AVAILABLE"));
        submit(token, browser)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_CORRECTION_NOT_AVAILABLE"));

        assertThat(correctionNotifier.notices()).isEmpty();
        assertThat(internalEmails()).hasSize(1);
    }

    @Test
    void concurrentCorrectionResubmissionsNotifyOnlyOnceForTheNewRevision() throws Exception {
        String token = "correction-race-token";
        releasedCharge("poc:ana", "unit-correction-race", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, null);
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);
        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("Confirme as medidas."), List.of("MEASUREMENTS"))
                .andExpect(status().isOk());

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int index = 0; index < 6; index++) {
                calls.add(() -> submit(token, browser).andReturn().getResponse().getStatus());
            }
            List<Future<Integer>> results = pool.invokeAll(calls);
            for (Future<Integer> result : results) {
                assertThat(result.get()).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(internalEmails()).hasSize(2);
        assertThat(correctionNotifier.notices()).hasSize(1);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.correctionFields").isEmpty());
        mvc.perform(get("/api/briefing/architect/queue")
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.items[0].revision").value(2));
    }

    @Test
    void replacesRequestedVideoWhenQuotaIsFullAndRemovesAccessToTheOldContent() throws Exception {
        String token = "replace-video-token";
        releasedCharge("poc:ana", "unit-replace-video", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, "segredo do cliente");
        String photoId = upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg())
                .get("id").asText();
        byte[] oldVideo = mp4();
        String videoId = upload(token, browser, "VIDEO", "sala.mp4", "video/mp4", oldVideo)
                .get("id").asText();
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("O vídeo está tremido; envie outro."), List.of("VIDEO"))
                .andExpect(status().isOk());

        // A replacement obeys the same per-kind size limit as an upload and
        // leaves the old content untouched when rejected.
        replaceFile(token, browser, videoId, "grande.mp4", "video/mp4", mp4Bytes(5000))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error").value("FILE_TOO_LARGE"));
        mvc.perform(get(briefingPath(token) + "/api/files/" + videoId).cookie(browser))
                .andExpect(status().isOk())
                .andExpect(content().bytes(oldVideo));

        long storedBefore = storedFileCount();
        byte[] replacement = mp4Replacement();
        replaceFile(token, browser, videoId, "sala-corrigido.mp4", "video/mp4", replacement)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(videoId))
                .andExpect(jsonPath("$.kind").value("VIDEO"))
                .andExpect(jsonPath("$.contentType").value("video/mp4"))
                .andExpect(jsonPath("$.size").value(replacement.length));

        // The slot remains the requested video; the old bytes are no longer
        // served and the superseded private object was removed.
        mvc.perform(get(briefingPath(token) + "/api/files/" + videoId).cookie(browser))
                .andExpect(status().isOk())
                .andExpect(content().bytes(replacement));
        assertThat(storedFileCount()).isEqualTo(storedBefore);

        // The photo was not requested and remains byte-for-byte immutable.
        mvc.perform(get(briefingPath(token) + "/api/files/" + photoId).cookie(browser))
                .andExpect(status().isOk())
                .andExpect(content().bytes(jpeg()));
        replaceFile(token, browser, photoId, "outra.jpg", "image/jpeg", jpeg())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_FIELD_NOT_REQUESTED"))
                .andExpect(jsonPath("$.fields[0]").value("PHOTOS"));
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGES_REQUESTED"))
                .andExpect(jsonPath("$.attachments.length()").value(2))
                .andExpect(jsonPath("$.attachments[1].id").value(videoId))
                .andExpect(jsonPath("$.attachments[1].size").value(replacement.length));

        submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.readyForScheduling").value(false));
        assertThat(internalEmails()).hasSize(2);
    }

    @Test
    void replacementRejectsCrossUnitFilesUnrequestedTypesAndWrongContent() throws Exception {
        String firstToken = "replace-unit-a";
        String secondToken = "replace-unit-b";
        releasedCharge("poc:ana", "unit-replace-a", firstToken);
        releasedCharge("poc:ana", "unit-replace-b", secondToken);
        Cookie firstBrowser = verifiedBrowser(firstToken);
        Cookie secondBrowser = verifiedBrowser(secondToken);

        saveDraft(firstToken, firstBrowser, "Sala", 3, 4, null);
        String photoId = upload(firstToken, firstBrowser, "PHOTO", "sala.jpg", "image/jpeg", jpeg())
                .get("id").asText();
        byte[] video = mp4();
        String videoId = upload(firstToken, firstBrowser, "VIDEO", "sala.mp4", "video/mp4", video)
                .get("id").asText();
        String briefingId = submit(firstToken, firstBrowser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);
        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("Troque a foto da parede."), List.of("PHOTOS"))
                .andExpect(status().isOk());

        // The same file identifier is not found through another unit's
        // authorized session, even before its own state is considered.
        replaceFile(secondToken, secondBrowser, photoId, "tentativa.jpg", "image/jpeg", jpeg())
                .andExpect(status().isNotFound());
        replaceFile(secondToken, secondBrowser, videoId, "tentativa.mp4", "video/mp4", mp4())
                .andExpect(status().isNotFound());

        replaceFile(firstToken, firstBrowser, videoId, "tentativa.mp4", "video/mp4", mp4())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_FIELD_NOT_REQUESTED"))
                .andExpect(jsonPath("$.fields[0]").value("VIDEO"));
        replaceFile(firstToken, firstBrowser, photoId, "tentativa.mp4", "video/mp4", mp4())
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error").value("UNSUPPORTED_FILE_TYPE"));

        mvc.perform(get(briefingPath(firstToken) + "/api/files/" + photoId).cookie(firstBrowser))
                .andExpect(status().isOk())
                .andExpect(content().bytes(jpeg()));
        mvc.perform(get(briefingPath(firstToken) + "/api/files/" + videoId).cookie(firstBrowser))
                .andExpect(status().isOk())
                .andExpect(content().bytes(video));
        mvc.perform(get(briefingPath(secondToken) + "/api/session").cookie(secondBrowser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"));
    }

    @Test
    void attachmentReplacementUsesCompareAndSetVersion() throws Exception {
        String token = "replace-cas-token";
        releasedCharge("poc:ana", "unit-replace-cas", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, null);
        String photoId = upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg())
                .get("id").asText();
        // Attachments created before T06 have no version field; they behave as
        // version zero and remain replaceable after an authorized correction.
        mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(photoId)),
                new Update().unset("version"), BriefingAttachmentDocument.class);
        var current = briefingAttachments.findById(photoId).orElseThrow();
        assertThat(current.version()).isZero();

        var first = new BriefingAttachment(
                current.id(), current.briefingId(), current.kind(), "replacement-one.jpg",
                "image/jpeg", 2, current.createdAt(), current.version());
        var second = new BriefingAttachment(
                current.id(), current.briefingId(), current.kind(), "replacement-two.jpg",
                "image/jpeg", 3, current.createdAt(), current.version());

        assertThat(briefingAttachments.replace(current.id(), current.version(),
                current.storageKey(), first)).hasValueSatisfying(replaced -> {
                    assertThat(replaced.storageKey()).isEqualTo("replacement-one.jpg");
                    assertThat(replaced.version()).isEqualTo(current.version() + 1);
                });
        assertThat(briefingAttachments.replace(current.id(), current.version(),
                current.storageKey(), second)).isEmpty();
        assertThat(briefingAttachments.findById(photoId).orElseThrow().storageKey())
                .isEqualTo("replacement-one.jpg");
    }

    @Test
    void concurrentReplacementsKeepOneCompleteCandidateAndCleanTheLosers() throws Exception {
        String token = "replace-race-token";
        releasedCharge("poc:ana", "unit-replace-race", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3, 4, null);
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        String videoId = upload(token, browser, "VIDEO", "sala.mp4", "video/mp4", mp4())
                .get("id").asText();
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);
        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("O vídeo está tremido."), List.of("VIDEO"))
                .andExpect(status().isOk());

        long storedBefore = storedFileCount();
        List<byte[]> candidates = List.of(
                mp4Replacement(), mp4Replacement((byte) 1), mp4Replacement((byte) 2),
                mp4Replacement((byte) 3), mp4Replacement((byte) 4), mp4Replacement((byte) 5));
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<MvcResult> results = new ArrayList<>();
        try {
            List<Callable<MvcResult>> calls = new ArrayList<>();
            for (byte[] candidate : candidates) {
                calls.add(() -> replaceFile(token, browser, videoId, "candidato.mp4",
                        "video/mp4", candidate).andReturn());
            }
            for (Future<MvcResult> result : pool.invokeAll(calls)) {
                results.add(result.get());
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(results).allSatisfy(result -> assertThat(result.getResponse().getStatus())
                .isIn(200, 409));
        assertThat(results).filteredOn(result -> result.getResponse().getStatus() == 200)
                .isNotEmpty();
        assertThat(results).filteredOn(result -> result.getResponse().getStatus() == 409)
                .allSatisfy(result -> assertThat(result.getResponse().getContentAsString())
                        .contains("BRIEFING_FILE_CHANGED"));

        byte[] persisted = mvc.perform(get(briefingPath(token) + "/api/files/" + videoId)
                        .cookie(browser))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(candidates).anySatisfy(candidate -> assertThat(persisted).isEqualTo(candidate));
        assertThat(storedFileCount()).isEqualTo(storedBefore);
    }

    @Test
    void officialFormAnswersAreSavedPerQuestionAndShownToTheAssignedArchitect() throws Exception {
        String token = "official-form-token";
        releasedCharge("poc:ana", "unit-official-form", token);
        Cookie browser = verifiedBrowser(token);

        mvc.perform(get(briefingPath(token) + "/api/form").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.formKey").value("decor-interiores"))
                .andExpect(jsonPath("$.sections[0].number").value(1))
                .andExpect(jsonPath("$.sections[1].number").value(3))
                .andExpect(jsonPath("$.sections[0].questions[0].id").value("s1-q2"))
                .andExpect(jsonPath("$.sections[1].questions[0].id").value("s3-q1"))
                .andExpect(jsonPath("$.sections[5].questions[0].options[0].imagePath")
                        .value(containsString("/briefing-assets/forms/decor-interiores/")))
                .andExpect(jsonPath("$.sections[5].questions[0].options[0].imageWidth").value(260))
                .andExpect(jsonPath("$.theme.coverPath")
                        .value("/briefing-assets/forms/decor-interiores/capa.png"));

        saveDraft(token, browser, "Sala", 3.5, 4.2, "Porta à direita.");
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['answers']['s3-q1'][0]").value("Ela / Dela (Feminino)"))
                .andExpect(jsonPath("$['answers']['s6-q1'][0]").value("Clássico"))
                .andExpect(jsonPath("$.formVersion", containsString("decor-interiores@")))
                .andExpect(jsonPath("$.attachments[0].questionId").value("s5-q7"));

        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['answers']['s3-q1'][0]").value("Ela / Dela (Feminino)"))
                .andExpect(jsonPath("$.form.formKey").value("decor-interiores"))
                .andExpect(jsonPath("$.form.sections[3].questions[0].label")
                        .value("Quais destes estilos mais lhe agradam?"))
                .andExpect(jsonPath("$.attachments[0].questionId").value("s5-q7"));
    }

    @Test
    void officialFormImagesAreServedFromTheApplicationWithoutCustomerSession() throws Exception {
        mvc.perform(get("/briefing-assets/forms/decor-interiores/capa.png"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"));
        mvc.perform(get("/briefing-assets/forms/decor-interiores/e7238786ed241884.png"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"));
    }

    @Test
    void submissionRequiresEveryVisibleOfficialAnswer() throws Exception {
        String token = "official-incomplete-token";
        releasedCharge("poc:ana", "unit-official-incomplete", token);
        Cookie browser = verifiedBrowser(token);

        // Legacy content is complete, but the official ficha is empty.
        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"environmentName":"Sala","widthMeters":3,"lengthMeters":4}
                                """))
                .andExpect(status().isOk());
        // A legacy photo satisfies the old PHOTOS requirement but is not an
        // answer to the official measurement upload.
        mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", "sala.jpg", "image/jpeg", jpeg()))
                        .param("kind", "PHOTO")
                        .cookie(browser))
                .andExpect(status().isCreated());

        submit(token, browser)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_INCOMPLETE"))
                .andExpect(jsonPath("$.missingItems", hasItem("QUESTION:s3-q1")))
                .andExpect(jsonPath("$.missingItems", hasItem("QUESTION:s5-q7")))
                .andExpect(jsonPath("$.missingItems", not(hasItem("PHOTOS"))));
        assertThat(internalEmails()).isEmpty();
    }

    @Test
    void architectReleasesOneOfficialQuestionAndCustomerCorrectsOnlyThatAnswer() throws Exception {
        String token = "official-correction-token";
        releasedCharge("poc:ana", "unit-official-correction", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3.5, 4.2, null);
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        reviewWithQuestions(briefingId, "CHANGES_REQUESTED",
                List.of("Confirme se gosta de mistura de estilos."),
                List.of("FORM_ANSWERS"), List.of("s6-q2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correctionQuestionIds[0]").value("s6-q2"))
                .andExpect(jsonPath("$.correctionFields[0]").value("FORM_ANSWERS"));

        Map<String, List<String>> changed = new java.util.LinkedHashMap<>(
                BriefingFormFixtures.requiredAnswers("DECOR_INTERIORES"));
        changed.put("s6-q2", List.of("Não"));
        changed.put("s9-q1", List.of("Mobiliário fechado"));
        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "environmentName", "Sala", "widthMeters", 3.5,
                                "lengthMeters", 4.2, "answers", changed))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_FIELD_NOT_REQUESTED"))
                .andExpect(jsonPath("$.fields[0]").value("answers.s9-q1"));

        changed.remove("s9-q1");
        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "environmentName", "Sala", "widthMeters", 3.5,
                                "lengthMeters", 4.2, "answers", changed))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['answers']['s6-q2'][0]").value("Não"))
                .andExpect(jsonPath("$['answers']['s9-q1'][0]").value("Mobiliário aberto"));

        submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.correctionQuestionIds").isEmpty());

        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['answers']['s6-q2'][0]").value("Não"))
                .andExpect(jsonPath("$.revision").value(2));
    }

    @Test
    void officialUploadQuestionAcceptsPdfAndKeepsItsQuestionScope() throws Exception {
        String token = "official-pdf-token";
        releasedCharge("poc:ana", "unit-official-pdf", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3.5, 4.2, null);

        JsonNode document = upload(token, browser, "DOCUMENT", "planta.pdf",
                "application/pdf", pdf());
        assertThat(document.get("kind").asText()).isEqualTo("DOCUMENT");
        assertThat(document.get("contentType").asText()).isEqualTo("application/pdf");
        assertThat(document.get("questionId").asText()).isEqualTo("s5-q7");
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());

        submit(token, browser).andExpect(status().isOk());

        mvc.perform(get(briefingPath(token) + "/api/files/" + document.get("id").asText())
                        .cookie(browser))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/pdf"));
    }

    @Test
    void correctingOneUploadQuestionDoesNotReleaseAnotherUpload() throws Exception {
        String token = "official-upload-correction-token";
        releasedCharge("poc:ana", "unit-official-upload-correction", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3.5, 4.2, null);
        upload(token, browser, "PHOTO", "sala.jpg", "image/jpeg", jpeg());
        String briefingId = submit(token, browser)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()
                .transform(this::briefingId);

        reviewWithQuestions(briefingId, "CHANGES_REQUESTED",
                List.of("Atualize a planta com as medidas."),
                List.of("FORM_ANSWERS"), List.of("s5-q7"))
                .andExpect(status().isOk());

        uploadAs(token, browser, "DOCUMENT", "s5-q7", "planta.pdf", "application/pdf", pdf())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.questionId").value("s5-q7"));

        uploadAs(token, browser, "PHOTO", "s5-q5", "referencia.jpg", "image/jpeg", jpeg())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BRIEFING_FIELD_NOT_REQUESTED"))
                .andExpect(jsonPath("$.fields[0]").value("answers.s5-q5"));

        submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(2));
    }

    @Test
    void publicationIsPrivateByDefaultAndRevocableAfterSubmission() throws Exception {
        String token = "photo-publication-token";
        releasedCharge("poc:ana", "unit-photo-publication", token);
        Cookie browser = verifiedBrowser(token);
        saveDraft(token, browser, "Sala", 3.5, 4.2, null);
        upload(token, browser, "PHOTO", "medidas.jpg", "image/jpeg", jpeg());
        String api = briefingPath(token) + "/api";
        mvc.perform(get(api + "/session").cookie(browser))
                .andExpect(jsonPath("$.photoPublication.photos").isEmpty());
        mvc.perform(multipart(api + "/files")
                        .file(new MockMultipartFile("file", "sala.jpg", "image/jpeg", jpeg()))
                        .param("kind", "PHOTO").cookie(browser))
                .andExpect(status().isCreated());
        var session = mvc.perform(get(api + "/session").cookie(browser))
                .andExpect(jsonPath("$.photoPublication.authorized").value(false))
                .andExpect(jsonPath("$.photoPublication.photos.length()").value(1))
                .andExpect(jsonPath("$.photoPublication.termsVersion").value("fotos-2026-12-17"))
                .andReturn().getResponse();
        var request = objectMapper.readTree(session.getContentAsByteArray()).path("photoPublication");
        var choice = objectMapper.createObjectNode().put("authorized", true)
                .put("version", request.path("version").asLong()).put("termsVersion", "obsolete");
        choice.set("photos", request.path("photos"));
        String url = api + "/photo-publication";
        mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content(choice.toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(put(url).cookie(browser).contentType(MediaType.APPLICATION_JSON).content(choice.toString()))
                .andExpect(status().isBadRequest());
        choice.put("termsVersion", "fotos-2026-12-17");
        mvc.perform(put(url).cookie(browser).contentType(MediaType.APPLICATION_JSON).content(choice.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authorized").value(true))
                .andExpect(jsonPath("$.decidedAt").isNotEmpty());
        var sent = submit(token, browser)
                .andExpect(jsonPath("$.photoPublication.authorized").value(true))
                .andReturn().getResponse();
        var version = objectMapper.readTree(sent.getContentAsByteArray()).at("/photoPublication/version");
        var revoke = choice.deepCopy().put("authorized", false).put("version", version.asLong());
        mvc.perform(put(url).cookie(browser).contentType(MediaType.APPLICATION_JSON).content(revoke.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authorized").value(false));
        mvc.perform(put(url).cookie(browser).contentType(MediaType.APPLICATION_JSON).content(choice.toString()))
                .andExpect(status().isConflict());
        mvc.perform(get(api + "/session").cookie(browser))
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.photoPublication.authorized").value(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA"})
    void publicationChoiceIsSeparatePrivateAndRevocableAcrossEveryService(String service) throws Exception {
        String slug = service.substring("DECOR_".length()).toLowerCase(java.util.Locale.ROOT);
        String token = "photo-all-" + slug;
        String unit = "unit-photo-all-" + slug;
        String api = briefingPath(token) + "/api";
        String publicationUrl = api + "/photo-publication";
        releasedCharge("poc:ana", unit, service, token);
        Cookie browser = verifiedBrowser(token);
        String page = mvc.perform(get(briefingPath(token)).cookie(browser))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(page)
                .contains("id=\"publication-version\">fotos-2026-12-17<")
                .doesNotContain("{{PUBLICATION_VERSION}}")
                .contains("mantém as fotos privadas", "não muda preço, prazo nem atendimento",
                        "canais próprios", "Ao adicionar ou substituir");
        saveDraftFor(token, browser, service, "Ambiente " + slug, 3.5, 4.2, null);

        // Service acceptance/payment already exists; publication remains private.
        var initial = sessionJson(api, browser);
        assertThat(initial.at("/status").asText()).isEqualTo("DRAFT");
        assertThat(initial.at("/photoPublication/authorized").asBoolean()).isFalse();
        assertThat(initial.at("/photoPublication/photos")).isEmpty();
        assertThat(initial.at("/photoPublication/termsVersion").asText()).isEqualTo("fotos-2026-12-17");

        // A question-scoped reference image is outside the environment photo set.
        MvcResult reference = mvc.perform(multipart(api + "/files")
                        .file(new MockMultipartFile("file", "referencia.jpg", "image/jpeg", jpeg()))
                        .param("kind", "PHOTO")
                        .param("questionId", uploadQuestionFor(service))
                        .cookie(browser))
                .andExpect(status().isCreated())
                .andReturn();
        String referenceId = objectMapper.readTree(reference.getResponse().getContentAsByteArray())
                .get("id").asText();
        assertThat(sessionJson(api, browser).at("/photoPublication/photos")).isEmpty();

        String firstPhotoId = uploadGeneralPhoto(api, browser, "sala.jpg");
        var withPhoto = sessionJson(api, browser);
        assertThat(withPhoto.at("/photoPublication/authorized").asBoolean()).isFalse();
        assertThat(textValues(withPhoto.at("/photoPublication/photos")))
                .containsExactly(firstPhotoId + ":0");
        assertThat(textValues(withPhoto.at("/photoPublication/photos")))
                .doesNotContain(referenceId + ":0");

        // Explicit refusal is stored separately and keeps the photos private.
        var refused = decidePublication(api, browser, false, withPhoto.path("photoPublication"));
        assertThat(refused.at("/authorized").asBoolean()).isFalse();
        assertThat(refused.at("/decidedAt").isTextual()).isTrue();
        assertThat(sessionJson(api, browser).at("/photoPublication/authorized").asBoolean()).isFalse();
        var savedAfterRefusal = saveDraftFor(token, browser, service, "Ambiente " + slug, 3.5, 4.2, null);
        assertThat(savedAfterRefusal.at("/photoPublication/authorized").asBoolean()).isFalse();
        assertThat(savedAfterRefusal.at("/photoPublication/decidedAt").asText())
                .isEqualTo(refused.at("/decidedAt").asText());

        // Explicit authorization is tied to the exact displayed version and files.
        var afterRefusal = sessionJson(api, browser);
        var authorized = decidePublication(api, browser, true, afterRefusal.path("photoPublication"));
        assertThat(authorized.at("/authorized").asBoolean()).isTrue();
        assertThat(authorized.at("/termsVersion").asText()).isEqualTo("fotos-2026-12-17");

        // Adding a new environment photo invalidates the earlier permission.
        ObjectNode staleAuthorization = publicationRequest(true, afterRefusal.path("photoPublication"),
                authorized.at("/version").asLong());
        String secondPhotoId = uploadGeneralPhoto(api, browser, "sala-2.jpg");
        var afterAddition = sessionJson(api, browser);
        assertThat(afterAddition.at("/photoPublication/authorized").asBoolean()).isFalse();
        assertThat(textValues(afterAddition.at("/photoPublication/photos")))
                .containsExactlyInAnyOrder(firstPhotoId + ":0", secondPhotoId + ":0");
        mvc.perform(put(publicationUrl).cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON).content(staleAuthorization.toString()))
                .andExpect(status().isConflict());

        // Authorizing the updated set and submitting preserves the separate decision.
        ObjectNode validAfterAddition = publicationRequest(true, afterAddition.path("photoPublication"),
                null);
        mvc.perform(put(publicationUrl).cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON).content(validAfterAddition.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authorized").value(true));
        var submitted = json(submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andReturn());
        String briefingId = submitted.at("/briefingId").asText();
        int submittedRevision = submitted.at("/revision").asInt();
        assertThat(submitted.at("/photoPublication/authorized").asBoolean()).isTrue();
        assertThat(textValues(submitted.at("/photoPublication/photos")))
                .containsExactlyInAnyOrder(firstPhotoId + ":0", secondPhotoId + ":0");

        // Withdrawal after submission does not change the review state or content.
        var revoked = decidePublication(api, browser, false, submitted.path("photoPublication"));
        assertThat(revoked.at("/authorized").asBoolean()).isFalse();
        mvc.perform(put(publicationUrl).cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON).content(validAfterAddition.toString()))
                .andExpect(status().isConflict());
        var afterRevoke = sessionJson(api, browser);
        assertThat(afterRevoke.at("/status").asText()).isEqualTo("AWAITING_REVIEW");
        assertThat(afterRevoke.at("/revision").asInt()).isEqualTo(submittedRevision);
        assertThat(afterRevoke.at("/photoPublication/authorized").asBoolean()).isFalse();

        // A correction that replaces a photo invalidates the previous permission again.
        reviewWithFields(briefingId, "CHANGES_REQUESTED",
                List.of("Substitua a foto principal."), List.of("PHOTOS"))
                .andExpect(status().isOk());
        var afterReview = sessionJson(api, browser);
        decidePublication(api, browser, true, afterReview.path("photoPublication"));
        var authorizedBeforeReplace = sessionJson(api, browser);
        ObjectNode beforeReplace = publicationRequest(true, authorizedBeforeReplace.path("photoPublication"), null);
        byte[] replacement = jpeg();
        replacement[replacement.length - 1] = 0x02;
        replaceFile(token, browser, firstPhotoId, "sala-nova.jpg", "image/jpeg", replacement)
                .andExpect(status().isOk());
        var afterReplace = sessionJson(api, browser);
        assertThat(afterReplace.at("/status").asText()).isEqualTo("CHANGES_REQUESTED");
        assertThat(afterReplace.at("/photoPublication/authorized").asBoolean()).isFalse();
        assertThat(textValues(afterReplace.at("/photoPublication/photos")))
                .containsExactlyInAnyOrder(firstPhotoId + ":1", secondPhotoId + ":0");
        mvc.perform(put(publicationUrl).cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON).content(beforeReplace.toString()))
                .andExpect(status().isConflict());

        // Re-authorizing the replaced set survives resubmission and reaches the panel.
        var afterReplaceChoice = decidePublication(api, browser, true, afterReplace.path("photoPublication"));
        ObjectNode staleAfterReplace = publicationRequest(true, afterReplace.path("photoPublication"), null);
        var resubmitted = json(submit(token, browser)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.photoPublication.authorized").value(true))
                .andReturn());
        assertThat(textValues(resubmitted.at("/photoPublication/photos")))
                .containsExactlyInAnyOrder(firstPhotoId + ":1", secondPhotoId + ":0");
        mvc.perform(put(publicationUrl).cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON).content(staleAfterReplace.toString()))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.photoPublication.authorized").value(true))
                .andExpect(jsonPath("$.photoPublication.termsVersion").value("fotos-2026-12-17"))
                .andExpect(jsonPath("$.attachments.length()").value(3));

        // Withdrawal after approval leaves approval and scheduling untouched.
        reviewWithFields(briefingId, "APPROVED", List.of(), List.of())
                .andExpect(status().isOk());
        var approved = sessionJson(api, browser);
        assertThat(approved.at("/status").asText()).isEqualTo("APPROVED");
        assertThat(approved.at("/readyForScheduling").asBoolean()).isTrue();
        assertThat(approved.at("/photoPublication/authorized").asBoolean()).isTrue();
        var approvedRevision = approved.at("/revision").asInt();
        var revokedAfterApproval = decidePublication(api, browser, false,
                approved.path("photoPublication"));
        assertThat(revokedAfterApproval.at("/authorized").asBoolean()).isFalse();
        mvc.perform(put(publicationUrl).cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON).content(staleAfterReplace.toString()))
                .andExpect(status().isConflict());
        var finalState = sessionJson(api, browser);
        assertThat(finalState.at("/status").asText()).isEqualTo("APPROVED");
        assertThat(finalState.at("/readyForScheduling").asBoolean()).isTrue();
        assertThat(finalState.at("/revision").asInt()).isEqualTo(approvedRevision);
        assertThat(finalState.at("/photoPublication/authorized").asBoolean()).isFalse();
        assertThat(afterReplaceChoice.at("/authorized").asBoolean()).isTrue();
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.photoPublication.authorized").value(false));
    }

    private JsonNode sessionJson(String api, Cookie browser) throws Exception {
        return json(mvc.perform(get(api + "/session").cookie(browser))
                .andExpect(status().isOk())
                .andReturn());
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private static List<String> textValues(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }

    private ObjectNode publicationRequest(boolean authorized, JsonNode publication, Long version) {
        ObjectNode payload = objectMapper.createObjectNode().put("authorized", authorized);
        payload.put("termsVersion", publication.path("termsVersion").asText());
        payload.put("version", version == null ? publication.path("version").asLong() : version);
        payload.set("photos", publication.path("photos").deepCopy());
        return payload;
    }

    private JsonNode decidePublication(String api, Cookie browser, boolean authorized,
                                       JsonNode publication) throws Exception {
        ObjectNode payload = publicationRequest(authorized, publication, null);
        return json(mvc.perform(put(api + "/photo-publication").cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON).content(payload.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(authorized))
                .andExpect(jsonPath("$.decidedAt").isNotEmpty())
                .andReturn());
    }

    private String uploadGeneralPhoto(String api, Cookie browser, String filename) throws Exception {
        MvcResult uploaded = mvc.perform(multipart(api + "/files")
                        .file(new MockMultipartFile("file", filename, "image/jpeg", jpeg()))
                        .param("kind", "PHOTO").cookie(browser))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(uploaded.getResponse().getContentAsByteArray()).get("id").asText();
    }

    private static String uploadQuestionFor(String service) {
        return switch (service) {
            case "DECOR_PINTURA" -> "s5-q6";
            case "DECOR_FACHADA" -> "s5-q5";
            default -> "s5-q7";
        };
    }

    private ResultActions submit(String token, Cookie browser) throws Exception {
        return mvc.perform(post(briefingPath(token) + "/api/submission").cookie(browser));
    }

    private ResultActions review(String briefingId, String decision, List<String> missingItems)
            throws Exception {
        return reviewAs(ARCHITECT_TOKEN, briefingId, decision, missingItems);
    }

    private ResultActions reviewAs(String token, String briefingId, String decision,
                                   List<String> missingItems) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "decision", decision, "missingItems", missingItems));
        return mvc.perform(post("/api/briefing/architect/" + briefingId + "/review")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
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

    private ResultActions reviewWithQuestions(String briefingId, String decision,
                                              List<String> missingItems,
                                              List<String> correctionFields,
                                              List<String> correctionQuestionIds) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "decision", decision, "missingItems", missingItems,
                "correctionFields", correctionFields,
                "correctionQuestionIds", correctionQuestionIds));
        return mvc.perform(post("/api/briefing/architect/" + briefingId + "/review")
                .header("Authorization", "Bearer " + ARCHITECT_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String briefingId(String json) {
        try {
            return objectMapper.readTree(json).get("briefingId").asText();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private List<SimpleMailMessage> internalEmails() {
        ArgumentCaptor<SimpleMailMessage> captured = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender, atLeast(0)).send(captured.capture());
        return captured.getAllValues();
    }

    private void saveDraft(String token, Cookie browser, String environment, Number width,
                           Number length, String notes) throws Exception {
        saveDraftFor(token, browser, "DECOR_INTERIORES", environment, width, length, notes);
    }

    private JsonNode saveDraftFor(String token, Cookie browser, String service, String environment,
                                  Number width, Number length, String notes) throws Exception {
        return json(saveDraftAttempt(token, browser, service, environment, width, length, notes)
                .andExpect(status().isOk())
                .andReturn());
    }

    private ResultActions saveDraftAttempt(String token, Cookie browser, String environment,
                                           Number width, Number length, String notes)
            throws Exception {
        return saveDraftAttempt(token, browser, "DECOR_INTERIORES", environment, width, length, notes);
    }

    private ResultActions saveDraftAttempt(String token, Cookie browser, String service,
                                           String environment, Number width, Number length, String notes)
            throws Exception {
        StringBuilder body = new StringBuilder("{");
        body.append("\"environmentName\":\"").append(environment).append("\",")
                .append("\"widthMeters\":").append(width).append(",")
                .append("\"lengthMeters\":").append(length);
        if (notes != null) {
            body.append(",\"notes\":\"").append(notes).append("\"");
        }
        body.append(",\"answers\":")
                .append(BriefingFormFixtures.requiredAnswersJson(objectMapper, service))
                .append("}");
        return mvc.perform(put(briefingPath(token) + "/api/draft")
                .cookie(browser)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.toString()));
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
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(APP_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }

    private ResultActions replaceFile(String token, Cookie browser, String fileId, String filename,
                                      String contentType, byte[] bytes) throws Exception {
        var request = multipart(briefingPath(token) + "/api/files/" + fileId)
                .file(new MockMultipartFile("file", filename, contentType, bytes))
                .cookie(browser);
        request.with(servletRequest -> {
            servletRequest.setMethod("PUT");
            return servletRequest;
        });
        return mvc.perform(request);
    }

    private long storedFileCount() throws IOException {
        try (var paths = Files.list(STORAGE)) {
            return paths.filter(Files::isRegularFile).count();
        }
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

    private ResultActions uploadAs(String token, Cookie browser, String kind, String questionId,
                                   String filename, String contentType, byte[] bytes) throws Exception {
        return mvc.perform(multipart(briefingPath(token) + "/api/files")
                .file(new MockMultipartFile("file", filename, contentType, bytes))
                .param("kind", kind)
                .param("questionId", questionId)
                .cookie(browser));
    }

    private JointCharge jointReleased(String firstToken, String secondToken) {
        JointChargeItemDraft sala = jointItem("unit-joint-sala", "Sala");
        JointChargeItemDraft quarto = jointItem("unit-joint-quarto", "Quarto");
        JointCharge pending = JointCharge.pendingCreation("joint-charge-live", "poc:ana", "conv-joint",
                List.of(sala, quarto),
                Map.of(sala.contractingUnitId(), sha256(firstToken),
                        quarto.contractingUnitId(), sha256(secondToken)),
                "idem-joint", START);
        JointCharge active = jointCharges.create(pending.activate(new AsaasPixCharge("pay-joint", "PENDING",
                "https://fixtures.urbana.local/invoice/joint", "pix-payload", "pix-image",
                START.plus(Duration.ofDays(1))), START));
        active = jointCharges.save(active.makeCurrent(START));
        addresses.remember("poc:ana", CUSTOMER_PHONE);
        return jointCharges.save(active.release(START));
    }

    private static JointChargeItemDraft jointItem(String unitId, String environment) {
        return new JointChargeItemDraft(unitId, "conv-joint", "DECOR_INTERIORES", "Decor Interiores",
                environment, "env-" + unitId, "terms-" + unitId, TERMS_URL, "v1",
                "acc-msg-" + unitId, "acc-event-" + unitId, "Aceito os termos", START,
                new BigDecimal("400.00"));
    }

    private PaymentCharge releasedCharge(String contactId, String unitId, String token) {
        return releasedCharge(contactId, unitId, "DECOR_INTERIORES", token);
    }

    private PaymentCharge releasedCharge(String contactId, String unitId, String service, String token) {
        BigDecimal amount = switch (service) {
            case "DECOR_PINTURA" -> new BigDecimal("250.00");
            case "DECOR_FACHADA" -> new BigDecimal("350.00");
            case "DECOR_REFORMA" -> new BigDecimal("450.00");
            default -> new BigDecimal("400.00");
        };
        String terms = TERMS_URL.replace("decor-interiores",
                service.substring("DECOR_".length()).toLowerCase(java.util.Locale.ROOT));
        PaymentCharge pending = PaymentCharge.pendingCreation("charge-" + unitId, "conversation-" + unitId,
                contactId, unitId, service, "terms-" + unitId, terms,
                amount, sha256(token), "idem-" + unitId, START);
        PaymentCharge active = charges.save(charges.create(pending).activate(new AsaasPixCharge("pay-" + unitId, "PENDING",
                "https://fixtures.urbana.local/invoice/" + unitId, "pix-payload", "pix-image",
                START.plus(Duration.ofDays(1))), START));
        addresses.remember(contactId, CUSTOMER_PHONE);
        return charges.save(active.release("RECEIVED", START));
    }

    private static String briefingPath(String token) {
        return "/briefing/" + token;
    }

    private static byte[] jpeg() {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 'J', 'F', 'I',
                'F', 0x00, 0x01};
    }

    private static byte[] pdf() {
        return "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n"
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] mp4() {
        return new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'm', 'p', '4', '2'};
    }

    private static byte[] mp4Replacement() {
        return mp4Replacement((byte) 0);
    }

    private static byte[] mp4Replacement(byte marker) {
        byte[] bytes = mp4Bytes(16);
        bytes[12] = marker;
        return bytes;
    }

    private static byte[] mp4Bytes(int size) {
        byte[] bytes = new byte[Math.max(size, 12)];
        bytes[3] = 0x18;
        bytes[4] = 'f';
        bytes[5] = 't';
        bytes[6] = 'y';
        bytes[7] = 'p';
        bytes[8] = 'm';
        bytes[9] = 'p';
        bytes[10] = '4';
        bytes[11] = '2';
        return bytes;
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
    static class TestClockAndAddressConfiguration {
        @Bean
        @Primary
        MutableClock briefingReviewTestClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        ChannelAddressGateway briefingReviewTestAddresses() {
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
