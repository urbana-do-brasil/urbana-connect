package br.com.urbana.connect.interfaces.rest;

import br.com.urbana.connect.application.conversation.ConversationFlowService;
import br.com.urbana.connect.application.operator.OperatorPanelService;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.application.reception.HermesWebhookMessageHandler;
import br.com.urbana.connect.application.reception.MediaNormalizationService;
import br.com.urbana.connect.application.reception.MessageBatcher;
import br.com.urbana.connect.application.reception.PocReceptionBatchFlushScheduler;
import br.com.urbana.connect.application.reception.PocReceptionIngress;
import br.com.urbana.connect.application.reception.PocReceptionWorker;
import br.com.urbana.connect.application.reception.tools.DomainToolInvocationUseCase;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.AgentUsage;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.PocPendingEventGateway;
import br.com.urbana.connect.interfaces.rest.operator.OperatorPanelController;
import br.com.urbana.connect.interfaces.rest.payment.FiscalReviewController;
import br.com.urbana.connect.interfaces.rest.poc.ConversationSimulatorController;
import br.com.urbana.connect.interfaces.rest.poc.DomainToolController;
import br.com.urbana.connect.interfaces.rest.poc.PocFiscalDataController;
import br.com.urbana.connect.interfaces.rest.poc.PocJointPaymentController;
import br.com.urbana.connect.interfaces.rest.poc.PocPixPaymentController;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Channel-only homologation mode: official WhatsApp reception through Hermes
 * with the simulator, its queues and the legacy panel closed. External
 * adapters are mocks; MongoDB is an isolated test container.
 */
@SpringBootTest(properties = {
        "hermes.poc.enabled=false",
        "hermes.channel.enabled=true",
        "hermes.sessions.internal-tool-token=test-tool-token",
        "hermes.sessions.internal-tool-principal=hermes-urbana-domain",
        "operator.identity.enabled=true",
        "operator.identity.origin=https://panel.example.test",
        "operator.panel.enabled=false",
        "operator.panel.notifications.enabled=false",
        "urbana.payments.finance-token=test-finance-token",
        "urbana.payments.asaas.enabled=true",
        "urbana.payments.asaas.transport=fake",
        "urbana.payments.asaas.api-key=test-api-key-not-used",
        "urbana.payments.asaas.webhook-token=test-webhook-token-0123456789abcdef",
        "urbana.payments.briefing-base-url=http://localhost:8080",
        "whatsapp.webhook.verify-token=test-verify-token",
        "whatsapp.webhook.app-secret=0123456789abcdef0123456789abcdef"
})
@AutoConfigureMockMvc
@Testcontainers
class HermesChannelIntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String APP_SECRET = "0123456789abcdef0123456789abcdef";
    private static final String PHONE = "5511000000001";
    private static final String TOOL_PRINCIPAL = "hermes-urbana-domain";
    private static final String CEO_EMAIL = "ceo.channel@example.test";
    private static final String CEO_PASSWORD = "example long channel test password";
    private static final String HERMES_REPLY = "Resposta única do canal Hermes.";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Container
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> MONGO.getReplicaSetUrl("channel"));
    }

    @MockitoBean HermesSessionsGateway hermesSessions;
    @MockitoBean HermesResumeGateway resumeGateway;
    @MockitoBean WhatsAppMessageGateway whatsapp;
    @MockitoBean ConversationFlowService legacyConversationFlow;
    @MockitoBean DomainToolInvocationUseCase domainTools;

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired ApplicationContext context;
    @Autowired OperatorIdentity identity;

    @BeforeEach
    void setUp() {
        reset(hermesSessions, resumeGateway, whatsapp, legacyConversationFlow, domainTools);
        for (String collection : List.of(
                "reception_conversations", "reception_messages", "reception_turns",
                "reception_customer_facts", "reception_handoff_confirmations",
                "reception_handoff_notifications", "reception_human_attendance",
                "reception_channel_addresses", "reception_agent_session_links",
                "reception_domain_tool_invocations", "reception_active_turn_leases",
                "reception_contracting_orders", "reception_terms_consent_audits",
                "reception_icp_observations", "operator_conversation_returns",
                "operator_message_operations", "operator_conversation_locks",
                "operator_accounts", "operator_sessions", "operator_login_limits",
                "payment_charges", "joint_charges", "payment_events", "poc_pending_events",
                "payment_fiscal_profiles")) {
            mongoTemplate.remove(new Query(), collection);
        }
        identity.bootstrapCeo(CEO_EMAIL, "CEO de Teste", CEO_PASSWORD);

        when(hermesSessions.createSession(anyString())).thenReturn("session-channel-1");
        when(hermesSessions.history(anyString())).thenReturn(List.of());
        when(hermesSessions.chat(anyString(), any())).thenAnswer(invocation -> {
            String sessionId = invocation.getArgument(0);
            String content = JSON.writeValueAsString(Map.of(
                    "message", HERMES_REPLY, "nextAction", "AWAIT_CUSTOMER"));
            return new HermesSessionsGateway.HermesChatResult(sessionId, sessionId,
                    content, AgentUsage.empty(), Map.of());
        });
        when(resumeGateway.synchronize(anyString(), any())).thenAnswer(invocation -> {
            String sessionId = invocation.getArgument(0);
            HermesResumeGateway.ResumeContext resumeContext = invocation.getArgument(1);
            return new HermesResumeGateway.ContextSyncReceipt(resumeContext.resumeId(),
                    resumeContext.lineageId(), sessionId, resumeContext.checksum(), 1,
                    resumeContext.watermark());
        });
        when(resumeGateway.decide(anyString(), any())).thenAnswer(invocation -> {
            String sessionId = invocation.getArgument(0);
            HermesResumeGateway.ResumeCommand command = invocation.getArgument(1);
            return new HermesResumeGateway.ResumeDecision(command.resumeId(), sessionId,
                    HermesResumeGateway.Action.WAIT, "NONE", null, List.of(), "READY", 0.9);
        });
        when(domainTools.invoke(anyString(), anyString(), any(DomainToolName.class), any()))
                .thenReturn(new DomainToolInvocationUseCase.InvocationResult(
                        Map.of("status", "PRESENTED"), "turn-1:prepare_terms:hash", false));
    }

    @Test
    void routesSignedWhatsAppWebhookToHermesOnceWithoutExternalOutputAndWithoutDuplicates() throws Exception {
        String payload = webhookPayload("wamid-channel-1", PHONE, "Oi, quero falar com a Urba");

        mvc.perform(post("/api/webhook")
                        .header("X-Hub-Signature-256", signature(payload))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk());

        verify(hermesSessions).chat(eq("session-channel-1"),
                org.mockito.ArgumentMatchers.argThat(request ->
                        "Oi, quero falar com a Urba".equals(request.input())));
        verify(whatsapp).sendTextMessage(eq(PHONE), org.mockito.ArgumentMatchers.argThat(text -> text.contains(HERMES_REPLY)));
        verifyNoInteractions(legacyConversationFlow);

        mvc.perform(post("/api/webhook")
                        .header("X-Hub-Signature-256", signature(payload))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk());

        verify(hermesSessions, times(1)).chat(eq("session-channel-1"), any());
        verify(whatsapp, times(1)).sendTextMessage(eq(PHONE), org.mockito.ArgumentMatchers.argThat(text -> text.contains(HERMES_REPLY)));
        verifyNoInteractions(legacyConversationFlow);
        assertThat(context.getBeansOfType(HermesWebhookMessageHandler.class)).hasSize(1);
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages"))
                .filteredOn(message -> "OUTBOUND".equals(message.getString("direction")))
                .hasSize(1);
    }

    @Test
    void rejectsUnsignedWebhookBeforeAnySideEffect() throws Exception {
        String payload = webhookPayload("wamid-channel-unsigned", PHONE, "Oi sem assinatura");

        mvc.perform(post("/api/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden());

        verifyNoInteractions(hermesSessions, resumeGateway, whatsapp, legacyConversationFlow, domainTools);
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages")).isEmpty();
    }

    @Test
    void financeQueueAuthorizesValidBearerAndRefusesInvalidAccess() throws Exception {
        String queue = "/internal/finance/fiscal-reviews";
        assertThat(context.getBeansOfType(FiscalReviewController.class)).hasSize(1);

        mvc.perform(get(queue).header("Authorization", "Bearer test-finance-token"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$").isArray());
        mvc.perform(get(queue).header("Authorization", "Bearer invalid"))
                .andExpect(status().isForbidden());
        mvc.perform(get(queue))
                .andExpect(status().isForbidden());
        mvc.perform(get(queue + "/missing").header("Authorization", "Bearer test-finance-token"))
                .andExpect(status().isConflict());
    }

    @Test
    void simulatorTestRoutesAndQueuesStayClosedWhileReceptionRemainsWired() {
        assertThat(context.getBeansOfType(HermesWebhookMessageHandler.class)).hasSize(1);
        assertThat(context.getBeansOfType(DomainToolController.class)).hasSize(1);
        assertThat(context.getBeansOfType(ConversationSimulatorController.class)).isEmpty();
        assertThat(context.getBeansOfType(PocReceptionIngress.class)).isEmpty();
        assertThat(context.getBeansOfType(PocReceptionWorker.class)).isEmpty();
        assertThat(context.getBeansOfType(PocReceptionBatchFlushScheduler.class)).isEmpty();
        assertThat(context.getBeansOfType(MessageBatcher.class)).isEmpty();
        assertThat(context.getBeansOfType(MediaNormalizationService.class)).isEmpty();
        assertThat(context.getBeansOfType(PocPendingEventGateway.class)).isEmpty();
        assertThat(context.getBeansOfType(PocFiscalDataController.class)).isEmpty();
        assertThat(context.getBeansOfType(PocJointPaymentController.class)).isEmpty();
        assertThat(context.getBeansOfType(PocPixPaymentController.class)).isEmpty();
        assertThat(context.getBeansOfType(OperatorPanelController.class)).isEmpty();
        assertThat(context.getBeansOfType(OperatorPanelService.class)).isEmpty();
        assertThat(context.getEnvironment().getProperty("urbana.briefing.poc-fixtures-enabled", Boolean.class, false))
                .isFalse();
    }

    @Test
    void simulatorEndpointsAreUnavailableInChannelMode() throws Exception {
        mvc.perform(get("/api/poc/conversations/metrics")).andExpect(status().isForbidden());
        mvc.perform(get("/api/poc/conversations/ana")).andExpect(status().isForbidden());
        mvc.perform(post("/api/poc/conversations/ana/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"oi\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void internalDomainToolsStayProtectedByBearerTokenAndPrincipal() throws Exception {
        String body = JSON.writeValueAsString(Map.of(
                "sessionId", "session-tool",
                "principal", TOOL_PRINCIPAL,
                "arguments", Map.of("serviceType", "DECOR")));

        mvc.perform(post("/internal/poc/domain-tools/prepare_terms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("ACCESS_DENIED"));
        mvc.perform(post("/internal/poc/domain-tools/prepare_terms")
                        .header("Authorization", "Bearer wrong")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/poc/domain-tools/prepare_terms")
                        .header("Authorization", "Bearer test-tool-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "sessionId", "session-tool",
                                "principal", "model-chosen",
                                "arguments", Map.of("serviceType", "DECOR")))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(domainTools);

        mvc.perform(post("/internal/poc/domain-tools/prepare_terms")
                        .header("Authorization", "Bearer test-tool-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.idempotencyKey").doesNotExist());
        verify(domainTools).invoke(eq("session-tool"), eq(TOOL_PRINCIPAL),
                eq(DomainToolName.PREPARE_TERMS), eq(Map.of("serviceType", "DECOR")));
    }

    @Test
    void individualPanelWorksWithoutSimulationAndRejectsLegacySharedToken() throws Exception {
        Instant now = Instant.now();
        mongoTemplate.insert(new Document("_id", "conv-channel-panel")
                .append("contactId", "wa:panel")
                .append("mode", "HUMAN")
                .append("commercialStage", "ICP")
                .append("selectedService", "DECOR_INTERIORES")
                .append("termsStatus", "NOT_PRESENTED")
                .append("paymentStatus", "NOT_STARTED")
                .append("handoffReason", "dúvida técnica")
                .append("createdAt", now.minusSeconds(300))
                .append("updatedAt", now.minusSeconds(120))
                .append("version", 3)
                .append("resumeStatus", "NONE")
                .append("resumeBoundarySequence", 0), "reception_conversations");
        mongoTemplate.insert(new Document("_id", "message-channel-1")
                .append("eventId", "event-channel-1")
                .append("correlationId", "corr-channel-1")
                .append("conversationId", "conv-channel-panel")
                .append("contactId", "wa:panel")
                .append("direction", "INBOUND")
                .append("senderType", "CONTACT")
                .append("type", "TEXT")
                .append("text", "oi, preciso de ajuda")
                .append("createdAt", now.minusSeconds(60)), "reception_messages");
        mongoTemplate.insert(new Document("_id", "wa:panel")
                .append("address", PHONE)
                .append("updatedAt", now.minusSeconds(60)), "reception_channel_addresses");
        mongoTemplate.insert(new Document("_id", "wa:panel")
                .append("hermesSessionId", "session-panel")
                .append("status", "ACTIVE")
                .append("createdAt", now.minusSeconds(300))
                .append("lastUsedAt", now.minusSeconds(60))
                .append("version", 0)
                .append("lineage", List.of()), "reception_agent_session_links");

        mvc.perform(get("/api/operator/conversations")
                        .header("Authorization", "Bearer legacy-shared-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));

        Cookie cookie = signIn(CEO_EMAIL, CEO_PASSWORD);
        mvc.perform(get("/api/operator/conversations").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.conversations[0].contactId").value("wa:panel"))
                .andExpect(jsonPath("$.conversations[0].status").value("WAITING"));

        mvc.perform(post("/api/operator/conversations/wa:panel/assume")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSUMED"));

        String answer = "Resposta autenticada do painel individual.";
        mvc.perform(post("/api/operator/conversations/wa:panel/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "panel-channel-1")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("text", answer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false));
        verify(whatsapp).sendTextMessage(PHONE, answer);

        MvcResult detail = mvc.perform(get("/api/operator/conversations/wa:panel").cookie(cookie))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode detailJson = JSON.readTree(detail.getResponse().getContentAsString());
        long version = detailJson.get("version").asLong();

        mvc.perform(post("/api/operator/conversations/wa:panel/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "return-channel-1")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result").value("confirmed"));
        verify(resumeGateway).synchronize(eq("session-panel"), any());
        verify(resumeGateway).decide(eq("session-panel"), any());
    }

    private Cookie signIn(String email, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/operator/session")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
    }

    private static String webhookPayload(String messageId, String phone, String body) {
        return """
                {
                  "object": "whatsapp_business_account",
                  "entry": [{
                    "changes": [{
                      "value": {"messages": [{
                        "id": "%s",
                        "from": "%s",
                        "type": "text",
                        "text": {"body": "%s"}
                      }]}
                    }]
                  }]
                }
                """.formatted(messageId, phone, body);
    }

    private static String signature(String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(APP_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
