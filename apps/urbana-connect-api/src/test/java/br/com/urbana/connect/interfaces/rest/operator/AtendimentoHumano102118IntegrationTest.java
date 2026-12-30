package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.conversation.InboundWhatsAppMessage;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.application.reception.HermesWebhookMessageHandler;
import br.com.urbana.connect.application.reception.tools.DomainToolInvocationUseCase;
import br.com.urbana.connect.application.reception.tools.StatefulDomainToolService;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.AgentUsage;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.SpringDataHandoffConfirmationRepository;
import br.com.urbana.connect.interfaces.rest.WebhookCanonicalEventMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Isolated local acceptance checks for #102 and #118. Uses only synthetic
 * contacts, real MongoDB in a container, and mocked Hermes/WhatsApp/resume
 * adapters. No external message, billing call, or shared environment is used.
 */
@SpringBootTest(properties = {
        "hermes.poc.enabled=true",
        "hermes.poc.batch-flush-interval=24h",
        "hermes.poc.worker-parallelism=1",
        "hermes.sessions.internal-tool-token=test-tool-token",
        "hermes.sessions.internal-tool-principal=hermes-urbana-domain",
        "operator.identity.enabled=true",
        "operator.identity.origin=https://panel.example.test",
        "operator.panel.enabled=false",
        "operator.panel.notifications.enabled=false",
        "urbana.ai-funds.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class AtendimentoHumano102118IntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String CONVERSATIONS = "/api/operator/conversations";
    private static final String SESSION = "/api/operator/session";
    private static final String TOOL_PRINCIPAL = "hermes-urbana-domain";
    private static final String PHONE_A = "5599000000101";
    private static final String PHONE_B = "5599000000202";
    private static final String PHONE_C = "5599000000303";
    private static final String ATTENDANT_ID = "atendimento-attendant-0001";
    private static final String ATTENDANT_EMAIL = "atendente.atendimento@example.test";
    private static final String ATTENDANT_PASSWORD = "senha longa sintetica atendimento";
    private static final String CEO_EMAIL = "ceo.atendimento@example.test";
    private static final String CEO_PASSWORD = "senha longa sintetica ceo 102";
    private static final String ATTENDANT_NAME = "Atendente de Teste";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("atendimento-102-118"));
    }

    @MockitoBean HermesSessionsGateway hermesSessions;
    @MockitoBean HermesResumeGateway resumeGateway;
    @MockitoBean WhatsAppMessageGateway whatsapp;
    @MockitoSpyBean HandoffConfirmationGateway handoffConfirmations;

    @Autowired HermesWebhookMessageHandler webhookHandler;
    @Autowired DomainToolInvocationUseCase domainTools;
    @Autowired ReceptionConversationGateway conversations;
    @Autowired ReceptionTranscriptGateway transcript;
    @Autowired SpringDataHandoffConfirmationRepository confirmations;
    @Autowired OperatorIdentity identity;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired MockMvc mvc;

    private final AtomicInteger sessions = new AtomicInteger();
    private final Map<String, String> sessionByContact = new ConcurrentHashMap<>();
    private final List<SentMessage> outboundAttempts = Collections.synchronizedList(new ArrayList<>());
    private final List<SentMessage> outboundAccepted = Collections.synchronizedList(new ArrayList<>());
    private final List<String> chatInputs = Collections.synchronizedList(new ArrayList<>());
    private final List<HermesResumeGateway.ResumeContext> syncedContexts =
            Collections.synchronizedList(new ArrayList<>());
    private final AtomicBoolean failNextSend = new AtomicBoolean(false);
    private volatile BiFunction<String, HermesSessionsGateway.HermesChatRequest, String> chatResponder;

    @BeforeEach
    void setUp() {
        reset(hermesSessions, resumeGateway, whatsapp);
        sessions.set(0);
        sessionByContact.clear();
        outboundAttempts.clear();
        outboundAccepted.clear();
        chatInputs.clear();
        syncedContexts.clear();
        failNextSend.set(false);
        chatResponder = (sessionId, request) -> jsonMessage("Entendi. Pode me contar mais sobre o ambiente?");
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
                "payment_charges", "joint_charges", "payment_events", "poc_pending_events")) {
            mongoTemplate.remove(new Query(), collection);
        }

        identity.bootstrapCeo(CEO_EMAIL, "CEO de Teste", CEO_PASSWORD);
        String passwordHash = new BCryptPasswordEncoder(12).encode(ATTENDANT_PASSWORD);
        mongoTemplate.insert(new Document("_id", ATTENDANT_ID)
                .append("name", ATTENDANT_NAME)
                .append("email", ATTENDANT_EMAIL)
                .append("role", "ATTENDANT")
                .append("active", true)
                .append("passwordHash", passwordHash), "operator_accounts");

        when(hermesSessions.createSession(anyString())).thenAnswer(invocation -> {
            String contactId = invocation.getArgument(0);
            return sessionByContact.computeIfAbsent(contactId,
                    ignored -> "session-" + sessions.incrementAndGet());
        });
        when(hermesSessions.history(anyString())).thenReturn(List.of());
        when(hermesSessions.chat(anyString(), any())).thenAnswer(invocation -> {
            String sessionId = invocation.getArgument(0);
            HermesSessionsGateway.HermesChatRequest request = invocation.getArgument(1);
            chatInputs.add(request.input());
            return new HermesSessionsGateway.HermesChatResult(sessionId, sessionId,
                    chatResponder.apply(sessionId, request), AgentUsage.empty(), Map.of());
        });

        when(resumeGateway.synchronize(anyString(), any())).thenAnswer(invocation -> {
            String sessionId = invocation.getArgument(0);
            HermesResumeGateway.ResumeContext context = invocation.getArgument(1);
            syncedContexts.add(context);
            return new HermesResumeGateway.ContextSyncReceipt(context.resumeId(), context.lineageId(),
                    sessionId, context.checksum(), context.watermark(), context.watermark());
        });
        when(resumeGateway.decide(anyString(), any())).thenAnswer(invocation -> {
            String sessionId = invocation.getArgument(0);
            HermesResumeGateway.ResumeCommand command = invocation.getArgument(1);
            return new HermesResumeGateway.ResumeDecision(command.resumeId(), sessionId,
                    HermesResumeGateway.Action.WAIT, "NONE", null, List.of(), "WAIT", 1.0);
        });

        doAnswer(invocation -> {
            String phone = invocation.getArgument(0);
            String text = invocation.getArgument(1);
            SentMessage message = new SentMessage(phone, text);
            outboundAttempts.add(message);
            if (failNextSend.compareAndSet(true, false)) {
                throw new IllegalStateException("provider unavailable for synthetic test");
            }
            outboundAccepted.add(message);
            return null;
        }).when(whatsapp).sendTextMessage(anyString(), anyString());
    }

    @Test
    void requestedHandoffConfirmsOnceAnswersStatusKeepsSilenceAndPreservesContextThroughPanelAndReturn()
            throws Exception {
        chatResponder = (sessionId, request) -> {
            if (request.input().contains("arquiteta")) {
                domainTools.invoke(sessionId, TOOL_PRINCIPAL, DomainToolName.REQUEST_HUMAN_HANDOFF,
                        Map.of("reason", "cliente pediu para falar com a arquiteta"));
                return jsonMessage("Vou encaminhar sua conversa.", "HANDOFF",
                        "cliente pediu para falar com a arquiteta");
            }
            return jsonMessage("Entendi. Para pintar o quarto, qual cor você pensa?");
        };

        handle(PHONE_A, "wamid-a-1", "Oi, quero pintar o quarto de rosa");
        assertThat(outboundAccepted).singleElement().satisfies(message -> {
            assertThat(message.phone()).isEqualTo(PHONE_A);
            assertThat(message.text()).contains("pintar o quarto");
        });
        String contactId = contactId(PHONE_A);
        assertThat(conversations.findByContactId(contactId).orElseThrow().mode())
                .isEqualTo(ReceptionMode.AI);
        int chatsBeforeHandoff = chatInputs.size();

        handle(PHONE_A, "wamid-a-2", "Quero falar com a arquiteta");
        ReceptionConversation human = conversations.findByContactId(contactId).orElseThrow();
        assertThat(human.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(human.handoffReason()).contains("arquiteta");
        assertThat(chatInputs).hasSize(chatsBeforeHandoff + 1);
        assertThat(outboundAccepted).hasSize(2);
        SentMessage confirmation = outboundAccepted.get(1);
        assertThat(confirmation.text())
                .isEqualTo(StatefulDomainToolService.HUMAN_HANDOFF_ACK)
                .contains("arquiteta", "mesmo WhatsApp", "sem previsão", "status do atendimento",
                        "nenhuma nova cobrança");
        assertThat(transcript.findByConversationId(human.id()))
                .filteredOn(message -> ReceptionMessageSender.URBA.equals(message.senderType()))
                .extracting(ReceptionMessage::text)
                .containsOnlyOnce(StatefulDomainToolService.HUMAN_HANDOFF_ACK);
        assertThat(confirmations.findAll()).singleElement()
                .satisfies(doc -> {
                    assertThat(doc.getSentAt()).isNotNull();
                    assertThat(doc.getAttempts()).isEqualTo(1);
                });
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_notifications")).hasSize(1);

        handle(PHONE_A, "wamid-a-2", "Quero falar com a arquiteta");
        assertThat(outboundAttempts).hasSize(2);
        assertThat(chatInputs).hasSize(chatsBeforeHandoff + 1);

        handle(PHONE_A, "wamid-a-status-1", "status do atendimento");
        assertThat(outboundAccepted).hasSize(3);
        SentMessage statusReply = outboundAccepted.get(2);
        assertThat(statusReply.text())
                .contains("continua com a equipe neste WhatsApp")
                .contains("Ainda não há previsão de resposta")
                .contains("Não precisa repetir seu pedido")
                .doesNotContain("status do atendimento");
        assertThat(chatInputs).hasSize(chatsBeforeHandoff + 1);
        handle(PHONE_A, "wamid-a-status-1", "status do atendimento");
        assertThat(outboundAttempts).hasSize(3);
        assertThat(chatInputs).hasSize(chatsBeforeHandoff + 1);

        handle(PHONE_A, "wamid-a-status-2", "Qual o status do atendimento?");
        assertThat(outboundAccepted).hasSize(4);
        assertThat(outboundAccepted.get(3).text()).isEqualTo(statusReply.text());
        assertThat(chatInputs).hasSize(chatsBeforeHandoff + 1);
        int sendsBeforeCommonMessage = outboundAttempts.size();

        handle(PHONE_A, "wamid-a-common-1", "Pode sugerir uma cor para o quarto?");
        assertThat(outboundAttempts).hasSize(sendsBeforeCommonMessage);
        assertThat(chatInputs).hasSize(chatsBeforeHandoff + 1);

        Cookie attendant = signIn(ATTENDANT_EMAIL, ATTENDANT_PASSWORD);
        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.conversations[0].contactId").value(contactId))
                .andExpect(jsonPath("$.conversations[0].status").value("WAITING"))
                .andExpect(jsonPath("$.conversations[0].reason").value(human.handoffReason()));

        JsonNode historyBeforeAssume = body(mvc.perform(get(CONVERSATIONS + "/" + contactId)
                .cookie(attendant)).andExpect(status().isOk()).andReturn());
        List<String> historyTexts = new ArrayList<>();
        historyBeforeAssume.get("messages").forEach(node -> historyTexts.add(node.get("text").asText()));
        assertThat(historyTexts)
                .contains("Oi, quero pintar o quarto de rosa", "Quero falar com a arquiteta",
                        "status do atendimento", "Qual o status do atendimento?",
                        "Pode sugerir uma cor para o quarto?", statusReply.text(),
                        StatefulDomainToolService.HUMAN_HANDOFF_ACK);

        mvc.perform(post(CONVERSATIONS + "/" + contactId + "/assume")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSUMED"));
        String panelAnswer = "A arquiteta respondeu pelo painel: pode usar tom areia no quarto.";
        mvc.perform(post(CONVERSATIONS + "/" + contactId + "/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "panel-reply-a-1")
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("text", panelAnswer))))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.duplicate").value(false));
        assertThat(outboundAccepted).hasSize(5);
        assertThat(outboundAccepted.get(4).phone()).isEqualTo(PHONE_A);
        assertThat(outboundAccepted.get(4).text()).isEqualTo(panelAnswer);
        assertThat(transcript.findByConversationId(human.id()))
                .filteredOn(message -> ReceptionMessageSender.HUMAN.equals(message.senderType()))
                .extracting(ReceptionMessage::text)
                .containsExactly(panelAnswer);

        mvc.perform(post(CONVERSATIONS + "/" + contactId + "/messages")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "panel-reply-a-1")
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("text", panelAnswer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
        assertThat(outboundAccepted).hasSize(5);
        assertThat(transcript.findByConversationId(human.id()))
                .filteredOn(message -> ReceptionMessageSender.HUMAN.equals(message.senderType()))
                .hasSize(1);

        handle(PHONE_A, "wamid-a-common-2", "Perfeito, e o orçamento?");
        assertThat(outboundAttempts).hasSize(5);
        assertThat(chatInputs).hasSize(chatsBeforeHandoff + 1);

        JsonNode historyBeforeReturn = body(mvc.perform(get(CONVERSATIONS + "/" + contactId)
                .cookie(attendant)).andExpect(status().isOk()).andReturn());
        long version = historyBeforeReturn.get("version").asLong();
        int chatsBeforeReturn = chatInputs.size();
        MvcResult returned = mvc.perform(post(CONVERSATIONS + "/" + contactId + "/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "return-a-1")
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.duplicate").value(false))
                .andReturn();
        assertThat(JSON.readTree(returned.getResponse().getContentAsString())
                .get("version").asLong()).isGreaterThan(version);
        assertThat(conversations.findByContactId(contactId).orElseThrow().mode())
                .isEqualTo(ReceptionMode.AI);
        assertThat(mongoTemplate.findAll(Document.class, "reception_human_attendance")).isEmpty();
        assertThat(syncedContexts).hasSize(1);
        HermesResumeGateway.ResumeContext context = syncedContexts.getFirst();
        assertThat(context.messages()).extracting(HermesResumeGateway.ContextMessage::content)
                .contains("Oi, quero pintar o quarto de rosa", "Quero falar com a arquiteta",
                        "status do atendimento", "Pode sugerir uma cor para o quarto?",
                        panelAnswer, "Perfeito, e o orçamento?", statusReply.text());
        assertThat(context.messages())
                .filteredOn(message -> message.senderType().equals("HUMAN"))
                .extracting(HermesResumeGateway.ContextMessage::content)
                .containsExactly(panelAnswer);
        assertThat(context.messages())
                .filteredOn(message -> message.senderType().equals("HUMAN"))
                .extracting(HermesResumeGateway.ContextMessage::role)
                .containsExactly("human");
        assertThat(context.messages()).extracting(HermesResumeGateway.ContextMessage::sequence)
                .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, context.messages().size())
                        .boxed().toList());
        assertThat(chatInputs).hasSize(chatsBeforeReturn);

        mvc.perform(post(CONVERSATIONS + "/" + contactId + "/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "return-a-1")
                        .cookie(attendant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
        assertThat(syncedContexts).hasSize(1);

        handle(PHONE_A, "wamid-a-after-return", "Agora pode seguir com o orçamento?");
        assertThat(chatInputs).hasSize(chatsBeforeReturn + 1);
        assertThat(chatInputs.getLast()).isEqualTo("Agora pode seguir com o orçamento?");
        assertThat(outboundAccepted).hasSize(6);
        assertThat(outboundAccepted.get(5).text()).contains("Entendi");
        ReceptionConversation afterReturn = conversations.findByContactId(contactId).orElseThrow();
        assertThat(afterReturn.mode()).isEqualTo(ReceptionMode.AI);
        assertThat(afterReturn.paymentStatus().name()).isEqualTo(human.paymentStatus().name());
        assertThat(afterReturn.selectedService()).isEqualTo(human.selectedService());
        assertThat(mongoTemplate.findAll(Document.class, "payment_charges")).isEmpty();
        assertThat(mongoTemplate.findAll(Document.class, "joint_charges")).isEmpty();
        assertThat(mongoTemplate.findAll(Document.class, "reception_contracting_orders")).isEmpty();
    }

    @Test
    void spontaneousHandoffConfirmsOnceBeforeTermsOrPaymentAndKeepsAutomationSilent()
            throws Exception {
        chatResponder = (sessionId, request) -> {
            domainTools.invoke(sessionId, TOOL_PRINCIPAL, DomainToolName.REQUEST_HUMAN_HANDOFF,
                    Map.of("reason", "avaliação preliminar de fachada com escopo ambíguo"));
            return jsonMessage("Encaminhei para avaliação da arquiteta.", "HANDOFF",
                    "avaliação preliminar de fachada com escopo ambíguo");
        };

        handle(PHONE_B, "wamid-b-1", "Tenho parede e muro na mesma frente, preciso de orçamento");
        String contactId = contactId(PHONE_B);
        ReceptionConversation human = conversations.findByContactId(contactId).orElseThrow();
        assertThat(human.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(human.selectedService()).isNull();
        assertThat(human.paymentStatus().name()).isEqualTo("NOT_STARTED");
        assertThat(human.termsStatus().name()).isEqualTo("NOT_PRESENTED");
        assertThat(outboundAccepted).singleElement().satisfies(message -> {
            assertThat(message.phone()).isEqualTo(PHONE_B);
            assertThat(message.text()).isEqualTo(StatefulDomainToolService.HUMAN_HANDOFF_ACK);
        });
        assertThat(chatInputs).hasSize(1);

        handle(PHONE_B, "wamid-b-1", "Tenho parede e muro na mesma frente, preciso de orçamento");
        assertThat(outboundAttempts).hasSize(1);
        assertThat(chatInputs).hasSize(1);
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_confirmations")).hasSize(1);
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_notifications")).hasSize(1);
        assertThat(mongoTemplate.findAll(Document.class, "payment_charges")).isEmpty();
        assertThat(mongoTemplate.findAll(Document.class, "joint_charges")).isEmpty();
        assertThat(mongoTemplate.findAll(Document.class, "reception_contracting_orders")).isEmpty();

        handle(PHONE_B, "wamid-b-status", "status do atendimento");
        assertThat(outboundAccepted).hasSize(2);
        assertThat(outboundAccepted.get(1).text())
                .contains("continua com a equipe neste WhatsApp", "Ainda não há previsão de resposta");
        int sendsBeforeFreeText = outboundAttempts.size();
        handle(PHONE_B, "wamid-b-2", "Qual o valor para pintar o muro?");
        assertThat(outboundAttempts).hasSize(sendsBeforeFreeText);
        assertThat(chatInputs).hasSize(1);
        assertThat(transcript.findByConversationId(human.id()))
                .filteredOn(message -> message.direction().name().equals("INBOUND"))
                .extracting(ReceptionMessage::text)
                .contains("Tenho parede e muro na mesma frente, preciso de orçamento",
                        "status do atendimento", "Qual o valor para pintar o muro?");

        Cookie attendant = signIn(ATTENDANT_EMAIL, ATTENDANT_PASSWORD);
        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.conversations[0].contactId").value(contactId));
    }

    @Test
    void sendFailureKeepsConfirmationPendingAndRetriedDuplicateWebhookDeliversOnlyOnce()
            throws Exception {
        chatResponder = (sessionId, request) -> {
            domainTools.invoke(sessionId, TOOL_PRINCIPAL, DomainToolName.REQUEST_HUMAN_HANDOFF,
                    Map.of("reason", "cliente pediu uma pessoa"));
            return jsonMessage("Encaminhando.", "HANDOFF", "cliente pediu uma pessoa");
        };
        failNextSend.set(true);

        assertThatThrownBy(() -> handle(PHONE_C, "wamid-c-1", "Quero falar com uma pessoa"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("provider unavailable");
        String contactId = contactId(PHONE_C);
        ReceptionConversation human = conversations.findByContactId(contactId).orElseThrow();
        assertThat(human.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(outboundAttempts).hasSize(1);
        assertThat(outboundAccepted).isEmpty();
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_confirmations"))
                .singleElement().satisfies(doc -> {
                    assertThat(doc.get("sentAt")).isNull();
                    assertThat(doc.get("claimedAt")).isNull();
                    assertThat(doc.getInteger("attempts")).isEqualTo(1);
                });
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_notifications")).hasSize(1);
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages"))
                .filteredOn(message -> StatefulDomainToolService.HUMAN_HANDOFF_ACK.equals(message.get("text")))
                .hasSize(1);

        handle(PHONE_C, "wamid-c-1", "Quero falar com uma pessoa");
        assertThat(outboundAttempts).hasSize(2);
        assertThat(outboundAccepted).singleElement()
                .extracting(SentMessage::text)
                .isEqualTo(StatefulDomainToolService.HUMAN_HANDOFF_ACK);
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_confirmations"))
                .singleElement().satisfies(doc -> {
                    assertThat(doc.get("sentAt")).isNotNull();
                    assertThat(doc.get("claimedAt")).isNull();
                    assertThat(doc.getInteger("attempts")).isEqualTo(2);
                });
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_notifications")).hasSize(1);
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages"))
                .filteredOn(message -> StatefulDomainToolService.HUMAN_HANDOFF_ACK.equals(message.get("text")))
                .hasSize(1);

        handle(PHONE_C, "wamid-c-1", "Quero falar com uma pessoa");
        assertThat(outboundAttempts).hasSize(2);
        assertThat(outboundAccepted).hasSize(1);
        assertThat(chatInputs).hasSize(1);
        assertThat(transcript.findByConversationId(human.id()))
                .filteredOn(message -> message.senderType() == ReceptionMessageSender.URBA)
                .hasSize(1);
        assertThat(mongoTemplate.findAll(Document.class, "payment_charges")).isEmpty();
    }

    @Test
    void persistenceFailureAfterChannelSuccessRetriesOnlyTheWriteWithoutSecondSend() throws Exception {
        chatResponder = (sessionId, request) -> {
            domainTools.invoke(sessionId, TOOL_PRINCIPAL, DomainToolName.REQUEST_HUMAN_HANDOFF,
                    Map.of("reason", "cliente pediu uma pessoa"));
            return jsonMessage("Encaminhando.", "HANDOFF", "cliente pediu uma pessoa");
        };
        doThrow(new IllegalStateException("write failed for synthetic test"))
                .doCallRealMethod()
                .when(handoffConfirmations).markSentIfClaimed(anyString(), any(Instant.class));

        handle(PHONE_C, "wamid-c-write-1", "Quero uma pessoa");

        assertThat(outboundAttempts).hasSize(1);
        assertThat(outboundAccepted).hasSize(1);
        assertThat(outboundAccepted.getFirst().text())
                .isEqualTo(StatefulDomainToolService.HUMAN_HANDOFF_ACK);
        verify(handoffConfirmations, times(2)).markSentIfClaimed(anyString(), any(Instant.class));
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_confirmations"))
                .singleElement().satisfies(doc -> {
                    assertThat(doc.get("sentAt")).isNotNull();
                    assertThat(doc.getInteger("attempts")).isEqualTo(1);
                });
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_notifications")).hasSize(1);

        handle(PHONE_C, "wamid-c-write-1", "Quero uma pessoa");
        handle(PHONE_C, "wamid-c-write-2", "Ainda está aí?");
        assertThat(outboundAttempts).hasSize(1);
        assertThat(outboundAccepted).hasSize(1);
        assertThat(chatInputs).hasSize(1);
        ReceptionConversation human = conversations.findByContactId(contactId(PHONE_C)).orElseThrow();
        assertThat(transcript.findByConversationId(human.id()))
                .filteredOn(message -> message.senderType() == ReceptionMessageSender.URBA)
                .hasSize(1);
    }

    @Test
    void duplicateWebhookAfterDeliveredConfirmationNeverSendsAgain() throws Exception {
        chatResponder = (sessionId, request) -> {
            domainTools.invoke(sessionId, TOOL_PRINCIPAL, DomainToolName.REQUEST_HUMAN_HANDOFF,
                    Map.of("reason", "cliente pediu uma pessoa"));
            return jsonMessage("Encaminhando.", "HANDOFF", "cliente pediu uma pessoa");
        };
        handle(PHONE_C, "wamid-c-persist-1", "Quero uma pessoa");
        assertThat(outboundAccepted).hasSize(1);
        handle(PHONE_C, "wamid-c-persist-1", "Quero uma pessoa");
        handle(PHONE_C, "wamid-c-persist-2", "Ainda está aí?");
        assertThat(outboundAccepted).hasSize(1);
        assertThat(outboundAttempts).hasSize(1);
        assertThat(chatInputs).hasSize(1);
        String contactId = contactId(PHONE_C);
        assertThat(conversations.findByContactId(contactId).orElseThrow().mode())
                .isEqualTo(ReceptionMode.HUMAN);
    }

    private void handle(String phone, String providerMessageId, String text) {
        webhookHandler.handle(new InboundWhatsAppMessage(phone, text, "", "", "text", providerMessageId),
                Instant.now());
    }

    private static String contactId(String phone) {
        return WebhookCanonicalEventMapper.fromWhatsApp(
                new InboundWhatsAppMessage(phone, "oi", "", "", "text", "wamid-map"), Instant.now()).contactId();
    }

    private static String jsonMessage(String message) {
        return jsonMessage(message, "AWAIT_CUSTOMER", null);
    }

    private static String jsonMessage(String message, String nextAction, String handoffReason) {
        try {
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("message", message);
            payload.put("nextAction", nextAction);
            if (handoffReason != null) {
                payload.put("handoffReason", handoffReason);
            }
            return JSON.writeValueAsString(payload);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private Cookie signIn(String email, String password) throws Exception {
        MvcResult result = mvc.perform(post(SESSION)
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
    }

    private static JsonNode body(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private record SentMessage(String phone, String text) { }
}
