package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorConversationMessagingService;
import br.com.urbana.connect.application.operator.OperatorConversationMutationGuard;
import br.com.urbana.connect.application.operator.OperatorMessagingException;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.ProviderMessageRejectedException;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.operator.port.out.OperatorMessageOperationGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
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
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "operator.identity.enabled=true",
        "operator.identity.origin=https://panel.example.test",
        "hermes.poc.enabled=false",
        "operator.panel.enabled=false"
}, classes = {br.com.urbana.connect.UrbanaConnectApplication.class,
        OperatorConversationMessagingIntegrationTest.TimeConfig.class})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class OperatorConversationMessagingIntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";
    private static final String CONVERSATIONS = "/api/operator/conversations";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CEO_EMAIL = "ceo-msg@example.test";
    private static final String PASSWORD = "example long test password";
    private static final String ATTENDANT_A_ID = "attendant-msg-0001";
    private static final String ATTENDANT_A_EMAIL = "atendente-msg-a@example.test";
    private static final String ATTENDANT_B_ID = "attendant-msg-0002";
    private static final String ATTENDANT_B_EMAIL = "atendente-msg-b@example.test";
    private static final String ATTENDANT_PASSWORD = "attendant long message password";
    private static final String PASSWORD_HASH = new BCryptPasswordEncoder(12).encode(ATTENDANT_PASSWORD);
    private static final String ADDRESS = "5500000000101";
    private static final String SYNTHETIC_ADDRESS = "5500000000999";
    private static final Instant BASE = Instant.parse("2026-12-23T12:00:00Z");

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-messaging-test"));
    }

    @MockitoBean
    WhatsAppMessageGateway whatsAppMessageGateway;

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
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

    @Test
    void validatesUsefulTextLimitsIdempotencyKeyAndRequestBody() throws Exception {
        saveConversation("conv-limits", "wa:limits", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE.minusSeconds(60));
        saveAttendance("conv-limits", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:limits", ADDRESS);
        saveInbound("inbound-limits", "event-limits", "conv-limits", "wa:limits",
                "Preciso de ajuda", BASE.minusSeconds(3600));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        send("wa:limits", "invalid-empty", "", attendant)
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("invalid_text"));
        send("wa:limits", "invalid-blank", "  \n\t\u00a0  ", attendant)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_text"));
        send("wa:limits", "invalid-8001", "a".repeat(8001), attendant)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_text"));
        send("wa:limits", null, "Oi", attendant)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_idempotency_key"));
        send("wa:limits", "   ", "Oi", attendant)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_idempotency_key"));
        send("wa:limits", "k".repeat(129), "Oi", attendant)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_idempotency_key"));

        mvc.perform(post(CONVERSATIONS + "/wa:limits/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "request-number-text")
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":123}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(post(CONVERSATIONS + "/wa:limits/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "request-empty")
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));

        String maxText = "a".repeat(8000);
        send("wa:limits", "limit-8000", maxText, attendant)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.text").value(maxText));
        String originalText = "  conteúdo original preservado  ";
        send("wa:limits", "k".repeat(128), originalText, attendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.text").value(originalText));

        verify(whatsAppMessageGateway).sendTextMessage(ADDRESS, maxText);
        verify(whatsAppMessageGateway).sendTextMessage(ADDRESS, originalText);
        Document stored = mongoTemplate.findOne(Query.query(
                        org.springframework.data.mongodb.core.query.Criteria.where("text").is(originalText)
                                .and("direction").is("OUTBOUND")),
                Document.class, "reception_messages");
        assertThat(stored).isNotNull();
        assertThat(stored.getString("text")).isEqualTo(originalText);
        assertThat(mongoTemplate.findAll(Document.class, "operator_message_operations")).hasSize(2);
    }

    @Test
    void requiresTrustedOriginSessionAllowedRoleAndDerivesAuthorFromSession() throws Exception {
        saveConversation("conv-auth-send", "wa:auth-send", "HUMAN", "orçamento",
                "DECOR_PINTURA", 3, BASE.minusSeconds(60));
        saveAttendance("conv-auth-send", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:auth-send", ADDRESS);
        saveInbound("inbound-auth-send", "event-auth-send", "conv-auth-send", "wa:auth-send",
                "Oi", BASE.minusSeconds(1800));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        insertAccount("viewer-msg-0001", "Pessoa sem perfil", "viewer-msg@example.test", "VIEWER");
        Cookie viewer = signIn("viewer-msg@example.test", ATTENDANT_PASSWORD);

        mvc.perform(post(CONVERSATIONS + "/wa:auth-send/messages")
                        .header("Idempotency-Key", "no-origin")
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(textBody("Oi")))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(CONVERSATIONS + "/wa:auth-send/messages")
                        .header(HttpHeaders.ORIGIN, "https://other.example.test")
                        .header("Idempotency-Key", "foreign-origin")
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(textBody("Oi")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(CONVERSATIONS + "/wa:auth-send/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "missing-session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(textBody("Oi")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(CONVERSATIONS + "/wa:auth-send/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "invalid-session")
                        .cookie(new Cookie("__Host-urbana-operator", "invalid-token"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(textBody("Oi")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(CONVERSATIONS + "/wa:auth-send/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token")
                        .header("Idempotency-Key", "legacy-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(textBody("Oi")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(CONVERSATIONS + "/wa:auth-send/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "viewer-role")
                        .cookie(viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(textBody("Oi")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("role_not_allowed"));

        mvc.perform(post(CONVERSATIONS + "/wa:auth-send/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "session-author")
                        .header("X-Operator-Id", ATTENDANT_B_ID)
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Mensagem da sessão\",\"operatorId\":\""
                                + ATTENDANT_B_ID + "\",\"authorId\":\"forged-author\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false));
        Document operation = mongoTemplate.findById("session-author", Document.class,
                "operator_message_operations");
        assertThat(operation).isNotNull();
        assertThat(operation.getString("actorId")).isEqualTo(ATTENDANT_A_ID);
        assertThat(operation.getString("actorId")).isNotEqualTo(ATTENDANT_B_ID);
        Document message = mongoTemplate.findOne(Query.query(
                org.springframework.data.mongodb.core.query.Criteria.where("direction").is("OUTBOUND")),
                Document.class, "reception_messages");
        assertThat(message).isNotNull();
        assertThat(message.getString("senderType")).isEqualTo("HUMAN");
        assertThat(message.getString("text")).isEqualTo("Mensagem da sessão");
        verify(whatsAppMessageGateway).sendTextMessage(ADDRESS, "Mensagem da sessão");

        String ceoId = accountId(CEO_EMAIL);
        saveConversation("conv-ceo-send", "wa:ceo-send", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 1, BASE.minusSeconds(30));
        saveAttendance("conv-ceo-send", ceoId, BASE.minusSeconds(30));
        saveAddress("wa:ceo-send", "5500000000102");
        saveInbound("inbound-ceo-send", "event-ceo-send", "conv-ceo-send", "wa:ceo-send",
                "Oi", BASE.minusSeconds(1000));
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        send("wa:ceo-send", "ceo-message", "Resposta da CEO", ceo)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false));
        Document ceoOperation = mongoTemplate.findById("ceo-message", Document.class,
                "operator_message_operations");
        assertThat(ceoOperation).isNotNull();
        assertThat(ceoOperation.getString("actorId")).isEqualTo(ceoId);
        verify(whatsAppMessageGateway).sendTextMessage("5500000000102", "Resposta da CEO");
    }

    @Test
    void rejectsMissingNonHumanUnownedAndForeignOwnedConversations() throws Exception {
        saveConversation("conv-ai-send", "wa:ai-send", "AI", null, null, 4, BASE.minusSeconds(60));
        saveConversation("conv-wait-send", "wa:wait-send", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE.minusSeconds(60));
        saveConversation("conv-other-send", "wa:other-send", "HUMAN", "orçamento",
                "DECOR_PINTURA", 2, BASE.minusSeconds(60));
        saveAttendance("conv-other-send", ATTENDANT_B_ID, BASE.minusSeconds(60));
        saveConversation("conv-legacy-send", "wa:legacy-send", "HUMAN", "reforma",
                "DECOR_REFORMA", 1, BASE.minusSeconds(60));
        mongoTemplate.insert(new Document("_id", "conv-legacy-send")
                .append("status", "ASSUMED")
                .append("assumedAt", BASE.minusSeconds(60))
                .append("updatedAt", BASE.minusSeconds(60)), "reception_human_attendance");
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);

        send("wa:missing-send", "missing-conv", "Oi", attendant)
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        send("wa:ai-send", "ai-conv", "Oi", attendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_HUMAN"));
        send("wa:wait-send", "wait-conv", "Oi", attendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ASSUMED"));
        send("wa:other-send", "other-conv", "Oi", attendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));
        send("wa:other-send", "other-conv-ceo", "Oi", ceo)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));
        send("wa:legacy-send", "legacy-conv", "Oi", attendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));
        send("wa!invalid", "invalid-contact", "Oi", attendant)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_contact"));

        verifyNoInteractions(whatsAppMessageGateway);
        assertThat(mongoTemplate.findAll(Document.class, "operator_message_operations")).isEmpty();
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages")).isEmpty();
    }

    @Test
    void rejectsClosedWindowAndUnavailableRecipientWithoutCallingChannel() throws Exception {
        saveConversation("conv-closed", "wa:closed", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE.minusSeconds(60));
        saveAttendance("conv-closed", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:closed", ADDRESS);
        saveInbound("inbound-closed", "event-closed", "conv-closed", "wa:closed",
                "Mensagem antiga", clock.instant().minus(Duration.ofHours(25)));
        saveConversation("conv-no-address", "wa:no-address", "HUMAN", "orçamento",
                "DECOR_PINTURA", 1, BASE.minusSeconds(60));
        saveAttendance("conv-no-address", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveInbound("inbound-no-address", "event-no-address", "conv-no-address", "wa:no-address",
                "Oi", BASE.minusSeconds(1800));
        saveConversation("conv-synthetic", "poc:synthetic", "HUMAN", "reforma",
                "DECOR_REFORMA", 1, BASE.minusSeconds(60));
        saveAttendance("conv-synthetic", ATTENDANT_A_ID, BASE.minusSeconds(60));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        send("wa:closed", "closed-window", "Oi", attendant)
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("WINDOW_CLOSED"));
        send("wa:no-address", "no-recipient", "Oi", attendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECIPIENT_UNAVAILABLE"));
        verifyNoInteractions(whatsAppMessageGateway);
        assertThat(mongoTemplate.findAll(Document.class, "operator_message_operations")).isEmpty();
        Document conversation = mongoTemplate.findById("conv-closed", Document.class,
                "reception_conversations");
        assertThat(conversation).isNotNull();
        assertThat(conversation.getString("mode")).isEqualTo("HUMAN");
        assertThat(mongoTemplate.findById("conv-closed", Document.class,
                "reception_human_attendance")).isNotNull();

        send("poc:synthetic", "synthetic-message", "Mensagem sintética", attendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false));
        verifyNoInteractions(whatsAppMessageGateway);
        Document synthetic = mongoTemplate.findOne(Query.query(
                org.springframework.data.mongodb.core.query.Criteria.where("conversationId").is("conv-synthetic")
                        .and("direction").is("OUTBOUND")), Document.class, "reception_messages");
        assertThat(synthetic).isNotNull();
        assertThat(synthetic.getString("text")).isEqualTo("Mensagem sintética");
        assertThat(mongoTemplate.findById("synthetic-message", Document.class,
                "operator_message_operations").getString("state")).isEqualTo("SENT");
    }

    @Test
    void sendsOnceRecoversIdenticalRetryAndRejectsDivergentContent() throws Exception {
        saveConversation("conv-send-once", "wa:send-once", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 5, BASE.minusSeconds(60));
        saveAttendance("conv-send-once", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:send-once", ADDRESS);
        saveInbound("inbound-send-once", "event-send-once", "conv-send-once", "wa:send-once",
                "Oi", BASE.minusSeconds(3600));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        String original = "  Olá, tudo bem?  ";

        MvcResult first = send("wa:send-once", "message-once-1", original, attendant)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.contactId").value("wa:send-once"))
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.text").value(original))
                .andReturn();
        JsonNode firstBody = JSON.readTree(first.getResponse().getContentAsString());
        String eventId = firstBody.get("eventId").asText();
        assertThat(eventId).isNotBlank();
        verify(whatsAppMessageGateway).sendTextMessage(ADDRESS, original);
        assertThat(outboundMessages("conv-send-once")).hasSize(1);
        assertThat(outboundMessages("conv-send-once").getFirst().getString("text")).isEqualTo(original);
        Document operation = mongoTemplate.findById("message-once-1", Document.class,
                "operator_message_operations");
        assertThat(operation.getString("state")).isEqualTo("SENT");
        assertThat(operation.getString("actorId")).isEqualTo(ATTENDANT_A_ID);
        assertThat(operation.getString("text")).isEqualTo(original);
        assertThat(mongoTemplate.findById("conv-send-once", Document.class,
                "reception_conversations").getString("mode")).isEqualTo("HUMAN");

        clock.advance(Duration.ofHours(25));
        Cookie freshAttendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        send("wa:send-once", "message-once-1", original, freshAttendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.eventId").value(eventId))
                .andExpect(jsonPath("$.text").value(original));
        verify(whatsAppMessageGateway).sendTextMessage(ADDRESS, original);
        assertThat(outboundMessages("conv-send-once")).hasSize(1);

        send("wa:send-once", "message-once-1", "Conteúdo divergente", freshAttendant)
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        assertThat(outboundMessages("conv-send-once")).hasSize(1);

        saveConversation("conv-send-other", "wa:send-other", "HUMAN", "orçamento",
                "DECOR_PINTURA", 1, BASE.minusSeconds(60));
        saveAttendance("conv-send-other", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:send-other", "5500000000103");
        send("wa:send-other", "message-once-1", original, freshAttendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        verify(whatsAppMessageGateway).sendTextMessage(ADDRESS, original);
        assertThat(outboundMessages("conv-send-other")).isEmpty();
    }

    @Test
    void concurrentCallsWithSameKeyInvokeAdapterOnce() throws Exception {
        saveConversation("conv-race-msg", "wa:race-msg", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE.minusSeconds(60));
        saveAttendance("conv-race-msg", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:race-msg", ADDRESS);
        saveInbound("inbound-race-msg", "event-race-msg", "conv-race-msg", "wa:race-msg",
                "Oi", BASE.minusSeconds(1800));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            calls.incrementAndGet();
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("adapter release timed out");
            }
            return null;
        }).when(whatsAppMessageGateway).sendTextMessage(anyString(), anyString());

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (int attempt = 0; attempt < 2; attempt++) {
                futures.add(pool.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("concurrent start timed out");
                    }
                    return mvc.perform(post(CONVERSATIONS + "/wa:race-msg/messages")
                                    .header(HttpHeaders.ORIGIN, ORIGIN)
                                    .header("Idempotency-Key", "race-key")
                                    .cookie(attendant)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(textBody("Mensagem concorrente")))
                            .andReturn();
                }));
            }
            start.countDown();
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            release.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            assertThat(results).allSatisfy(result -> {
                assertThat(result.getResponse().getStatus()).isEqualTo(200);
                assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            });
            long firstCount = results.stream().filter(result -> body(result).contains("\"duplicate\":false")).count();
            long duplicateCount = results.stream().filter(result -> body(result).contains("\"duplicate\":true")).count();
            assertThat(firstCount).isEqualTo(1);
            assertThat(duplicateCount).isEqualTo(1);
            String eventId1 = JSON.readTree(body(results.get(0))).get("eventId").asText();
            String eventId2 = JSON.readTree(body(results.get(1))).get("eventId").asText();
            assertThat(eventId1).isEqualTo(eventId2);
        } finally {
            pool.shutdownNow();
        }
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-race-msg")).hasSize(1);
        assertThat(mongoTemplate.findById("race-key", Document.class,
                "operator_message_operations").getString("state")).isEqualTo("SENT");
    }

    @Test
    void definitePreAcceptanceFailureIsNotResentAndAllowsNewManualSend() throws Exception {
        saveConversation("conv-definite", "wa:definite", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE.minusSeconds(60));
        saveAttendance("conv-definite", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:definite", ADDRESS);
        saveInbound("inbound-definite", "event-definite", "conv-definite", "wa:definite",
                "Oi", BASE.minusSeconds(1800));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            calls.incrementAndGet();
            throw new ProviderMessageRejectedException("recusa antes do aceite");
        }).when(whatsAppMessageGateway).sendTextMessage(anyString(), anyString());

        send("wa:definite", "definite-1", "Tentativa", attendant)
                .andExpect(status().isBadGateway())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("SEND_FAILED"));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-definite")).isEmpty();
        Document failed = mongoTemplate.findById("definite-1", Document.class,
                "operator_message_operations");
        assertThat(failed.getString("state")).isEqualTo("FAILED");
        assertThat(failed.getString("failureCode")).isEqualTo("SEND_FAILED");
        assertThat(mongoTemplate.findById("conv-definite", Document.class,
                "reception_conversations").getString("mode")).isEqualTo("HUMAN");

        send("wa:definite", "definite-1", "Tentativa", attendant)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("SEND_FAILED"));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-definite")).isEmpty();

        doAnswer(invocation -> {
            calls.incrementAndGet();
            return null;
        }).when(whatsAppMessageGateway).sendTextMessage(anyString(), anyString());
        send("wa:definite", "definite-2", "Tentativa", attendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false));
        assertThat(calls.get()).isEqualTo(2);
        assertThat(outboundMessages("conv-definite")).hasSize(1);
        assertThat(outboundMessages("conv-definite").getFirst().getString("text")).isEqualTo("Tentativa");

        send("wa:definite", "definite-1", "Tentativa", attendant)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("SEND_FAILED"));
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void uncertainOutcomeAfterAcceptanceIsPendingBlocksNewSendAndReconcilesWithoutResend()
            throws Exception {
        saveConversation("conv-uncertain", "wa:uncertain", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE.minusSeconds(60));
        saveAttendance("conv-uncertain", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:uncertain", ADDRESS);
        saveInbound("inbound-uncertain", "event-uncertain", "conv-uncertain", "wa:uncertain",
                "Oi", BASE.minusSeconds(1800));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            calls.incrementAndGet();
            throw new IllegalStateException("falha de rede depois do possível aceite");
        }).when(whatsAppMessageGateway).sendTextMessage(anyString(), anyString());

        String original = "Mensagem incerta";
        send("wa:uncertain", "uncertain-1", original, attendant)
                .andExpect(status().isBadGateway())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("SEND_PENDING"));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-uncertain")).isEmpty();
        Document pending = mongoTemplate.findById("uncertain-1", Document.class,
                "operator_message_operations");
        assertThat(pending.getString("state")).isEqualTo("PENDING");
        assertThat(pending.getString("failureCode")).isEqualTo("SEND_PENDING");
        assertThat(pending.getString("text")).isEqualTo(original);
        assertThat(mongoTemplate.findById("conv-uncertain", Document.class,
                "reception_conversations").getString("mode")).isEqualTo("HUMAN");

        send("wa:uncertain", "uncertain-1", original, attendant)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("SEND_PENDING"));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-uncertain")).isEmpty();

        OperatorConversationMessagingService restarted = new OperatorConversationMessagingService(
                conversationsGateway, transcriptGateway, addressGateway,
                whatsAppMessageGateway, operationGateway, mutationGuard, clock);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> restarted.send("wa:uncertain",
                        "uncertain-1", original,
                        new OperatorIdentity.Principal(ATTENDANT_A_ID, "Atendente A",
                                ATTENDANT_A_EMAIL, "ATTENDANT")))
                .isInstanceOf(OperatorMessagingException.class)
                .extracting(failure -> ((OperatorMessagingException) failure).code())
                .isEqualTo(OperatorMessagingException.Code.SEND_PENDING);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-uncertain")).isEmpty();

        send("wa:uncertain", "uncertain-2", "Outra mensagem", attendant)
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("MESSAGE_PENDING"));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-uncertain")).isEmpty();
        assertThat(mongoTemplate.findById("uncertain-2", Document.class,
                "operator_message_operations")).isNull();

        mvc.perform(post(CONVERSATIONS + "/wa:uncertain/messages/reconcile")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("uncertain-1", "SENT")))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.text").value(original));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-uncertain")).hasSize(1);
        Document reconciled = mongoTemplate.findById("uncertain-1", Document.class,
                "operator_message_operations");
        assertThat(reconciled.getString("state")).isEqualTo("SENT");
        assertThat(reconciled.get("reconciledAt")).isNotNull();
        assertThat(mongoTemplate.findById("conv-uncertain", Document.class,
                "reception_conversations").getString("mode")).isEqualTo("HUMAN");

        send("wa:uncertain", "uncertain-1", original, attendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.text").value(original));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-uncertain")).hasSize(1);

        doAnswer(invocation -> {
            calls.incrementAndGet();
            return null;
        }).when(whatsAppMessageGateway).sendTextMessage(anyString(), anyString());
        send("wa:uncertain", "uncertain-2", "Outra mensagem", attendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false));
        assertThat(calls.get()).isEqualTo(2);
        assertThat(outboundMessages("conv-uncertain")).hasSize(2);

        mvc.perform(post(CONVERSATIONS + "/wa:uncertain/messages/reconcile")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("uncertain-1", "SENT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(true));
        mvc.perform(post(CONVERSATIONS + "/wa:uncertain/messages/reconcile")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("uncertain-1", "FAILED")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_RESOLVED"));
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void reconciledFailedPendingAllowsNewManualSendWithoutRecordingPendingContent() throws Exception {
        saveConversation("conv-uncertain-failed", "wa:uncertain-failed", "HUMAN", "orçamento",
                "DECOR_PINTURA", 2, BASE.minusSeconds(60));
        saveAttendance("conv-uncertain-failed", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:uncertain-failed", ADDRESS);
        saveInbound("inbound-uncertain-failed", "event-uncertain-failed", "conv-uncertain-failed",
                "wa:uncertain-failed", "Oi", BASE.minusSeconds(1800));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            calls.incrementAndGet();
            throw new IllegalStateException("tempo esgotado");
        }).when(whatsAppMessageGateway).sendTextMessage(anyString(), anyString());

        send("wa:uncertain-failed", "unc-fail-1", "Mensagem pendente", attendant)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("SEND_PENDING"));
        send("wa:uncertain-failed", "unc-fail-2", "Nova mensagem", attendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MESSAGE_PENDING"));
        assertThat(calls.get()).isEqualTo(1);

        mvc.perform(post(CONVERSATIONS + "/wa:uncertain-failed/messages/reconcile")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("unc-fail-1", "FAILED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.duplicate").value(false));
        assertThat(outboundMessages("conv-uncertain-failed")).isEmpty();
        Document failed = mongoTemplate.findById("unc-fail-1", Document.class,
                "operator_message_operations");
        assertThat(failed.getString("state")).isEqualTo("FAILED");
        assertThat(failed.getString("failureCode")).isEqualTo("RECONCILED_NOT_SENT");

        send("wa:uncertain-failed", "unc-fail-1", "Mensagem pendente", attendant)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("SEND_FAILED"));
        assertThat(calls.get()).isEqualTo(1);

        doAnswer(invocation -> {
            calls.incrementAndGet();
            return null;
        }).when(whatsAppMessageGateway).sendTextMessage(anyString(), anyString());
        send("wa:uncertain-failed", "unc-fail-2", "Nova mensagem", attendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));
        assertThat(calls.get()).isEqualTo(2);
        assertThat(outboundMessages("conv-uncertain-failed")).hasSize(1);
        assertThat(outboundMessages("conv-uncertain-failed").getFirst().getString("text"))
                .isEqualTo("Nova mensagem");
    }

    @Test
    void responseInProgressIsLinearizedWithReleaseAndPreservesHistory() throws Exception {
        saveConversation("conv-msg-release-race", "wa:release-race", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE.minusSeconds(60));
        saveAttendance("conv-msg-release-race", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:release-race", ADDRESS);
        saveInbound("inbound-release-race", "event-release-race", "conv-msg-release-race",
                "wa:release-race", "Oi", BASE.minusSeconds(1800));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch allowFinish = new CountDownLatch(1);
        doAnswer(invocation -> {
            calls.incrementAndGet();
            entered.countDown();
            if (!allowFinish.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("adapter wait timed out");
            }
            return null;
        }).when(whatsAppMessageGateway).sendTextMessage(anyString(), anyString());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> response = pool.submit(() -> mvc.perform(
                            post(CONVERSATIONS + "/wa:release-race/messages")
                                    .header(HttpHeaders.ORIGIN, ORIGIN)
                                    .header("Idempotency-Key", "release-race-key")
                                    .cookie(attendant)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(textBody("Mensagem durante liberação")))
                    .andReturn());
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> release = pool.submit(() -> mvc.perform(
                            post(CONVERSATIONS + "/wa:release-race/release")
                                    .header(HttpHeaders.ORIGIN, ORIGIN)
                                    .cookie(ceo)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(reasonBody("Liberação durante resposta")))
                    .andReturn());
            Thread.sleep(250);
            assertThat(release.isDone()).isFalse();
            allowFinish.countDown();
            MvcResult responseResult = response.get(15, TimeUnit.SECONDS);
            assertThat(responseResult.getResponse().getStatus()).isEqualTo(200);
            assertThat(responseResult.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            assertThat(body(responseResult))
                    .contains("\"status\":\"SENT\"")
                    .contains("\"duplicate\":false")
                    .contains("Mensagem durante liberação");
            MvcResult releaseResult = release.get(15, TimeUnit.SECONDS);
            assertThat(releaseResult.getResponse().getStatus()).isEqualTo(200);
            assertThat(body(releaseResult)).contains("\"status\":\"WAITING\"");
        } finally {
            pool.shutdownNow();
        }
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-msg-release-race")).hasSize(1);
        assertThat(outboundMessages("conv-msg-release-race").getFirst().getString("text"))
                .isEqualTo("Mensagem durante liberação");
        assertThat(mongoTemplate.findById("conv-msg-release-race", Document.class,
                "reception_human_attendance")).isNull();
        assertThat(mongoTemplate.findById("conv-msg-release-race", Document.class,
                "reception_conversations").getString("mode")).isEqualTo("HUMAN");
        assertThat(mongoTemplate.findById("release-race-key", Document.class,
                "operator_message_operations").getString("state")).isEqualTo("SENT");

        send("wa:release-race", "after-release-race", "Outra mensagem", attendant)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ASSUMED"));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outboundMessages("conv-msg-release-race")).hasSize(1);
        assertThat(mongoTemplate.findById("after-release-race", Document.class,
                "operator_message_operations")).isNull();
    }

    @Test
    void releaseWinsBeforeResponseAndRejectsWithoutChannelCallOrHistory() throws Exception {
        saveConversation("conv-msg-release-wins", "wa:release-wins", "HUMAN", "orçamento",
                "DECOR_PINTURA", 2, BASE.minusSeconds(60));
        saveAttendance("conv-msg-release-wins", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:release-wins", ADDRESS);
        saveInbound("inbound-release-wins", "event-release-wins", "conv-msg-release-wins",
                "wa:release-wins", "Oi", BASE.minusSeconds(1800));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);

        mvc.perform(post(CONVERSATIONS + "/wa:release-wins/release")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reasonBody("Conversa sem responsável ativo")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING"));

        send("wa:release-wins", "after-release-wins", "Não deve ser enviada", attendant)
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("NOT_ASSUMED"));
        verifyNoInteractions(whatsAppMessageGateway);
        assertThat(outboundMessages("conv-msg-release-wins")).isEmpty();
        assertThat(mongoTemplate.findById("after-release-wins", Document.class,
                "operator_message_operations")).isNull();
        assertThat(mongoTemplate.findById("conv-msg-release-wins", Document.class,
                "reception_human_attendance")).isNull();
        assertThat(mongoTemplate.findById("conv-msg-release-wins", Document.class,
                "reception_conversations").getString("mode")).isEqualTo("HUMAN");
    }

    @Test
    void auditsMessagesWithoutCopyingContentContactOrSecrets(CapturedOutput output) throws Exception {
        saveConversation("conv-audit-id-001", "wa:audit-contact", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE.minusSeconds(60));
        saveAttendance("conv-audit-id-001", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:audit-contact", SYNTHETIC_ADDRESS);
        saveInbound("inbound-audit", "event-audit-message", "conv-audit-id-001",
                "wa:audit-contact", "Mensagem recebida", BASE.minusSeconds(1800));
        saveConversation("conv-audit-closed-002", "wa:audit-closed", "HUMAN", "orçamento",
                "DECOR_PINTURA", 1, BASE.minusSeconds(60));
        saveAttendance("conv-audit-closed-002", ATTENDANT_A_ID, BASE.minusSeconds(60));
        saveAddress("wa:audit-closed", "5500000000107");
        saveInbound("inbound-audit-closed", "event-audit-closed", "conv-audit-closed-002",
                "wa:audit-closed", "Mensagem antiga", BASE.minus(Duration.ofHours(25)));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        String token = attendant.getValue();

        String secret = "conteudo-privado-987654";
        send("wa:audit-contact", "audit-key-1", secret, attendant)
                .andExpect(status().isOk());
        send("wa:audit-contact", "audit-key-1", secret, attendant)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
        send("wa:audit-contact", "audit-key-1", "conteudo-divergente-123", attendant)
                .andExpect(status().isConflict());
        send("wa:audit-closed", "audit-key-closed", "conteudo-janela-555", attendant)
                .andExpect(status().isConflict());

        String audit = output.getOut().lines()
                .filter(line -> line.contains("event=operator_message"))
                .reduce("", (left, right) -> left + "\n" + right);
        assertThat(audit)
                .contains("event=operator_message")
                .contains("action=send")
                .contains("operatorId=" + ATTENDANT_A_ID)
                .contains("conversationRef=conv-audit-id-001")
                .contains("conversationRef=conv-audit-closed-002")
                .contains("at=2026-12-23T12:00:00Z")
                .contains("result=ok")
                .contains("result=duplicate")
                .contains("result=idempotency_conflict")
                .contains("result=window_closed")
                .doesNotContain(secret)
                .doesNotContain("conteudo-divergente-123")
                .doesNotContain("conteudo-janela-555")
                .doesNotContain("Mensagem recebida")
                .doesNotContain("wa:audit")
                .doesNotContain("wa:audit-contact")
                .doesNotContain("wa:audit-closed")
                .doesNotContain(SYNTHETIC_ADDRESS)
                .doesNotContain(ATTENDANT_A_EMAIL)
                .doesNotContain(ATTENDANT_B_EMAIL)
                .doesNotContain(CEO_EMAIL)
                .doesNotContain(PASSWORD_HASH)
                .doesNotContain(PASSWORD)
                .doesNotContain(ATTENDANT_PASSWORD)
                .doesNotContain(token)
                .doesNotContain("audit-key-1")
                .doesNotContain("audit-key-closed");
    }

    private ResultActions send(String contactId, String key, String text, Cookie cookie)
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

    private static String textBody(String text) throws Exception {
        return JSON.writeValueAsString(Map.of("text", text));
    }

    private static String reconcileBody(String key, String outcome) throws Exception {
        return JSON.writeValueAsString(Map.of("idempotencyKey", key, "outcome", outcome));
    }

    private static String reasonBody(String reason) throws Exception {
        return JSON.writeValueAsString(Map.of("reason", reason));
    }

    private static String body(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private Cookie signIn(String email, String password) throws Exception {
        ResultActions response = mvc.perform(post(SESSION)
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        String header = response.andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
    }

    private String accountId(String email) {
        Document account = mongoTemplate.findOne(Query.query(
                        org.springframework.data.mongodb.core.query.Criteria.where("email").is(email)),
                Document.class, "operator_accounts");
        assertThat(account).isNotNull();
        return account.getString("_id");
    }

    private List<Document> outboundMessages(String conversationId) {
        return mongoTemplate.find(Query.query(
                        org.springframework.data.mongodb.core.query.Criteria.where("conversationId")
                                .is(conversationId).and("direction").is("OUTBOUND")),
                Document.class, "reception_messages");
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

    private void saveAttendance(String conversationId, String operatorId, Instant at) {
        Document attendance = new Document("_id", conversationId)
                .append("status", "ASSUMED")
                .append("assumedAt", at)
                .append("updatedAt", at);
        if (operatorId != null) {
            attendance.append("operatorId", operatorId);
        }
        mongoTemplate.insert(attendance, "reception_human_attendance");
    }

    private void saveAddress(String contactId, String address) {
        mongoTemplate.insert(new Document("_id", contactId)
                .append("address", address)
                .append("updatedAt", BASE), "reception_channel_addresses");
    }

    private void saveInbound(String id, String eventId, String conversationId, String contactId,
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
        private Instant now = BASE;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }
}
