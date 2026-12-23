package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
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
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "operator.identity.enabled=true",
        "operator.identity.origin=https://panel.example.test",
        "operator.legacy-reconciliation.enabled=true",
        "operator.legacy-reconciliation.token=test-reconcile-token",
        "hermes.poc.enabled=false",
        "operator.panel.enabled=false"
}, classes = {br.com.urbana.connect.UrbanaConnectApplication.class,
        OperatorConversationOwnershipIntegrationTest.TimeConfig.class})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class OperatorConversationOwnershipIntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";
    private static final String CONVERSATIONS = "/api/operator/conversations";
    private static final String RECONCILE = "/api/operator/admin/legacy-attendance/reconcile";
    private static final String RECONCILE_TOKEN = "test-reconcile-token";
    private static final String CEO_EMAIL = "ceo@example.test";
    private static final String PASSWORD = "example long test password";
    private static final String ATTENDANT_A_ID = "attendant-aaaaaaaa0001";
    private static final String ATTENDANT_A_EMAIL = "atendente-a@example.test";
    private static final String ATTENDANT_B_ID = "attendant-bbbbbbbb0002";
    private static final String ATTENDANT_B_EMAIL = "atendente-b@example.test";
    private static final String ATTENDANT_PASSWORD = "attendant long test password";
    private static final String PASSWORD_HASH = new BCryptPasswordEncoder(12).encode(ATTENDANT_PASSWORD);

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-ownership-test"));
    }

    @MockitoBean
    WhatsAppMessageGateway whatsAppMessageGateway;

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired OperatorIdentity identity;
    @Autowired MutableClock clock;

    @BeforeEach
    void resetDatabase() {
        clock.now = Instant.parse("2026-12-23T12:00:00Z");
        for (String collection : new String[]{"reception_conversations", "reception_messages",
                "reception_human_attendance", "operator_accounts", "operator_sessions",
                "operator_login_limits"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        identity.bootstrapCeo(CEO_EMAIL, "CEO de teste", PASSWORD);
        insertAccount(ATTENDANT_A_ID, "Atendente A", ATTENDANT_A_EMAIL, "ATTENDANT");
        insertAccount(ATTENDANT_B_ID, "Atendente B", ATTENDANT_B_EMAIL, "ATTENDANT");
    }

    @Test
    void concurrentAssumptionsHaveExactlyOneWinner() throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-race", "poc:race", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, base);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie attendantB = signIn(ATTENDANT_B_EMAIL, ATTENDANT_PASSWORD);

        List<MvcResult> results = raceAssumptions("poc:race", attendantA, attendantB);

        List<Integer> statuses = results.stream().map(result -> result.getResponse().getStatus()).toList();
        assertThat(statuses).containsExactlyInAnyOrder(200, 409);

        MvcResult winnerResult = results.stream()
                .filter(result -> result.getResponse().getStatus() == 200)
                .findFirst().orElseThrow();
        MvcResult loserResult = results.stream()
                .filter(result -> result.getResponse().getStatus() == 409)
                .findFirst().orElseThrow();
        boolean firstWon = results.getFirst().getResponse().getStatus() == 200;
        String winnerId = firstWon ? ATTENDANT_A_ID : ATTENDANT_B_ID;
        String loserId = firstWon ? ATTENDANT_B_ID : ATTENDANT_A_ID;

        assertThat(winnerResult.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(winnerResult.getResponse().getContentAsString())
                .contains("\"contactId\":\"poc:race\"")
                .contains("\"status\":\"ASSUMED\"")
                .contains("\"duplicate\":false");
        assertThat(loserResult.getResponse().getContentAsString())
                .contains("\"code\":\"ALREADY_ASSUMED\"");

        Document attendance = mongoTemplate.findById("conv-race", Document.class,
                "reception_human_attendance");
        assertThat(attendance).isNotNull();
        assertThat(attendance.getString("operatorId")).isEqualTo(winnerId);
        assertThat(attendance.getString("operatorId")).isNotEqualTo(loserId);

        for (Cookie reader : List.of(attendantA, attendantB)) {
            mvc.perform(get(CONVERSATIONS + "/poc:race").cookie(reader))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ASSUMED"))
                    .andExpect(jsonPath("$.responsible.maskedReference")
                            .value("op_****" + winnerId.substring(winnerId.length() - 4)));
        }
        assertThat(consumeAttendanceCount("conv-race")).isEqualTo(1);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void repeatedAssumptionByTheSamePersonIsIdempotentIncludingConcurrentDoubleClick() throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-repeat", "poc:repeat", "HUMAN", "orçamento",
                "DECOR_PINTURA", 1, base);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        String first = assume("poc:repeat", attendantA)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.contactId").value("poc:repeat"))
                .andExpect(jsonPath("$.status").value("ASSUMED"))
                .andExpect(jsonPath("$.assumedAt").value("2026-12-23T12:00:00Z"))
                .andExpect(jsonPath("$.duplicate").value(false))
                .andReturn().getResponse().getContentAsString();
        clock.advance(Duration.ofMinutes(5));
        assume("poc:repeat", attendantA)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assumedAt").value("2026-12-23T12:00:00Z"))
                .andExpect(jsonPath("$.duplicate").value(true));
        assertThat(first).doesNotContain("\"duplicate\":true");

        saveConversation("conv-double", "poc:double", "HUMAN", "reforma",
                "DECOR_REFORMA", 1, base.plusSeconds(30));
        List<MvcResult> doubleClick = raceAssumptions("poc:double", attendantA, attendantA);
        assertThat(doubleClick).allSatisfy(result -> {
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        });
        long firstCount = doubleClick.stream()
                .filter(result -> body(result).contains("\"duplicate\":false")).count();
        long duplicateCount = doubleClick.stream()
                .filter(result -> body(result).contains("\"duplicate\":true")).count();
        assertThat(firstCount).isEqualTo(1);
        assertThat(duplicateCount).isEqualTo(1);
        Document attendance = mongoTemplate.findById("conv-double", Document.class,
                "reception_human_attendance");
        assertThat(attendance).isNotNull();
        assertThat(attendance.getString("operatorId")).isEqualTo(ATTENDANT_A_ID);
        assertThat(consumeAttendanceCount("conv-double")).isEqualTo(1);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void otherPeopleAndCeoCanReadButReceiveConflictWhenAssuming() throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-owned", "poc:owned", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 3, base);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie attendantB = signIn(ATTENDANT_B_EMAIL, ATTENDANT_PASSWORD);
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        assume("poc:owned", attendantA).andExpect(status().isOk());

        for (Cookie reader : List.of(attendantB, ceo)) {
            mvc.perform(get(CONVERSATIONS).cookie(reader))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.conversations[0].contactId").value("poc:owned"))
                    .andExpect(jsonPath("$.conversations[0].responsible.name").value("Atendente A"));
            mvc.perform(get(CONVERSATIONS + "/poc:owned").cookie(reader))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ASSUMED"))
                    .andExpect(jsonPath("$.responsible.name").value("Atendente A"));
        }

        for (Cookie user : List.of(attendantB, ceo)) {
            mvc.perform(post(CONVERSATIONS + "/poc:owned/assume")
                            .header(HttpHeaders.ORIGIN, ORIGIN)
                            .header("X-Operator-Id", ATTENDANT_A_ID)
                            .cookie(user))
                    .andExpect(status().isConflict())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));
        }
        Document attendance = mongoTemplate.findById("conv-owned", Document.class,
                "reception_human_attendance");
        assertThat(attendance).isNotNull();
        assertThat(attendance.getString("operatorId")).isEqualTo(ATTENDANT_A_ID);

        mvc.perform(post(CONVERSATIONS + "/poc:owned/assume")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("X-Operator-Id", ATTENDANT_B_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operatorId\":\"" + ATTENDANT_B_ID + "\"}")
                        .cookie(attendantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
        assertThat(mongoTemplate.findById("conv-owned", Document.class, "reception_human_attendance")
                .getString("operatorId")).isEqualTo(ATTENDANT_A_ID);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void requiresTrustedOriginValidSessionAndAllowedRoleDerivingAuthorshipFromSession() throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-guard", "poc:guard", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 1, base);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        insertAccount("viewer-0001", "Pessoa sem perfil", "viewer@example.test", "VIEWER");
        Cookie viewer = signIn("viewer@example.test", ATTENDANT_PASSWORD);

        mvc.perform(post(CONVERSATIONS + "/poc:guard/assume").cookie(attendantA))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(CONVERSATIONS + "/poc:guard/assume")
                        .header(HttpHeaders.ORIGIN, "https://other.example.test")
                        .cookie(attendantA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(CONVERSATIONS + "/poc:guard/assume").header(HttpHeaders.ORIGIN, ORIGIN))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(CONVERSATIONS + "/poc:guard/assume")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(CONVERSATIONS + "/poc:guard/assume")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("role_not_allowed"));
        assertThat(consumeAttendanceCount("conv-guard")).isZero();

        mvc.perform(post(CONVERSATIONS + "/poc:guard/assume")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("X-Operator-Id", ATTENDANT_B_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operatorId\":\"" + ATTENDANT_B_ID + "\"}")
                        .cookie(attendantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSUMED"))
                .andExpect(jsonPath("$.duplicate").value(false));
        assertThat(mongoTemplate.findById("conv-guard", Document.class, "reception_human_attendance")
                .getString("operatorId")).isEqualTo(ATTENDANT_A_ID);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void logoutAndExpirationDoNotReleaseOwnershipOrReturnConversationToUrba() throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-session", "poc:session", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, base);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie attendantB = signIn(ATTENDANT_B_EMAIL, ATTENDANT_PASSWORD);
        assume("poc:session", attendantA).andExpect(status().isOk());

        mvc.perform(delete(SESSION).header(HttpHeaders.ORIGIN, ORIGIN).cookie(attendantA))
                .andExpect(status().isNoContent());
        assume("poc:session", attendantA)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));

        Document afterLogout = mongoTemplate.findById("conv-session", Document.class,
                "reception_human_attendance");
        assertThat(afterLogout).isNotNull();
        assertThat(afterLogout.getString("operatorId")).isEqualTo(ATTENDANT_A_ID);
        Document conversation = mongoTemplate.findById("conv-session", Document.class,
                "reception_conversations");
        assertThat(conversation).isNotNull();
        assertThat(conversation.getString("mode")).isEqualTo("HUMAN");

        mvc.perform(get(CONVERSATIONS + "/poc:session").cookie(attendantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSUMED"))
                .andExpect(jsonPath("$.responsible.name").value("Atendente A"));
        assume("poc:session", attendantB)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));

        clock.advance(Duration.ofMinutes(31));
        assume("poc:session", attendantB)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        assertThat(mongoTemplate.findById("conv-session", Document.class, "reception_human_attendance"))
                .isNotNull();
        assertThat(consumeAttendanceCount("conv-session")).isEqualTo(1);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void rejectsMissingNonHumanAndInvalidContactsWithoutChangingState() throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-ai", "poc:ai", "AI", null, null, 4, base);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        assume("poc:ai", attendantA)
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("NOT_HUMAN"));
        assume("poc:missing", attendantA)
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        assume("poc!invalid", attendantA)
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("invalid_contact"));

        assertThat(mongoTemplate.findById("conv-ai", Document.class, "reception_human_attendance"))
                .isNull();
        assertThat(mongoTemplate.findAll(Document.class, "reception_human_attendance")).isEmpty();
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void rejectsForeignOriginForReadsTooWithoutChangingOwnership() throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-read-origin", "poc:read-origin", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 1, base);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(get(CONVERSATIONS).cookie(attendantA))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        assume("poc:read-origin", attendantA)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void reconcilesLegacyUnattributedAttendanceIdempotentlyPreservingHistoryAndHumanMode()
            throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-legacy-reconcile", "poc:legacy-reconcile", "HUMAN", "reforma",
                "DECOR_REFORMA", 5, base);
        saveAttendance("conv-legacy-reconcile", null, base, base);
        saveMessage("message-legacy", "event-legacy", "conv-legacy-reconcile",
                "poc:legacy-reconcile", "histórico-preservado-123", base);
        saveConversation("conv-attributed-reconcile", "poc:attributed-reconcile", "HUMAN",
                "orçamento", "DECOR_PINTURA", 2, base.plusSeconds(10));
        saveAttendance("conv-attributed-reconcile", ATTENDANT_A_ID, base.plusSeconds(10),
                base.plusSeconds(10));
        saveConversation("conv-ai-legacy", "poc:ai-legacy", "AI", null, null, 1,
                base.plusSeconds(20));
        saveAttendance("conv-ai-legacy", null, base.plusSeconds(20), base.plusSeconds(20));

        mvc.perform(post(RECONCILE))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("admin_required"));
        mvc.perform(post(RECONCILE).header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("admin_required"));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        assume("poc:legacy-reconcile", attendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));

        mvc.perform(post(RECONCILE)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + RECONCILE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.examined").value(1))
                .andExpect(jsonPath("$.released").value(1))
                .andExpect(jsonPath("$.skipped").value(0));

        assertThat(mongoTemplate.findById("conv-legacy-reconcile", Document.class,
                "reception_human_attendance")).isNull();
        assertThat(mongoTemplate.findById("conv-attributed-reconcile", Document.class,
                "reception_human_attendance")).isNotNull();
        assertThat(mongoTemplate.findById("conv-ai-legacy", Document.class,
                "reception_human_attendance")).isNotNull();
        Document conversation = mongoTemplate.findById("conv-legacy-reconcile", Document.class,
                "reception_conversations");
        assertThat(conversation).isNotNull();
        assertThat(conversation.getString("mode")).isEqualTo("HUMAN");
        assertThat(conversation.getLong("version")).isEqualTo(5L);
        Document message = mongoTemplate.findById("message-legacy", Document.class,
                "reception_messages");
        assertThat(message).isNotNull();
        assertThat(message.getString("text")).isEqualTo("histórico-preservado-123");

        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.conversations[0].contactId").value("poc:legacy-reconcile"))
                .andExpect(jsonPath("$.conversations[0].status").value("WAITING"))
                .andExpect(jsonPath("$.conversations[0].responsible").doesNotExist());
        mvc.perform(get(CONVERSATIONS + "/poc:legacy-reconcile").cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.conversation.mode").value("HUMAN"))
                .andExpect(jsonPath("$.messages[0].text").value("histórico-preservado-123"));

        mvc.perform(post(RECONCILE)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + RECONCILE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.examined").value(0))
                .andExpect(jsonPath("$.released").value(0))
                .andExpect(jsonPath("$.skipped").value(0));

        assume("poc:legacy-reconcile", attendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(false));
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void auditsOwnershipAndReconciliationWithoutCopyingContentOrSecrets(CapturedOutput output)
            throws Exception {
        Instant base = Instant.parse("2026-12-23T11:00:00Z");
        saveConversation("conv-audit-ownership", "poc:audit-ownership", "HUMAN",
                "dúvida técnica", "DECOR_INTERIORES", 1, base);
        saveMessage("message-secret", "event-secret", "conv-audit-ownership",
                "poc:audit-ownership", "conteudo-privado-987654", base);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie attendantB = signIn(ATTENDANT_B_EMAIL, ATTENDANT_PASSWORD);
        String token = attendantA.getValue();

        assume("poc:audit-ownership", attendantA)
                .andExpect(status().isOk());
        assume("poc:audit-ownership", attendantA)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
        mvc.perform(post(CONVERSATIONS + "/poc:audit-ownership/assume")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("X-Operator-Id", "forged-operator-id")
                        .cookie(attendantB))
                .andExpect(status().isConflict());
        assume("poc!invalid", attendantA).andExpect(status().isBadRequest());

        saveConversation("conv-audit-legacy", "poc:audit-legacy", "HUMAN", "reforma",
                "DECOR_REFORMA", 1, base.plusSeconds(5));
        saveAttendance("conv-audit-legacy", null, base.plusSeconds(5), base.plusSeconds(5));
        mvc.perform(post(RECONCILE)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + RECONCILE_TOKEN))
                .andExpect(status().isOk());

        String audit = output.getOut().lines()
                .filter(line -> line.contains("event=operator_ownership")
                        || line.contains("event=operator_attendance_reconcile"))
                .reduce("", (left, right) -> left + "\n" + right);
        assertThat(audit)
                .contains("event=operator_ownership")
                .contains("action=assume")
                .contains("operatorId=" + ATTENDANT_A_ID)
                .contains("operatorId=" + ATTENDANT_B_ID)
                .contains("conversationRef=conv-audit-ownership")
                .contains("result=ok")
                .contains("result=idempotent")
                .contains("result=conflict")
                .contains("at=2026-12-23T12:00:00Z")
                .contains("event=operator_attendance_reconcile")
                .contains("conversationRef=conv-audit-legacy")
                .contains("result=released")
                .contains("operatorId=legacy-reconciliation")
                .doesNotContain("conteudo-privado-987654")
                .doesNotContain("poc:audit")
                .doesNotContain("poc:audit-ownership")
                .doesNotContain("poc:audit-legacy")
                .doesNotContain("forged-operator-id")
                .doesNotContain(token)
                .doesNotContain(ATTENDANT_A_EMAIL)
                .doesNotContain(ATTENDANT_B_EMAIL)
                .doesNotContain(CEO_EMAIL)
                .doesNotContain(PASSWORD_HASH)
                .doesNotContain(PASSWORD);
        verifyNoInteractions(whatsAppMessageGateway);
    }

    private ResultActions assume(String contactId, Cookie cookie) throws Exception {
        return mvc.perform(post(CONVERSATIONS + "/" + contactId + "/assume")
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .cookie(cookie));
    }

    private List<MvcResult> raceAssumptions(String contactId, Cookie first, Cookie second)
            throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Cookie cookie : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("concurrent start timed out");
                    }
                    return mvc.perform(post(CONVERSATIONS + "/" + contactId + "/assume")
                            .header(HttpHeaders.ORIGIN, ORIGIN)
                            .cookie(cookie)).andReturn();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static String body(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private long consumeAttendanceCount(String conversationId) {
        Document attendance = mongoTemplate.findById(conversationId, Document.class,
                "reception_human_attendance");
        return attendance == null ? 0 : 1;
    }

    private Cookie signIn(String email, String password) throws Exception {
        ResultActions response = mvc.perform(post(SESSION)
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .contentType("application/json")
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        String header = response.andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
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
        @Bean @Primary MutableClock operatorClock() { return new MutableClock(); }
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-23T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }
}
