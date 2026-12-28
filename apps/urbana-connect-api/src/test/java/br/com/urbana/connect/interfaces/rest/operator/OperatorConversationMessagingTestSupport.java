package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorConversationMutationGuard;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.operator.port.out.OperatorMessageOperationGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

abstract class OperatorConversationMessagingTestSupport {
    static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";
    static final String CONVERSATIONS = "/api/operator/conversations";
    static final ObjectMapper JSON = new ObjectMapper();
    static final String CEO_EMAIL = "ceo-msg@example.test";
    static final String PASSWORD = "example long test password";
    static final String ATTENDANT_A_ID = "attendant-msg-0001";
    static final String ATTENDANT_A_EMAIL = "atendente-msg-a@example.test";
    static final String ATTENDANT_B_ID = "attendant-msg-0002";
    static final String ATTENDANT_B_EMAIL = "atendente-msg-b@example.test";
    static final String ATTENDANT_PASSWORD = "attendant long message password";
    static final String PASSWORD_HASH = new BCryptPasswordEncoder(12).encode(ATTENDANT_PASSWORD);
    static final String ADDRESS = "5500000000101";
    static final String SYNTHETIC_ADDRESS = "5500000000999";
    static final Instant BASE = Instant.parse("2026-12-23T12:00:00Z");

    @MockitoBean
    WhatsAppMessageGateway whatsAppMessageGateway;

    @Autowired MockMvc mvc;
    @MockitoSpyBean MongoTemplate mongoTemplate;
    @Autowired OperatorIdentity identity;
    @Autowired MutableClock clock;
    @Autowired ReceptionConversationGateway conversationsGateway;
    @Autowired ReceptionTranscriptGateway transcriptGateway;
    @Autowired ChannelAddressGateway addressGateway;
    @Autowired OperatorMessageOperationGateway operationGateway;
    @Autowired OperatorConversationMutationGuard mutationGuard;

    @BeforeEach
    void resetDatabase() {
        reset(whatsAppMessageGateway);
        clock.now = BASE;
        for (String collection : new String[]{"reception_conversations", "reception_messages",
                "reception_human_attendance", "reception_channel_addresses",
                "operator_message_operations", "operator_conversation_locks", "operator_accounts",
                "operator_sessions", "operator_login_limits"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        identity.bootstrapCeo(CEO_EMAIL, "CEO de teste", PASSWORD);
        insertAccount(ATTENDANT_A_ID, "Atendente A", ATTENDANT_A_EMAIL, "ATTENDANT");
        insertAccount(ATTENDANT_B_ID, "Atendente B", ATTENDANT_B_EMAIL, "ATTENDANT");
    }

    ResultActions send(String contactId, String key, String text, Cookie cookie)
            throws Exception {
        return sendWithHeaders(contactId, key, text, cookie, Map.of());
    }

    private ResultActions sendWithHeaders(String contactId, String key, String text, Cookie cookie,
                                          Map<String, String> headers) throws Exception {
        var request = post(CONVERSATIONS + "/" + contactId + "/messages")
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(textBody(text));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        for (Map.Entry<String, String> header : headers.entrySet()) {
            request.header(header.getKey(), header.getValue());
        }
        return mvc.perform(request);
    }

    static String textBody(String text) throws Exception {
        return JSON.writeValueAsString(Map.of("text", text));
    }

    static String reconcileBody(String key, String outcome) throws Exception {
        return JSON.writeValueAsString(Map.of("idempotencyKey", key, "outcome", outcome));
    }

    static String reasonBody(String reason) throws Exception {
        return JSON.writeValueAsString(Map.of("reason", reason));
    }

    static String body(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    Cookie signIn(String email, String password) throws Exception {
        ResultActions response = mvc.perform(post(SESSION)
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        String header = response.andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
    }

    String accountId(String email) {
        Document account = mongoTemplate.findOne(Query.query(
                        org.springframework.data.mongodb.core.query.Criteria.where("email").is(email)),
                Document.class, "operator_accounts");
        assertThat(account).isNotNull();
        return account.getString("_id");
    }

    List<Document> outboundMessages(String conversationId) {
        return mongoTemplate.find(Query.query(
                        org.springframework.data.mongodb.core.query.Criteria.where("conversationId")
                                .is(conversationId).and("direction").is("OUTBOUND")),
                Document.class, "reception_messages");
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

    void saveAttendance(String conversationId, String operatorId, Instant at) {
        Document attendance = new Document("_id", conversationId)
                .append("status", "ASSUMED")
                .append("assumedAt", at)
                .append("updatedAt", at);
        if (operatorId != null) {
            attendance.append("operatorId", operatorId);
        }
        mongoTemplate.insert(attendance, "reception_human_attendance");
    }

    void saveAddress(String contactId, String address) {
        mongoTemplate.insert(new Document("_id", contactId)
                .append("address", address)
                .append("updatedAt", BASE), "reception_channel_addresses");
    }

    void saveInbound(String id, String eventId, String conversationId, String contactId,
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

    static final class MutableClock extends Clock {
        private Instant now = BASE;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }
}
