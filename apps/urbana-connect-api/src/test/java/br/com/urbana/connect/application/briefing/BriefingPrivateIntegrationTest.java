package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.conversation.ConversationFlowService;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Public API seam for T04. The payment release, the WhatsApp sender and the
 * architect identity are exercised through the same HTTP boundaries used in
 * production; Mongo is isolated and no external provider is called.
 */
@SpringBootTest(properties = {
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
        "operator.panel.api-token=operator-secret-not-for-briefing"
})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class BriefingPrivateIntegrationTest {
    private static final Instant START = Instant.parse("2026-11-19T12:00:00Z");
    private static final String TERMS_URL = "https://fixtures.urbana.local/terms/decor-interiores";
    private static final String CUSTOMER_PHONE = "5511999999999";
    private static final String OTHER_PHONE = "5511888888888";
    private static final String ARCHITECT_TOKEN = "arch-demo-token";
    private static final String OTHER_ARCHITECT_TOKEN = "arch-other-token";
    private static final String APP_SECRET = "test-meta-app-secret-0123456789abcdef";
    private static final String VERIFY_TOKEN = "test-subscribe-verify-token";

    private static final Path STORAGE;
    static {
        try {
            STORAGE = Files.createTempDirectory("urbana-briefing-test-");
        } catch (IOException failure) {
            throw new IllegalStateException("unable to create briefing test storage", failure);
        }
    }

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp73"));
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
    private MutableClock clock;

    @MockitoBean
    private WhatsAppMessageGateway whatsapp;

    @MockitoBean
    private ConversationFlowService conversationFlowService;

    @BeforeEach
    void resetState() {
        for (String collection : new String[]{"payment_charges", "briefing_drafts", "briefing_attachments",
                "briefing_access_challenges", "briefing_access_sessions"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        clock.set(START);
        ((MemoryAddresses) addresses).clear();
    }

    @Test
    void paymentThatIsNotReleasedShowsNoFormAndCannotStartVerification() throws Exception {
        String token = "unpaid-token";
        releasedCharge("poc:unpaid", "unit-unpaid", token, false);

        mvc.perform(get(briefingPath(token)))
                .andExpect(status().isLocked())
                .andExpect(content().string(containsString("bloqueado")))
                .andExpect(content().string(not(containsString("<form"))))
                .andExpect(content().string(not(containsString("type=\"file\""))));

        mvc.perform(post(briefingPath(token) + "/api/verification"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.error").value("PAYMENT_NOT_RELEASED"));
    }

    @Test
    void aFreshBrowserMustProveTheContractingWhatsAppAndLinkAloneNeverShowsDraft() throws Exception {
        String token = "released-token";
        releasedCharge("poc:ana", "unit-ana", token, true);

        Cookie firstBrowser = browserCookie(token);
        String code = verificationCode(token, firstBrowser);
        sendWhatsAppFrom(CUSTOMER_PHONE, code);

        mvc.perform(get(briefingPath(token) + "/api/session").cookie(firstBrowser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.briefingId").isNotEmpty())
                .andExpect(jsonPath("$.serviceType").value("DECOR_INTERIORES"));

        // A forwarded link in another browser gets an independent, unverified
        // shell: it can request a code, but it cannot read or write the draft.
        Cookie secondBrowser = browserCookie(token);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(secondBrowser))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("WHATSAPP_VERIFICATION_REQUIRED"));
        mvc.perform(get(briefingPath(token) + "/api/session"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(secondBrowser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"environmentName":"invasao","widthMeters":1,"lengthMeters":1}
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void onlyThePhoneStoredForTheContractingContactCanCompleteVerification() throws Exception {
        String token = "phone-bound-token";
        releasedCharge("poc:ana", "unit-phone", token, true);
        Cookie browser = browserCookie(token);
        String code = verificationCode(token, browser);

        sendWhatsAppFrom(OTHER_PHONE, code);

        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(conversationFlowService, whatsapp);
    }

    @Test
    void verificationCodeExpiresAndWrongAttemptsAreBounded() throws Exception {
        String token = "bounded-token";
        releasedCharge("poc:ana", "unit-bounded", token, true);
        Cookie browser = browserCookie(token);
        String code = verificationCode(token, browser);
        String publicRef = code.split("-")[1];

        for (int attempt = 1; attempt <= 3; attempt++) {
            sendWhatsAppFrom(CUSTOMER_PHONE, "BRF-" + publicRef + "-AAAAAA");
        }
        sendWhatsAppFrom(CUSTOMER_PHONE, code);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isUnauthorized());

        // A newly requested challenge still expires on its own.
        String freshCode = verificationCode(token, browser);
        clock.advance(Duration.ofMinutes(11));
        sendWhatsAppFrom(CUSTOMER_PHONE, freshCode);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void customerSavesAnswersMeasuresAndPhotosAndResumesTheSameDraftFromTheSameLink() throws Exception {
        String token = "resume-token";
        releasedCharge("poc:ana", "unit-resume", token, true);
        Cookie browser = verifiedBrowser(token);

        mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "environmentName":"Sala",
                                  "widthMeters":3.5,
                                  "lengthMeters":4.2,
                                  "ceilingMeters":2.7,
                                  "notes":"A porta fica à direita da janela."
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.environmentName").value("Sala"))
                .andExpect(jsonPath("$.draft.widthMeters").value(3.5))
                .andExpect(jsonPath("$.draft.lengthMeters").value(4.2))
                .andExpect(jsonPath("$.draft.notes").value("A porta fica à direita da janela."));

        JsonNode uploaded = upload(token, browser, "PHOTO", "foto-sala.jpg", "image/jpeg", jpeg());
        String fileId = uploaded.get("id").asText();

        // Same browser + same link resumes the draft with its attachment.
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.environmentName").value("Sala"))
                .andExpect(jsonPath("$.attachments[0].id").value(fileId))
                .andExpect(jsonPath("$.attachments[0].kind").value("PHOTO"))
                .andExpect(jsonPath("$.requirements.minPhotos").value(1))
                .andExpect(jsonPath("$.requirements.videoRequired").value(false));

        mvc.perform(get(briefingPath(token) + "/api/files/" + fileId).cookie(browser))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(content().bytes(jpeg()));

        // A new browser can resume the same draft only after proving the same
        // contracting WhatsApp number.
        Cookie secondBrowser = verifiedBrowser(token);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(secondBrowser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.environmentName").value("Sala"))
                .andExpect(jsonPath("$.attachments[0].id").value(fileId));

        mvc.perform(get(briefingPath(token) + "/api/files/" + fileId))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(conversationFlowService, whatsapp);
    }

    @Test
    void videoIsOptionalAndFileTypesAndSizesAreBounded() throws Exception {
        String token = "files-token";
        releasedCharge("poc:ana", "unit-files", token, true);
        Cookie browser = verifiedBrowser(token);

        upload(token, browser, "VIDEO", "sala.mp4", "video/mp4", mp4());

        mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", "nota.jpg", "image/jpeg",
                                "texto que nao e imagem".getBytes(StandardCharsets.UTF_8)))
                        .param("kind", "PHOTO")
                        .cookie(browser))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error").value("UNSUPPORTED_FILE_TYPE"));

        byte[] tooLarge = new byte[5000];
        tooLarge[0] = (byte) 0xFF;
        tooLarge[1] = (byte) 0xD8;
        tooLarge[2] = (byte) 0xFF;
        mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", "grande.jpg", "image/jpeg", tooLarge))
                        .param("kind", "PHOTO")
                        .cookie(browser))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error").value("FILE_TOO_LARGE"));

        for (int index = 1; index <= 9; index++) {
            upload(token, browser, "PHOTO", "foto-" + index + ".jpg", "image/jpeg", jpeg());
        }
        mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", "foto-10.jpg", "image/jpeg", jpeg()))
                        .param("kind", "PHOTO")
                        .param("questionId", BriefingFormFixtures.measurementQuestionId())
                        .cookie(browser))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ATTACHMENT_LIMIT_REACHED"));
    }

    @Test
    void jointChargeItemLinksUseTheSharedReleasedAccessAndKeepUnitsIsolated() throws Exception {
        String salaToken = "joint-sala-token";
        String quartoToken = "joint-quarto-token";
        jointReleased("poc:ana", salaToken, quartoToken);

        Cookie salaBrowser = verifiedBrowser(salaToken);
        JsonNode salaState = saveMinimalDraft(salaToken, salaBrowser);
        assertThat(salaState.get("draft").get("environmentName").asText()).isEqualTo("Sala");
        String salaFile = upload(salaToken, salaBrowser, "PHOTO", "sala.jpg", "image/jpeg", jpeg())
                .get("id").asText();

        Cookie quartoBrowser = verifiedBrowser(quartoToken);
        mvc.perform(get(briefingPath(quartoToken) + "/api/session").cookie(quartoBrowser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.environmentName").value("Quarto"))
                .andExpect(jsonPath("$.attachments").isEmpty());

        // The token and session belong to the same joint charge, but the
        // attachment is only retrievable through the unit that owns it.
        mvc.perform(get(briefingPath(quartoToken) + "/api/files/" + salaFile).cookie(quartoBrowser))
                .andExpect(status().isNotFound());
    }

    @Test
    void anotherCustomersVerifiedBrowserCannotReadOrWriteThisBriefing() throws Exception {
        String firstToken = "customer-one";
        String secondToken = "customer-two";
        releasedCharge("poc:ana", "unit-one", firstToken, true);
        addresses.remember("poc:bia", OTHER_PHONE);
        releasedCharge("poc:bia", "unit-two", secondToken, true);

        Cookie firstBrowser = verifiedBrowser(firstToken);
        JsonNode state = saveMinimalDraft(firstToken, firstBrowser);
        String firstBriefingId = state.get("briefingId").asText();
        String fileId = upload(firstToken, firstBrowser, "PHOTO", "foto.jpg", "image/jpeg", jpeg())
                .get("id").asText();

        Cookie secondBrowser = verifiedBrowser(secondToken, OTHER_PHONE);

        mvc.perform(get(briefingPath(firstToken) + "/api/session").cookie(secondBrowser))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(briefingPath(firstToken) + "/api/files/" + fileId).cookie(secondBrowser))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/briefing/architect/" + firstBriefingId + "/files/" + fileId)
                        .header("Authorization", "Bearer " + OTHER_ARCHITECT_TOKEN))
                .andExpect(status().isNotFound());
    }

    @Test
    void architectResponsibleReadsWithOwnIdentityAndBlanketOperatorTokenIsRejected() throws Exception {
        String token = "architect-token";
        releasedCharge("poc:ana", "unit-architect", token, true);
        Cookie browser = verifiedBrowser(token);
        JsonNode state = saveMinimalDraft(token, browser);
        String briefingId = state.get("briefingId").asText();
        String fileId = upload(token, browser, "PHOTO", "foto.jpg", "image/jpeg", jpeg())
                .get("id").asText();

        mvc.perform(get("/api/briefing/architect/" + briefingId))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer operator-secret-not-for-briefing"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/briefing/architect/" + briefingId + "/files/" + fileId)
                        .header("Authorization", "Bearer operator-secret-not-for-briefing"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + OTHER_ARCHITECT_TOKEN))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/briefing/architect/" + briefingId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.environmentName").value("Sala"))
                .andExpect(jsonPath("$.attachments[0].id").value(fileId));
        mvc.perform(get("/api/briefing/architect/" + briefingId + "/files/" + fileId)
                        .header("Authorization", "Bearer " + ARCHITECT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(content().bytes(jpeg()));
    }

    @Test
    void aVerifiedBrowserSessionAlsoExpires() throws Exception {
        String token = "session-expiry-token";
        releasedCharge("poc:ana", "unit-session-expiry", token, true);
        Cookie browser = verifiedBrowser(token);

        clock.advance(Duration.ofDays(8));

        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("WHATSAPP_VERIFICATION_REQUIRED"));
    }

    @Test
    void missingStoredWhatsAppAddressFailsClosedBeforeAnyChallengeIsIssued() throws Exception {
        String token = "missing-address-token";
        releasedCharge("poc:sem-endereco", "unit-missing-address", token, true);
        Cookie browser = browserCookie(token);

        mvc.perform(post(briefingPath(token) + "/api/verification").cookie(browser))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("VERIFICATION_UNAVAILABLE"));
    }

    @Test
    void signedLegitimateNonVerificationMessageStillRoutesToTheChat() throws Exception {
        sendSignedWhatsAppFrom(CUSTOMER_PHONE, "Olá, preciso de ajuda com o ambiente.");

        verify(conversationFlowService).handleIncomingMessage(any(), any());
        verifyNoInteractions(whatsapp);
    }

    @Test
    void unsignedOrTamperedWhatsAppCannotVerifyOrSeedAnAddress() throws Exception {
        String token = "signature-only-token";
        releasedCharge("poc:ana", "unit-signature-only", token, true);
        Cookie browser = browserCookie(token);
        String code = verificationCode(token, browser);
        MemoryAddresses memory = (MemoryAddresses) addresses;

        memory.clear();
        sendUnsignedWhatsAppFrom(CUSTOMER_PHONE, code);
        // An unsigned malformed body must be rejected by the signature gate,
        // not parsed into a 400 by the JSON layer.
        mvc.perform(post("/api/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isForbidden());
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isUnauthorized());
        assertThat(memory.isEmpty()).as("unsigned payload must not map an address").isTrue();

        // Re-bind the legitimate address so a tampered payload would verify if
        // the filter accepted it. Exact-byte validation must reject it anyway.
        memory.remember("poc:ana", CUSTOMER_PHONE);
        sendTamperedSignedWhatsAppFrom(CUSTOMER_PHONE, code);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(conversationFlowService);

        // The rejected attempts did not consume the challenge or the address.
        sendSignedWhatsAppFrom(CUSTOMER_PHONE, code);
        mvc.perform(get(briefingPath(token) + "/api/session").cookie(browser))
                .andExpect(status().isOk());
    }

    @Test
    void signatureSecretIsNotLogged(CapturedOutput output) throws Exception {
        String token = "telemetry-secret-token";
        releasedCharge("poc:ana", "unit-telemetry-secret", token, true);
        Cookie browser = browserCookie(token);
        String code = verificationCode(token, browser);
        sendSignedWhatsAppFrom(CUSTOMER_PHONE, code);

        assertThat(output.getOut() + output.getErr())
                .doesNotContain(APP_SECRET)
                .doesNotContain(VERIFY_TOKEN)
                .doesNotContain("sha256=")
                .doesNotContain(code);
    }

    @Test
    void theVerificationCodeAndBrowserTokenNeverAppearInTelemetry(CapturedOutput output) throws Exception {
        String token = "telemetry-token";
        releasedCharge("poc:ana", "unit-telemetry", token, true);
        Cookie browser = browserCookie(token);
        String code = verificationCode(token, browser);
        sendWhatsAppFrom(CUSTOMER_PHONE, code);

        assertThat(output.getOut() + output.getErr())
                .doesNotContain(code)
                .doesNotContain(token)
                .doesNotContain(CUSTOMER_PHONE)
                .doesNotContain(browser.getValue());
    }

    @Test
    void pageIsReleasedOnlyForTheCorrectReleasedChargeAndExposesNoReviewAction() throws Exception {
        String token = "page-token";
        releasedCharge("poc:ana", "unit-page", token, true);

        mvc.perform(get(briefingPath(token)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Briefing privado")))
                .andExpect(content().string(containsString("Pagamento confirmado")))
                .andExpect(content().string(not(containsString("<form"))))
                .andExpect(content().string(not(containsString("type=\"file\""))))
                .andExpect(content().string(not(containsString("Enviar para revisão"))))
                .andExpect(cookie().httpOnly("BRIEFING_BROWSER", true))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));

        mvc.perform(get("/briefing/unknown-token"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("<form"))));
    }

    @Test
    void architectAuthenticationIsDefaultDenyWithoutALocalPrincipal() {
        BriefingArchitectAuthenticator deny = new DenyAllBriefingArchitectAuthenticator();
        assertThat(deny.authenticate("Bearer anything")).isEmpty();
        assertThat(deny.authenticate(null)).isEmpty();
    }

    private JsonNode saveMinimalDraft(String token, Cookie browser) throws Exception {
        MvcResult result = mvc.perform(put(briefingPath(token) + "/api/draft")
                        .cookie(browser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"environmentName":"Sala","widthMeters":3,"lengthMeters":4}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private Cookie verifiedBrowser(String token) throws Exception {
        return verifiedBrowser(token, CUSTOMER_PHONE);
    }

    private Cookie verifiedBrowser(String token, String phone) throws Exception {
        Cookie browser = browserCookie(token);
        String code = verificationCode(token, browser);
        sendWhatsAppFrom(phone, code);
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
        assertThat(cookie.isHttpOnly()).isTrue();
        return cookie;
    }

    private String verificationCode(String token, Cookie browser) throws Exception {
        MvcResult result = mvc.perform(post(briefingPath(token) + "/api/verification").cookie(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").isNotEmpty())
                .andExpect(jsonPath("$.maskedPhone").isNotEmpty())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("code").asText();
    }

    private void sendWhatsAppFrom(String phone, String code) throws Exception {
        sendSignedWhatsAppFrom(phone, code);
    }

    private void sendSignedWhatsAppFrom(String phone, String text) throws Exception {
        String payload = whatsAppPayload(phone, text);
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        mvc.perform(post("/api/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature(body))
                        .content(body))
                .andExpect(status().isOk());
    }

    private void sendUnsignedWhatsAppFrom(String phone, String text) throws Exception {
        mvc.perform(post("/api/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(whatsAppPayload(phone, text)))
                .andExpect(status().isForbidden());
    }

    private void sendTamperedSignedWhatsAppFrom(String phone, String text) throws Exception {
        String original = whatsAppPayload(phone, text);
        String tampered = original.replace("}", " }");
        mvc.perform(post("/api/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature(original.getBytes(StandardCharsets.UTF_8)))
                        .content(tampered.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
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

    private JsonNode upload(String token, Cookie browser, String kind, String filename, String contentType,
                            byte[] bytes) throws Exception {
        MvcResult result = mvc.perform(multipart(briefingPath(token) + "/api/files")
                        .file(new MockMultipartFile("file", filename, contentType, bytes))
                        .param("kind", kind)
                        .param("questionId", BriefingFormFixtures.measurementQuestionId())
                        .cookie(browser))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private JointCharge jointReleased(String contactId, String firstToken, String secondToken) {
        JointChargeItemDraft sala = jointItem("unit-joint-sala", "Sala");
        JointChargeItemDraft quarto = jointItem("unit-joint-quarto", "Quarto");
        JointCharge pending = JointCharge.pendingCreation("joint-charge-live", contactId, "conv-joint",
                List.of(sala, quarto),
                Map.of(sala.contractingUnitId(), sha256(firstToken),
                        quarto.contractingUnitId(), sha256(secondToken)),
                "idem-joint", START);
        JointCharge active = jointCharges.create(pending.activate(new AsaasPixCharge("pay-joint", "PENDING",
                "https://fixtures.urbana.local/invoice/joint", "pix-payload", "pix-image",
                START.plus(Duration.ofDays(1))), START));
        active = jointCharges.save(active.makeCurrent(START));
        addresses.remember(contactId, CUSTOMER_PHONE);
        return jointCharges.save(active.release(START));
    }

    private static JointChargeItemDraft jointItem(String unitId, String environment) {
        return new JointChargeItemDraft(unitId, "conv-joint", "DECOR_INTERIORES", "Decor Interiores",
                environment, "env-" + unitId, "terms-" + unitId, TERMS_URL, "v1",
                "acc-msg-" + unitId, "acc-event-" + unitId, "Aceito os termos", START,
                new BigDecimal("400.00"));
    }

    private PaymentCharge releasedCharge(String contactId, String unitId, String token, boolean released) {
        PaymentCharge pending = PaymentCharge.pendingCreation("charge-" + unitId, "conversation-" + unitId,
                contactId, unitId, "DECOR_INTERIORES", "terms-" + unitId, TERMS_URL,
                new BigDecimal("400.00"), sha256(token), "idem-" + unitId, START);
        PaymentCharge active = charges.save(charges.create(pending).activate(new AsaasPixCharge("pay-" + unitId, "PENDING",
                "https://fixtures.urbana.local/invoice/" + unitId, "pix-payload", "pix-image",
                START.plus(Duration.ofDays(1))), START));
        if (contactId.equals("poc:ana")) {
            addresses.remember(contactId, CUSTOMER_PHONE);
        }
        return released ? charges.save(active.release("RECEIVED", START)) : active;
    }

    private static String briefingPath(String token) {
        return "/briefing/" + token;
    }

    private static byte[] jpeg() {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 'J', 'F', 'I',
                'F', 0x00, 0x01};
    }

    private static byte[] mp4() {
        return new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'm', 'p', '4', '2', 0x00, 0x00,
                0x00, 0x00};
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
        MutableClock briefingTestClock() {
            return new MutableClock(START);
        }

        @Bean
        @Primary
        ChannelAddressGateway briefingTestAddresses() {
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

        boolean isEmpty() {
            return byContact.isEmpty();
        }
    }
}
