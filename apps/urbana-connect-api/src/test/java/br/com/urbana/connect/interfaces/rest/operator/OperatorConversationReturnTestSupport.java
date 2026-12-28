package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import jakarta.servlet.http.Cookie;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

abstract class OperatorConversationReturnTestSupport {
    static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";
    static final String CONVERSATIONS = "/api/operator/conversations";
    static final String CEO_EMAIL = "ceo@example.test";
    static final String PASSWORD = "example long test password";
    static final String ATTENDANT_A_ID = "attendant-aaaaaaaa0001";
    static final String ATTENDANT_A_EMAIL = "atendente-a@example.test";
    static final String ATTENDANT_B_ID = "attendant-bbbbbbbb0002";
    static final String ATTENDANT_B_EMAIL = "atendente-b@example.test";
    static final String ATTENDANT_PASSWORD = "attendant long test password";
    static final String PASSWORD_HASH = new BCryptPasswordEncoder(12).encode(ATTENDANT_PASSWORD);
    static final Instant BASE = Instant.parse("2026-12-23T11:00:00Z");

    @MockitoBean HermesResumeGateway resumeGateway;
    @MockitoBean WhatsAppMessageGateway whatsAppMessageGateway;

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired OperatorIdentity identity;
    @Autowired ReceptionConversationGateway conversationGateway;
    @Autowired MutableClock clock;

    @BeforeEach
    void resetDatabase() {
        clock.now = Instant.parse("2026-12-23T12:00:00Z");
        for (String collection : new String[]{"reception_conversations", "reception_messages",
                "reception_human_attendance", "reception_channel_addresses",
                "reception_agent_session_links", "reception_customer_facts",
                "operator_accounts", "operator_sessions", "operator_login_limits",
                "operator_conversation_returns"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        identity.bootstrapCeo(CEO_EMAIL, "CEO de teste", PASSWORD);
        insertAccount(ATTENDANT_A_ID, "Atendente A", ATTENDANT_A_EMAIL, "ATTENDANT");
        insertAccount(ATTENDANT_B_ID, "Atendente B", ATTENDANT_B_EMAIL, "ATTENDANT");
    }

    MockHttpServletRequestBuilder returnPost(String contactId, Cookie cookie, String key,
                                                     long expectedVersion) {
        return post(CONVERSATIONS + "/" + contactId + "/ownership/urba")
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .header("Idempotency-Key", key)
                .cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":" + expectedVersion + "}");
    }

    List<MvcResult> raceReturns(String contactId, Cookie cookie, List<String> keys,
                                        long expectedVersion) throws Exception {
        CountDownLatch ready = new CountDownLatch(keys.size());
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(keys.size());
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (String key : keys) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("concurrent start timed out");
                    }
                    return mvc.perform(returnPost(contactId, cookie, key, expectedVersion)).andReturn();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    void stubWaitDecision(String sessionId) {
        stubDecision(sessionId, HermesResumeGateway.Action.WAIT, "NONE", null);
    }

    void stubDecision(String sessionId, HermesResumeGateway.Action action,
                              String nextStep, String message) {
        when(resumeGateway.synchronize(eq(sessionId), any())).thenAnswer(invocation -> {
            HermesResumeGateway.ResumeContext context = invocation.getArgument(1);
            return new HermesResumeGateway.ContextSyncReceipt(context.resumeId(),
                    context.lineageId(), sessionId, context.checksum(), 1, context.watermark());
        });
        when(resumeGateway.decide(eq(sessionId), any())).thenAnswer(invocation -> {
            HermesResumeGateway.ResumeCommand command = invocation.getArgument(1);
            return new HermesResumeGateway.ResumeDecision(command.resumeId(), sessionId,
                    action, nextStep, message, List.of(), "READY", 0.9);
        });
    }

    Cookie signIn(String email, String password) throws Exception {
        ResultActions response = mvc.perform(post(SESSION)
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .contentType("application/json")
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        String header = response.andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
    }

    void insertAccount(String id, String name, String email, String role) {
        Document account = new Document("_id", id)
                .append("name", name)
                .append("email", email)
                .append("role", role)
                .append("active", true)
                .append("passwordHash", PASSWORD_HASH);
        mongoTemplate.insert(account, "operator_accounts");
    }

    void saveConversation(String id, String contactId, String mode, String reason,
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

    void saveConfirmedConversation(String id, String contactId, long version,
                                           Instant updatedAt) {
        Document conversation = new Document("_id", id)
                .append("contactId", contactId)
                .append("mode", "HUMAN")
                .append("commercialStage", "BRIEFING")
                .append("selectedService", "DECOR_INTERIORES")
                .append("termsStatus", "ACCEPTED")
                .append("paymentStatus", "CONFIRMED")
                .append("handoffReason", "cliente pediu uma pessoa")
                .append("createdAt", updatedAt.minusSeconds(60))
                .append("updatedAt", updatedAt)
                .append("version", version)
                .append("resumeStatus", "NONE")
                .append("resumeBoundarySequence", 0);
        mongoTemplate.insert(conversation, "reception_conversations");
    }

    void saveAttendance(String conversationId, String operatorId, Instant assumedAt,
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

    void saveMessage(String id, String eventId, String conversationId, String contactId,
                             String direction, String senderType, String type, String text,
                             Instant createdAt) {
        Document message = new Document("_id", id)
                .append("eventId", eventId)
                .append("correlationId", "corr-" + id)
                .append("conversationId", conversationId)
                .append("contactId", contactId)
                .append("direction", direction)
                .append("senderType", senderType)
                .append("type", type)
                .append("text", text)
                .append("createdAt", createdAt);
        mongoTemplate.insert(message, "reception_messages");
    }

    void saveAddress(String contactId, String address, Instant updatedAt) {
        mongoTemplate.insert(new Document("_id", contactId)
                .append("address", address)
                .append("updatedAt", updatedAt), "reception_channel_addresses");
    }

    static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    void saveSessionLink(String contactId, String sessionId, Instant now) {
        mongoTemplate.insert(new Document("_id", contactId)
                .append("hermesSessionId", sessionId)
                .append("status", "ACTIVE")
                .append("createdAt", now)
                .append("lastUsedAt", now)
                .append("version", 0)
                .append("lineage", List.of()), "reception_agent_session_links");
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-23T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }
}
