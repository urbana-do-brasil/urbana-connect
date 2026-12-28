package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorConversationMutationGuard;
import br.com.urbana.connect.application.operator.OperatorPanelException;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.MongoHumanAttendanceGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataHumanAttendanceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.bson.Document;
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
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static br.com.urbana.connect.interfaces.rest.operator.OperatorRaceTestSupport.observeBusyLease;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "operator.identity.enabled=true",
        "operator.identity.origin=https://panel.example.test",
        "hermes.poc.enabled=false",
        "operator.panel.enabled=false"
}, classes = {br.com.urbana.connect.UrbanaConnectApplication.class,
        OperatorConversationReleaseIntegrationTest.TimeConfig.class,
        OperatorConversationReleaseIntegrationTest.FailingGatewayConfig.class})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class OperatorConversationReleaseIntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";
    private static final String ACCOUNTS = "/api/operator/accounts";
    private static final String CONVERSATIONS = "/api/operator/conversations";
    private static final String CEO_EMAIL = "ceo@example.test";
    private static final String PASSWORD = "example long test password";
    private static final String ATTENDANT_A_ID = "attendant-release-0001";
    private static final String ATTENDANT_A_EMAIL = "atendente-a@example.test";
    private static final String ATTENDANT_B_ID = "attendant-release-0002";
    private static final String ATTENDANT_B_EMAIL = "atendente-b@example.test";
    private static final String ATTENDANT_PASSWORD = "attendant long test password";
    private static final String PASSWORD_HASH = new BCryptPasswordEncoder(12).encode(ATTENDANT_PASSWORD);
    private static final String REASON = "Ausência prolongada confirmada pela operação";

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-release-test"));
    }

    @MockitoBean
    WhatsAppMessageGateway whatsAppMessageGateway;

    @Autowired MockMvc mvc;
    @MockitoSpyBean MongoTemplate mongoTemplate;
    @Autowired OperatorIdentity identity;
    @Autowired ObjectMapper objectMapper;
    @Autowired MutableClock clock;
    @Autowired FailingOnceAttendanceGateway failingGateway;
    @Autowired OperatorConversationMutationGuard mutationGuard;

    @BeforeEach
    void resetDatabase() {
        clock.now = Instant.parse("2027-12-23T12:00:00Z");
        failingGateway.reset();
        for (String collection : new String[]{"reception_conversations", "reception_messages",
                "reception_human_attendance", "operator_accounts", "operator_sessions",
                "operator_login_limits", "operator_account_releases", "operator_conversation_locks"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        identity.bootstrapCeo(CEO_EMAIL, "CEO de teste", PASSWORD);
        insertAccount(ATTENDANT_A_ID, "Atendente A", ATTENDANT_A_EMAIL, "ATTENDANT");
        insertAccount(ATTENDANT_B_ID, "Atendente B", ATTENDANT_B_EMAIL, "ATTENDANT");
    }

    @Test
    void deactivationReleasesEachConversationOncePreservingHistoryHumanModeAndPausedUrba(
            CapturedOutput output) throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-a1", "poc:a1", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, base);
        saveAttendance("conv-a1", ATTENDANT_A_ID, base, base);
        saveMessage("msg-a1", "event-a1", "conv-a1", "poc:a1",
                "historico-a1-privado", base.plusSeconds(5));
        saveConversation("conv-a2", "poc:a2", "HUMAN", "orçamento",
                "DECOR_PINTURA", 3, base.plusSeconds(10));
        saveAttendance("conv-a2", ATTENDANT_A_ID, base.plusSeconds(10), base.plusSeconds(10));
        saveConversation("conv-b1", "poc:b1", "HUMAN", "reforma",
                "DECOR_REFORMA", 1, base.plusSeconds(20));
        saveAttendance("conv-b1", ATTENDANT_B_ID, base.plusSeconds(20), base.plusSeconds(20));
        saveConversation("conv-wait", "poc:wait", "HUMAN", "fachada",
                "DECOR_FACHADA", 4, base.plusSeconds(30));
        saveConversation("conv-ai", "poc:ai", "AI", null, null, 5, base.plusSeconds(40));
        Document conversationA1Before = mongoTemplate.findById("conv-a1", Document.class,
                "reception_conversations");
        Document conversationA2Before = mongoTemplate.findById("conv-a2", Document.class,
                "reception_conversations");
        Document messageBefore = mongoTemplate.findById("msg-a1", Document.class, "reception_messages");

        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        String ceoId = accountId(ceo);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        String tokenA = attendantA.getValue();

        mvc.perform(post(ACCOUNTS + "/" + ATTENDANT_A_ID + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.id").value(ATTENDANT_A_ID))
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.accessCode").doesNotExist());

        mvc.perform(get(SESSION).cookie(attendantA))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(CONVERSATIONS).cookie(attendantA))
                .andExpect(status().isUnauthorized());
        signInResponse(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD)
                .andExpect(status().isUnauthorized());

        assertThat(mongoTemplate.findById("conv-a1", Document.class, "reception_human_attendance")).isNull();
        assertThat(mongoTemplate.findById("conv-a2", Document.class, "reception_human_attendance")).isNull();
        Document remainingB = mongoTemplate.findById("conv-b1", Document.class,
                "reception_human_attendance");
        assertThat(remainingB).isNotNull();
        assertThat(remainingB.getString("operatorId")).isEqualTo(ATTENDANT_B_ID);
        assertThat(mongoTemplate.findById("conv-wait", Document.class, "reception_human_attendance")).isNull();

        assertThat(mongoTemplate.findById("conv-a1", Document.class, "reception_conversations"))
                .isEqualTo(conversationA1Before);
        assertThat(mongoTemplate.findById("conv-a2", Document.class, "reception_conversations"))
                .isEqualTo(conversationA2Before);
        assertThat(mongoTemplate.findById("msg-a1", Document.class, "reception_messages"))
                .isEqualTo(messageBefore);
        assertThat(conversationA1Before.getString("mode")).isEqualTo("HUMAN");
        assertThat(conversationA1Before.getString("resumeStatus")).isEqualTo("NONE");

        Document releaseJob = mongoTemplate.findById(ATTENDANT_A_ID, Document.class,
                "operator_account_releases");
        assertThat(releaseJob).isNotNull();
        assertThat(releaseJob.getString("status")).isEqualTo("COMPLETED");

        mvc.perform(get(CONVERSATIONS).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(3))
                .andExpect(jsonPath("$.conversations[?(@.contactId == 'poc:a1')].status")
                        .value(org.hamcrest.Matchers.hasItem("WAITING")));
        mvc.perform(get(CONVERSATIONS + "/poc:a1").cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.responsible").doesNotExist())
                .andExpect(jsonPath("$.conversation.mode").value("HUMAN"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.messages[0].text").value("historico-a1-privado"));

        mvc.perform(post(ACCOUNTS + "/" + ATTENDANT_A_ID + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("account_already_inactive"));
        assertThat(mongoTemplate.findById("conv-a1", Document.class, "reception_conversations"))
                .isEqualTo(conversationA1Before);

        mvc.perform(post(ACCOUNTS + "/" + ATTENDANT_A_ID + "/reactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true));
        mvc.perform(get(SESSION).cookie(attendantA))
                .andExpect(status().isUnauthorized());
        signInResponse(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD)
                .andExpect(status().isOk());
        Cookie fresh = signInCookie(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        mvc.perform(get(CONVERSATIONS).cookie(fresh))
                .andExpect(status().isOk());

        String audit = releaseAudit(output);
        assertThat(audit)
                .contains("event=operator_conversation_release")
                .contains("action=account_deactivate actorId=" + ceoId
                        + " subjectId=" + ATTENDANT_A_ID + " conversationRef=conv-a1 result=released")
                .contains("action=account_deactivate actorId=" + ceoId
                        + " subjectId=" + ATTENDANT_A_ID + " conversationRef=conv-a2 result=released")
                .contains("action=account_deactivate_summary actorId=" + ceoId
                        + " subjectId=" + ATTENDANT_A_ID + " conversationRef=- result=ok examined=2 released=2 skipped=0")
                .contains("at=2027-12-23T12:00:00Z")
                .doesNotContain("historico-a1-privado")
                .doesNotContain("poc:a1")
                .doesNotContain("poc:a2")
                .doesNotContain("poc:wait")
                .doesNotContain(ATTENDANT_A_EMAIL)
                .doesNotContain(ATTENDANT_B_EMAIL)
                .doesNotContain(CEO_EMAIL)
                .doesNotContain(ATTENDANT_PASSWORD)
                .doesNotContain(PASSWORD)
                .doesNotContain(PASSWORD_HASH)
                .doesNotContain(tokenA);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void individualReleaseRequiresCeoJustificationAndAuditsWithoutContentOrSecrets(
            CapturedOutput output) throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-release", "poc:release", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 4, base);
        saveAttendance("conv-release", ATTENDANT_A_ID, base, base);
        saveMessage("msg-release", "event-release", "conv-release", "poc:release",
                "conteudo-privado-release-123", base.plusSeconds(2));
        saveConversation("conv-ai", "poc:ai", "AI", null, null, 2, base.plusSeconds(10));
        saveConversation("conv-waiting", "poc:waiting", "HUMAN", "orçamento",
                "DECOR_PINTURA", 1, base.plusSeconds(20));
        Document conversationBefore = mongoTemplate.findById("conv-release", Document.class,
                "reception_conversations");
        Document messageBefore = mongoTemplate.findById("msg-release", Document.class,
                "reception_messages");

        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        String ceoId = accountId(ceo);
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        String token = attendant.getValue();

        mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                        .cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                        .header(HttpHeaders.ORIGIN, "https://other.example.test")
                        .cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendant)
                        .header("X-Operator-Id", "forged-operator-id")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("forbidden"));
        assertThat(mongoTemplate.findById("conv-release", Document.class, "reception_human_attendance"))
                .isNotNull();

        mvc.perform(post(CONVERSATIONS + "/poc!invalid/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("invalid_contact"));
        mvc.perform(post(CONVERSATIONS + "/poc:missing/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(post(CONVERSATIONS + "/poc:ai/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_HUMAN"));
        mvc.perform(post(CONVERSATIONS + "/poc:waiting/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ASSUMED"));

        for (String invalidBody : List.of("{}", "{\"reason\":\"   \"}", "{\"reason\":123}",
                "{\"reason\":\"ok\",\"actorId\":\"forged\"}",
                "{\"reason\":\"" + "x".repeat(501) + "\"}")) {
            mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                            .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(invalidBody))
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.error").value("invalid_request"));
        }
        mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        assertThat(mongoTemplate.findById("conv-release", Document.class, "reception_human_attendance"))
                .isNotNull();

        mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .header("X-Operator-Id", "forged-operator-id")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.contactId").value("poc:release"))
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.releasedAt").value("2027-12-23T12:00:00Z"));

        assertThat(mongoTemplate.findById("conv-release", Document.class, "reception_human_attendance"))
                .isNull();
        assertThat(mongoTemplate.findById("conv-release", Document.class, "reception_conversations"))
                .isEqualTo(conversationBefore);
        assertThat(mongoTemplate.findById("msg-release", Document.class, "reception_messages"))
                .isEqualTo(messageBefore);

        mvc.perform(get(CONVERSATIONS + "/poc:release").cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.responsible").doesNotExist())
                .andExpect(jsonPath("$.conversation.mode").value("HUMAN"))
                .andExpect(jsonPath("$.messages[0].text").value("conteudo-privado-release-123"));

        mvc.perform(post(CONVERSATIONS + "/poc:release/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ASSUMED"));

        String audit = releaseAudit(output);
        assertThat(audit)
                .contains("event=operator_conversation_release")
                .contains("action=release_conversation actorId=" + ceoId
                        + " subjectId=" + ATTENDANT_A_ID + " conversationRef=conv-release result=released")
                .contains("conversationRef=- result=not_found")
                .contains("conversationRef=conv-ai result=not_human")
                .contains("conversationRef=conv-waiting result=not_assumed")
                .contains("at=2027-12-23T12:00:00Z")
                .doesNotContain("conteudo-privado-release-123")
                .doesNotContain("poc:release")
                .doesNotContain("poc:missing")
                .doesNotContain(REASON)
                .doesNotContain("forged-operator-id")
                .doesNotContain(ATTENDANT_A_EMAIL)
                .doesNotContain(CEO_EMAIL)
                .doesNotContain(ATTENDANT_PASSWORD)
                .doesNotContain(PASSWORD)
                .doesNotContain(PASSWORD_HASH)
                .doesNotContain(token);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void refusesDeactivatingTheCeoItselfAndInvalidAccountTargetsWithoutChangingState() throws Exception {
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        String ceoId = accountId(ceo);
        Instant now = clock.instant();
        saveConversation("conv-ceo", "poc:ceo", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 1, now);
        saveAttendance("conv-ceo", ceoId, now, now);
        saveConversation("conv-attendant", "poc:attendant", "HUMAN", "orçamento",
                "DECOR_PINTURA", 1, now);
        saveAttendance("conv-attendant", ATTENDANT_A_ID, now, now);

        mvc.perform(post(ACCOUNTS + "/" + ceoId + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("ceo_protected"));
        mvc.perform(post(ACCOUNTS + "/missing-account/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("account_not_found"));
        mvc.perform(post(ACCOUNTS + "/" + ATTENDANT_A_ID + "/deactivate")
                        .cookie(ceo))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        mvc.perform(post(ACCOUNTS + "/" + ATTENDANT_A_ID + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(attendant))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));

        assertThat(mongoTemplate.findById("conv-ceo", Document.class, "reception_human_attendance"))
                .isNotNull();
        Document attendantAttendance = mongoTemplate.findById("conv-attendant", Document.class,
                "reception_human_attendance");
        assertThat(attendantAttendance).isNotNull();
        assertThat(attendantAttendance.getString("operatorId")).isEqualTo(ATTENDANT_A_ID);
        mvc.perform(get(SESSION).cookie(ceo)).andExpect(status().isOk());
        assertThat(mongoTemplate.findById(ceoId, Document.class, "operator_accounts").getBoolean("active"))
                .isTrue();
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void partialFailureKeepsDurableReleaseAndRepeatRecoversEachConversationOnce(CapturedOutput output)
            throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-p1", "poc:p1", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, base);
        saveAttendance("conv-p1", ATTENDANT_A_ID, base, base);
        saveMessage("msg-p1", "event-p1", "conv-p1", "poc:p1",
                "historico-p1-privado", base.plusSeconds(1));
        saveConversation("conv-p2", "poc:p2", "HUMAN", "orçamento",
                "DECOR_PINTURA", 3, base.plusSeconds(10));
        saveAttendance("conv-p2", ATTENDANT_A_ID, base.plusSeconds(10), base.plusSeconds(10));
        saveConversation("conv-b2", "poc:b2", "HUMAN", "reforma",
                "DECOR_REFORMA", 1, base.plusSeconds(20));
        saveAttendance("conv-b2", ATTENDANT_B_ID, base.plusSeconds(20), base.plusSeconds(20));
        Document convP1Before = mongoTemplate.findById("conv-p1", Document.class,
                "reception_conversations");
        Document convP2Before = mongoTemplate.findById("conv-p2", Document.class,
                "reception_conversations");

        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        String ceoId = accountId(ceo);
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        failingGateway.failOnReleaseCall(2);
        mvc.perform(post(ACCOUNTS + "/" + ATTENDANT_A_ID + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isInternalServerError())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("release_failed"));

        Document account = mongoTemplate.findById(ATTENDANT_A_ID, Document.class, "operator_accounts");
        assertThat(account.getBoolean("active")).isFalse();
        mvc.perform(get(SESSION).cookie(attendant)).andExpect(status().isUnauthorized());
        Document pendingJob = mongoTemplate.findById(ATTENDANT_A_ID, Document.class,
                "operator_account_releases");
        assertThat(pendingJob).isNotNull();
        assertThat(pendingJob.getString("status")).isEqualTo("PENDING");
        assertThat(countAttendances(ATTENDANT_A_ID)).isEqualTo(1);
        assertThat(mongoTemplate.findById("conv-b2", Document.class, "reception_human_attendance"))
                .isNotNull();

        mvc.perform(post(ACCOUNTS + "/" + ATTENDANT_A_ID + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("account_already_inactive"));

        assertThat(countAttendances(ATTENDANT_A_ID)).isZero();
        Document completedJob = mongoTemplate.findById(ATTENDANT_A_ID, Document.class,
                "operator_account_releases");
        assertThat(completedJob.getString("status")).isEqualTo("COMPLETED");
        assertThat(completedJob.getInteger("released")).isEqualTo(2);
        assertThat(completedJob.getInteger("attempts")).isEqualTo(2);
        assertThat(mongoTemplate.findById("conv-p1", Document.class, "reception_conversations"))
                .isEqualTo(convP1Before);
        assertThat(mongoTemplate.findById("conv-p2", Document.class, "reception_conversations"))
                .isEqualTo(convP2Before);
        Document message = mongoTemplate.findById("msg-p1", Document.class, "reception_messages");
        assertThat(message.getString("text")).isEqualTo("historico-p1-privado");

        mvc.perform(get(CONVERSATIONS).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(2))
                .andExpect(jsonPath("$.conversations[?(@.contactId == 'poc:p1')].status")
                        .value(org.hamcrest.Matchers.hasItem("WAITING")))
                .andExpect(jsonPath("$.conversations[?(@.contactId == 'poc:p2')].status")
                        .value(org.hamcrest.Matchers.hasItem("WAITING")));

        String audit = releaseAudit(output);
        assertThat(audit)
                .contains("action=account_deactivate actorId=" + ceoId
                        + " subjectId=" + ATTENDANT_A_ID + " conversationRef=conv-p1 result=released")
                .contains("action=account_deactivate actorId=" + ceoId
                        + " subjectId=" + ATTENDANT_A_ID + " conversationRef=conv-p2 result=released")
                .contains("action=account_deactivate_summary actorId=" + ceoId
                        + " subjectId=" + ATTENDANT_A_ID + " conversationRef=- result=error")
                .contains("action=account_deactivate_summary actorId=" + ceoId
                        + " subjectId=" + ATTENDANT_A_ID + " conversationRef=- result=ok");
        assertThat(countLines(audit, "conversationRef=conv-p1 result=released")).isEqualTo(1);
        assertThat(countLines(audit, "conversationRef=conv-p2 result=released")).isEqualTo(1);
        assertThat(audit)
                .doesNotContain("historico-p1-privado")
                .doesNotContain("poc:p1")
                .doesNotContain("poc:p2")
                .doesNotContain(ATTENDANT_A_EMAIL)
                .doesNotContain(CEO_EMAIL)
                .doesNotContain(ATTENDANT_PASSWORD)
                .doesNotContain(PASSWORD)
                .doesNotContain(PASSWORD_HASH);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void concurrentResponseAttemptIsSerializedWithDeactivationAndRejectedAfterRelease()
            throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-race-deact", "poc:race-deact", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, base);
        saveAttendance("conv-race-deact", ATTENDANT_A_ID, base, base);
        saveConversation("conv-race-release", "poc:race-release", "HUMAN", "orçamento",
                "DECOR_PINTURA", 3, base.plusSeconds(10));
        saveAttendance("conv-race-release", ATTENDANT_B_ID, base.plusSeconds(10),
                base.plusSeconds(10));
        Document conversationBefore = mongoTemplate.findById("conv-race-deact", Document.class,
                "reception_conversations");
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        CountDownLatch responseInside = new CountDownLatch(1);
        CountDownLatch allowResponseFinish = new CountDownLatch(1);
        CountDownLatch busyLease = observeBusyLease(mongoTemplate, "conv-race-deact");
        AtomicBoolean deactivationCompleted = new AtomicBoolean(false);
        AtomicBoolean responseBeforeDeactivation = new AtomicBoolean(false);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> response = pool.submit(() ->
                    mutationGuard.withActiveOwnership("conv-race-deact", ATTENDANT_A_ID, () -> {
                        responseInside.countDown();
                        try {
                            if (!allowResponseFinish.await(10, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("response wait timed out");
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(interrupted);
                        }
                        saveMessage("msg-race", "event-race", "conv-race-deact", "poc:race-deact",
                                "resposta-simulada-123", clock.instant());
                        responseBeforeDeactivation.set(!deactivationCompleted.get());
                        return "recorded";
                    }));
            assertThat(responseInside.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Integer> deactivation = pool.submit(() -> {
                int status = mvc.perform(post(ACCOUNTS + "/" + ATTENDANT_A_ID + "/deactivate")
                                .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                        .andReturn().getResponse().getStatus();
                deactivationCompleted.set(true);
                return status;
            });
            assertThat(busyLease.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(deactivation.isDone()).isFalse();
            allowResponseFinish.countDown();
            assertThat(response.get(10, TimeUnit.SECONDS)).isEqualTo("recorded");
            assertThat(deactivation.get(15, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(responseBeforeDeactivation).isTrue();
        assertThat(mongoTemplate.findById("conv-race-deact", Document.class,
                "reception_human_attendance")).isNull();
        assertThat(mongoTemplate.findById("conv-race-deact", Document.class,
                "reception_conversations")).isEqualTo(conversationBefore);
        Document recorded = mongoTemplate.findById("msg-race", Document.class, "reception_messages");
        assertThat(recorded).isNotNull();
        assertThat(recorded.getString("text")).isEqualTo("resposta-simulada-123");
        mvc.perform(get(SESSION).cookie(attendant)).andExpect(status().isUnauthorized());

        mvc.perform(post(CONVERSATIONS + "/poc:race-release/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody(REASON)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING"));
        assertThat(mongoTemplate.findById("conv-race-release", Document.class,
                "reception_human_attendance")).isNull();
        assertThatThrownBy(() -> mutationGuard.withActiveOwnership("conv-race-release",
                ATTENDANT_B_ID, () -> {
                    saveMessage("msg-after-release", "event-after-release", "conv-race-release",
                            "poc:race-release", "nao-deveria-ser-registrada", clock.instant());
                    return "sent";
                }))
                .isInstanceOf(OperatorPanelException.class)
                .extracting(failure -> ((OperatorPanelException) failure).code())
                .isEqualTo(OperatorPanelException.Code.NOT_ASSUMED);
        assertThat(mongoTemplate.findById("msg-after-release", Document.class,
                "reception_messages")).isNull();
        assertThat(mongoTemplate.findById("conv-race-release", Document.class,
                "reception_conversations").getString("mode")).isEqualTo("HUMAN");
        verifyNoInteractions(whatsAppMessageGateway);
    }

    private long countAttendances(String operatorId) {
        return mongoTemplate.count(Query.query(Criteria.where("operatorId").is(operatorId)
                .and("status").is("ASSUMED")), "reception_human_attendance");
    }

    private static long countLines(String text, String fragment) {
        return text.lines().filter(line -> line.contains(fragment)).count();
    }

    private static String releaseAudit(CapturedOutput output) {
        return java.util.Arrays.stream((output.getOut() + output.getErr()).split("\\R"))
                .filter(line -> line.contains("event=operator_conversation_release"))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private String reasonBody(String reason) throws Exception {
        return objectMapper.writeValueAsString(Map.of("reason", reason));
    }

    private String accountId(Cookie cookie) throws Exception {
        String body = mvc.perform(get(SESSION).cookie(cookie))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(body);
        return json.get("id").asText();
    }

    private Cookie signIn(String email, String password) throws Exception {
        String header = signInResponse(email, password)
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
    }

    private Cookie signInCookie(String email, String password) throws Exception {
        return signIn(email, password);
    }

    private ResultActions signInResponse(String email, String password) throws Exception {
        return mvc.perform(post(SESSION)
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "email", email, "password", password))));
    }

    private void insertAccount(String id, String name, String email, String role) {
        Document account = new Document("_id", id)
                .append("name", name)
                .append("email", email)
                .append("role", role)
                .append("active", true)
                .append("passwordHash", PASSWORD_HASH);
        mongoTemplate.insert(account, "operator_accounts");
    }

    private void saveConversation(String id, String contactId, String mode, String reason,
                                  String service, long version, Instant updatedAt) {
        Document conversation = new Document("_id", id)
                .append("contactId", contactId)
                .append("mode", mode)
                .append("commercialStage", service == null ? "DISCOVERY" : "ICP")
                .append("selectedService", service)
                .append("termsStatus", "NOT_PRESENTED")
                .append("paymentStatus", "NOT_STARTED")
                .append("handoffReason", reason)
                .append("createdAt", updatedAt.minusSeconds(60))
                .append("updatedAt", updatedAt)
                .append("version", version)
                .append("resumeStatus", "NONE")
                .append("resumeBoundarySequence", 0);
        mongoTemplate.insert(conversation, "reception_conversations");
    }

    private void saveAttendance(String conversationId, String operatorId, Instant assumedAt,
                                Instant updatedAt) {
        Document attendance = new Document("_id", conversationId)
                .append("status", "ASSUMED")
                .append("assumedAt", assumedAt)
                .append("updatedAt", updatedAt);
        if (operatorId != null) {
            attendance.append("operatorId", operatorId);
        }
        mongoTemplate.insert(attendance, "reception_human_attendance");
    }

    private void saveMessage(String id, String eventId, String conversationId, String contactId,
                             String text, Instant createdAt) {
        Document message = new Document("_id", id)
                .append("eventId", eventId)
                .append("correlationId", "corr-" + id)
                .append("conversationId", conversationId)
                .append("contactId", contactId)
                .append("direction", "INBOUND")
                .append("senderType", "CONTACT")
                .append("type", "TEXT")
                .append("text", text)
                .append("createdAt", createdAt);
        mongoTemplate.insert(message, "reception_messages");
    }

    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary MutableClock operatorReleaseClock() { return new MutableClock(); }
    }

    @TestConfiguration
    static class FailingGatewayConfig {
        @Bean
        @Primary
        FailingOnceAttendanceGateway failingAttendanceGateway(SpringDataHumanAttendanceRepository repository,
                                                              MongoTemplate template) {
            return new FailingOnceAttendanceGateway(new MongoHumanAttendanceGateway(repository, template));
        }
    }

    static final class FailingOnceAttendanceGateway implements HumanAttendanceGateway {
        private final HumanAttendanceGateway delegate;
        private final AtomicInteger releaseCalls = new AtomicInteger();
        private volatile int failOnCall = -1;

        FailingOnceAttendanceGateway(HumanAttendanceGateway delegate) {
            this.delegate = delegate;
        }

        void reset() {
            releaseCalls.set(0);
            failOnCall = -1;
        }

        void failOnReleaseCall(int call) {
            releaseCalls.set(0);
            failOnCall = call;
        }

        @Override
        public boolean releaseOwnedBy(String conversationId, String operatorId) {
            int call = releaseCalls.incrementAndGet();
            if (failOnCall > 0 && call == failOnCall) {
                failOnCall = -1;
                throw new IllegalStateException("simulated partial release failure");
            }
            return delegate.releaseOwnedBy(conversationId, operatorId);
        }

        @Override
        public boolean releaseIfUnchanged(HumanAttendance expected) {
            return delegate.releaseIfUnchanged(expected);
        }

        @Override
        public List<HumanAttendance> findByOperatorId(String operatorId) {
            return delegate.findByOperatorId(operatorId);
        }

        @Override
        public Optional<HumanAttendance> findByConversationId(String conversationId) {
            return delegate.findByConversationId(conversationId);
        }

        @Override
        public HumanAttendance save(HumanAttendance attendance) {
            return delegate.save(attendance);
        }

        @Override
        public void deleteByConversationId(String conversationId) {
            delegate.deleteByConversationId(conversationId);
        }

        @Override
        public boolean claim(HumanAttendance attendance) {
            return delegate.claim(attendance);
        }

        @Override
        public List<HumanAttendance> findUnattributed() {
            return delegate.findUnattributed();
        }

        @Override
        public boolean deleteUnattributed(String conversationId) {
            return delegate.deleteUnattributed(conversationId);
        }
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2027-12-23T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(java.time.Duration duration) { now = now.plus(duration); }
    }
}
