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
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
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
        OperatorConversationReadIntegrationTest.TimeConfig.class})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class OperatorConversationReadIntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";
    private static final String CONVERSATIONS = "/api/operator/conversations";
    private static final String CEO_EMAIL = "ceo@example.test";
    private static final String PASSWORD = "example long test password";
    private static final String ATTENDANT_ID = "attendant-000000000001";
    private static final String ATTENDANT_EMAIL = "atendente@example.test";
    private static final String ATTENDANT_PASSWORD = "attendant long test password";
    private static final String PASSWORD_HASH = new BCryptPasswordEncoder(12).encode(ATTENDANT_PASSWORD);

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-read-test"));
    }

    @MockitoBean
    WhatsAppMessageGateway whatsAppMessageGateway;

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired OperatorIdentity identity;
    @Autowired MutableClock clock;

    @BeforeEach
    void resetDatabase() {
        clock.now = Instant.parse("2099-12-23T12:00:00Z");
        for (String collection : new String[]{"reception_conversations", "reception_messages",
                "reception_human_attendance", "operator_accounts", "operator_sessions",
                "operator_login_limits"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        identity.bootstrapCeo(CEO_EMAIL, "CEO de teste", PASSWORD);
        insertAccount(ATTENDANT_ID, "Atendente de teste", ATTENDANT_EMAIL, "ATTENDANT");
    }

    @Test
    void listsOnlyHumanWaitingAndAssumedConversationsWithContextResponsibleAndWaitingCount() throws Exception {
        Instant base = Instant.parse("2099-12-23T11:00:00Z");
        saveConversation("conv-waiting", "poc:waiting", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, base);
        saveConversation("conv-assumed", "poc:assumed", "HUMAN", "orçamento",
                "DECOR_PINTURA", 3, base.plusSeconds(300));
        saveAttendance("conv-assumed", ATTENDANT_ID, base.plusSeconds(300), base.plusSeconds(300));
        saveConversation("conv-legacy", "poc:legacy", "HUMAN", "reforma",
                "DECOR_REFORMA", 4, base.plusSeconds(360));
        saveAttendance("conv-legacy", null, base.plusSeconds(360), base.plusSeconds(360));
        saveConversation("conv-orphan", "poc:orphan", "HUMAN", "fachada",
                "DECOR_FACHADA", 1, base.plusSeconds(420));
        saveAttendance("conv-orphan", "operator-without-name-1234",
                base.plusSeconds(420), base.plusSeconds(420));
        saveConversation("conv-returned", "poc:returned", "AI", null, null, 9, base.plusSeconds(480));
        saveAttendance("conv-returned", ATTENDANT_ID, base.plusSeconds(480), base.plusSeconds(480));

        Cookie attendant = signIn(ATTENDANT_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.conversations.length()").value(4))
                .andExpect(jsonPath("$.conversations[0].contactId").value("poc:waiting"))
                .andExpect(jsonPath("$.conversations[0].status").value("WAITING"))
                .andExpect(jsonPath("$.conversations[0].reason").value("dúvida técnica"))
                .andExpect(jsonPath("$.conversations[0].serviceType").value("DECOR_INTERIORES"))
                .andExpect(jsonPath("$.conversations[0].commercialStage").value("ICP"))
                .andExpect(jsonPath("$.conversations[0].paymentStatus").value("NOT_STARTED"))
                .andExpect(jsonPath("$.conversations[0].version").value(2))
                .andExpect(jsonPath("$.conversations[0].assumedAt").doesNotExist())
                .andExpect(jsonPath("$.conversations[0].responsible").doesNotExist())
                .andExpect(jsonPath("$.conversations[1].contactId").value("poc:assumed"))
                .andExpect(jsonPath("$.conversations[1].status").value("ASSUMED"))
                .andExpect(jsonPath("$.conversations[1].version").value(3))
                .andExpect(jsonPath("$.conversations[1].assumedAt").value("2099-12-23T11:05:00Z"))
                .andExpect(jsonPath("$.conversations[1].responsible.name").value("Atendente de teste"))
                .andExpect(jsonPath("$.conversations[1].responsible.maskedReference").value("op_****0001"))
                .andExpect(jsonPath("$.conversations[2].contactId").value("poc:legacy"))
                .andExpect(jsonPath("$.conversations[2].status").value("ASSUMED"))
                .andExpect(jsonPath("$.conversations[2].responsible").doesNotExist())
                .andExpect(jsonPath("$.conversations[3].contactId").value("poc:orphan"))
                .andExpect(jsonPath("$.conversations[3].status").value("ASSUMED"))
                .andExpect(jsonPath("$.conversations[3].responsible.name").doesNotExist())
                .andExpect(jsonPath("$.conversations[3].responsible.maskedReference").value("op_****1234"))
                .andExpect(jsonPath("$.conversations[*].contactId", not(hasItem("poc:returned"))))
                .andExpect(content().string(not(containsString("operator-without-name-1234"))))
                .andExpect(content().string(not(containsString(ATTENDANT_ID))))
                .andExpect(content().string(not(containsString(PASSWORD_HASH))));

        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void readsOrderedHistoryWithContextVersionForCeoAndAttendant() throws Exception {
        Instant base = Instant.parse("2099-12-23T11:00:00Z");
        saveConversation("conv-history", "poc:history", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 5, base.plusSeconds(60));
        saveAttendance("conv-history", ATTENDANT_ID, base.plusSeconds(60), base.plusSeconds(60));
        saveMessage("message-3", "event-c", "conv-history", "poc:history", "terceira",
                base.plusSeconds(30));
        saveMessage("message-1", "event-b", "conv-history", "poc:history", "segunda",
                base.plusSeconds(10));
        saveMessage("message-2", "event-a", "conv-history", "poc:history", "primeira",
                base.plusSeconds(10));

        for (Cookie cookie : List.of(signIn(CEO_EMAIL, PASSWORD),
                signIn(ATTENDANT_EMAIL, ATTENDANT_PASSWORD))) {
            mvc.perform(get(CONVERSATIONS + "/poc:history").cookie(cookie))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.contactId").value("poc:history"))
                    .andExpect(jsonPath("$.ownership").value("HUMAN"))
                    .andExpect(jsonPath("$.status").value("ASSUMED"))
                    .andExpect(jsonPath("$.version").value(5))
                    .andExpect(jsonPath("$.assumedAt").value("2099-12-23T11:01:00Z"))
                    .andExpect(jsonPath("$.responsible.name").value("Atendente de teste"))
                    .andExpect(jsonPath("$.conversation.id").value("conv-history"))
                    .andExpect(jsonPath("$.conversation.mode").value("HUMAN"))
                    .andExpect(jsonPath("$.conversation.handoffReason").value("dúvida técnica"))
                    .andExpect(jsonPath("$.conversation.selectedService").value("DECOR_INTERIORES"))
                    .andExpect(jsonPath("$.conversation.commercialStage").value("ICP"))
                    .andExpect(jsonPath("$.conversation.paymentStatus").value("NOT_STARTED"))
                    .andExpect(jsonPath("$.conversation.version").value(5))
                    .andExpect(jsonPath("$.messages.length()").value(3))
                    .andExpect(jsonPath("$.messages[0].text").value("primeira"))
                    .andExpect(jsonPath("$.messages[1].text").value("segunda"))
                    .andExpect(jsonPath("$.messages[2].text").value("terceira"));
        }

        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void handlesLegacyRecordsWithoutAuthorAndContactsThatLeftHumanMode() throws Exception {
        Instant base = Instant.parse("2099-12-23T11:00:00Z");
        saveConversation("conv-legacy", "poc:legacy", "HUMAN", "reforma", "DECOR_REFORMA",
                1, base);
        saveAttendance("conv-legacy", null, base, base);
        saveConversation("conv-left", "poc:left", "AI", null, null, 7, base.plusSeconds(50));
        saveAttendance("conv-left", ATTENDANT_ID, base.plusSeconds(50), base.plusSeconds(50));
        Cookie attendant = signIn(ATTENDANT_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(get(CONVERSATIONS + "/poc:legacy").cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSUMED"))
                .andExpect(jsonPath("$.ownership").value("HUMAN"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.responsible").doesNotExist());

        mvc.perform(get(CONVERSATIONS + "/poc:left").cookie(attendant))
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("NOT_HUMAN"));

        mvc.perform(get(CONVERSATIONS + "/poc:missing").cookie(attendant))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        mvc.perform(get(CONVERSATIONS + "/poc!invalid").cookie(attendant))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_contact"));

        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(0))
                .andExpect(jsonPath("$.conversations.length()").value(1))
                .andExpect(jsonPath("$.conversations[0].contactId").value("poc:legacy"))
                .andExpect(jsonPath("$.conversations[0].status").value("ASSUMED"));

        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void rejectsMissingExpiredSharedTokenAndDisallowedRoleSessions() throws Exception {
        Instant base = Instant.parse("2099-12-23T11:00:00Z");
        saveConversation("conv-auth", "poc:auth", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 1, base);

        mvc.perform(get(CONVERSATIONS))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(get(CONVERSATIONS + "/poc:auth"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(get(CONVERSATIONS)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(get(CONVERSATIONS + "/poc:auth")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(CONVERSATIONS).cookie(new Cookie("__Host-urbana-operator", "invalid-token")))
                .andExpect(status().isUnauthorized());

        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        clock.advance(Duration.ofMinutes(31));
        mvc.perform(get(CONVERSATIONS).cookie(ceo))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(get(CONVERSATIONS + "/poc:auth").cookie(ceo))
                .andExpect(status().isUnauthorized());

        insertAccount("viewer-0001", "Pessoa sem perfil", "viewer@example.test", "VIEWER");
        Cookie viewer = signIn("viewer@example.test", ATTENDANT_PASSWORD);
        mvc.perform(get(CONVERSATIONS).cookie(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("role_not_allowed"));
        mvc.perform(get(CONVERSATIONS + "/poc:auth").cookie(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("role_not_allowed"));

        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void auditsConsultationsFromTheSessionWithoutCopyingContentOrSecrets(CapturedOutput output)
            throws Exception {
        Instant base = Instant.parse("2099-12-23T11:00:00Z");
        saveConversation("conv-audit", "poc:audit", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, base);
        saveAttendance("conv-audit", ATTENDANT_ID, base, base);
        saveMessage("message-audit", "event-audit", "conv-audit", "poc:audit",
                "segredo-do-cliente-123", base);
        Cookie attendant = signIn(ATTENDANT_EMAIL, ATTENDANT_PASSWORD);
        String token = attendant.getValue();

        mvc.perform(get(CONVERSATIONS + "/poc:audit").cookie(attendant)
                        .header("X-Operator-Id", "forged-operator-id"))
                .andExpect(status().isOk());
        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk());

        String lines = output.getOut().lines()
                .filter(line -> line.contains("event=operator_read"))
                .reduce("", (left, right) -> left + "\n" + right);
        assertThat(lines)
                .contains("action=history")
                .contains("operatorId=" + ATTENDANT_ID)
                .contains("conversationRef=conv-audit")
                .contains("result=ok")
                .contains("at=2099-12-23T12:00:00Z")
                .contains("action=queue")
                .contains("count=1")
                .doesNotContain("segredo-do-cliente-123")
                .doesNotContain(token)
                .doesNotContain(ATTENDANT_EMAIL)
                .doesNotContain("forged-operator-id")
                .doesNotContain("poc:audit");
        verifyNoInteractions(whatsAppMessageGateway);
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
        private Instant now = Instant.parse("2099-12-23T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }
}
