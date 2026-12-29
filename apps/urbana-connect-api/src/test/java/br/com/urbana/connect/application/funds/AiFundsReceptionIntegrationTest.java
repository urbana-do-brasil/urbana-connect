package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.application.conversation.InboundWhatsAppMessage;
import br.com.urbana.connect.application.operator.OperatorEmail;
import br.com.urbana.connect.application.operator.OperatorEmailGateway;
import br.com.urbana.connect.application.operator.OperatorPanelService;
import br.com.urbana.connect.application.reception.HermesWebhookMessageHandler;
import br.com.urbana.connect.application.reception.ReceptionOrchestrator;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.funds.model.AiFundsBalance;
import br.com.urbana.connect.domain.funds.port.out.AiFundsBalanceGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.interfaces.rest.WebhookCanonicalEventMapper;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T11 reception seam: exhausted funds persist inbound messages, stop paid
 * inference, queue affected conversations through the existing human handoff
 * seam, and never publish a customer-facing message. Mongo is isolated and
 * Hermes/OpenRouter/WhatsApp are controlled fakes.
 */
@SpringBootTest(properties = {
        "hermes.poc.enabled=true",
        "hermes.poc.batch-flush-interval=24h",
        "hermes.poc.worker-parallelism=1",
        "operator.panel.enabled=true",
        "operator.panel.api-token=test-operator-token",
        "operator.panel.notifications.enabled=false",
        "urbana.ai-funds.enabled=true",
        "urbana.ai-funds.scheduler-enabled=false",
        "urbana.ai-funds.management-api-key=test-management-key",
        "urbana.ai-funds.base-url=https://openrouter.invalid/api/v1",
        "urbana.ai-funds.alert-recipients=responsavel@test.local,ceo@test.local"
})
@Testcontainers
class AiFundsReceptionIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("ai-funds-reception"));
    }

    @Autowired
    private HermesWebhookMessageHandler webhookHandler;

    @Autowired
    private ReceptionOrchestrator orchestrator;

    @Autowired
    private AiFundsMonitorService monitor;

    @Autowired
    private OperatorPanelService operatorPanel;

    @Autowired
    private ReceptionConversationGateway conversations;

    @Autowired
    private ReceptionTranscriptGateway transcript;

    @Autowired
    private RecordingOperatorEmailGateway operatorEmails;

    @Autowired
    private MutableClock clock;

    @Autowired
    private MongoTemplate mongoTemplate;

    @MockitoBean
    private AiFundsBalanceGateway provider;

    @MockitoBean
    private HermesSessionsGateway hermesSessions;

    @MockitoBean
    private HermesResumeGateway resumeGateway;

    @MockitoBean
    private WhatsAppMessageGateway whatsapp;

    @BeforeEach
    void resetState() {
        for (String collection : List.of("ai_funds_state", "ai_funds_alerts", "reception_conversations",
                "reception_messages", "reception_turns", "reception_messages", "customer_facts",
                "agent_session_links", "active_turn_leases", "reception_handoff_notifications",
                "reception_handoff_confirmations", "human_attendance", "reception_channel_addresses",
                "domain_tool_invocations")) {
            mongoTemplate.remove(new Query(), collection);
        }
        operatorEmails.clear();
        clock.set(NOW);
        reset(provider, hermesSessions, resumeGateway, whatsapp);
        when(hermesSessions.createSession(anyString())).thenAnswer(invocation -> {
            String contactId = invocation.getArgument(0);
            return "session-" + Integer.toUnsignedString(contactId.hashCode());
        });
        when(hermesSessions.chat(anyString(), any())).thenAnswer(invocation -> {
            String sessionId = invocation.getArgument(0);
            return new HermesSessionsGateway.HermesChatResult(sessionId, sessionId,
                    "{\"message\":\"Olá! Sou a Urba, assistente virtual da Urbana do Brasil. Como posso ajudar?\"}",
                    br.com.urbana.connect.domain.reception.model.AgentUsage.empty(), Map.of());
        });
        when(hermesSessions.history(anyString())).thenReturn(List.of());
        when(resumeGateway.synchronize(anyString(), any())).thenAnswer(invocation -> {
            HermesResumeGateway.ResumeContext context = invocation.getArgument(1);
            return new HermesResumeGateway.ContextSyncReceipt(context.resumeId(), context.lineageId(),
                    invocation.getArgument(0), context.checksum(), context.watermark(), context.watermark());
        });
        when(resumeGateway.decide(anyString(), any())).thenAnswer(invocation -> {
            HermesResumeGateway.ResumeCommand command = invocation.getArgument(1);
            return new HermesResumeGateway.ResumeDecision(command.resumeId(), invocation.getArgument(0),
                    HermesResumeGateway.Action.WAIT, "NONE", null, List.of(), "WAIT", 1.0);
        });
    }

    @Test
    void exhaustionPersistsInboundAndQueuesHumanWithoutPaidCallOrCustomerMessage() {
        primeExhaustion();
        InboundWhatsAppMessage message = message("5511999999999", "wamid-1", "Oi, quero um orçamento");
        String contactId = WebhookCanonicalEventMapper.fromWhatsApp(message, NOW).contactId();

        webhookHandler.handle(message, NOW);

        ReceptionConversation conversation = conversations.findByContactId(contactId).orElseThrow();
        assertThat(conversation.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(conversation.handoffReason()).isEqualTo(AiFundsHandoff.REASON);
        assertThat(messages(conversation)).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND);
        verify(hermesSessions, never()).createSession(anyString());
        verify(hermesSessions, never()).chat(anyString(), any());
        verify(whatsapp, never()).sendTextMessage(anyString(), anyString());
        assertThat(operatorEmails.sent()).singleElement().satisfies(email -> {
            assertThat(email.subject()).containsIgnoringCase("atendimento humano");
            assertThat(email.body()).doesNotContain(contactId, "5511999999999", "orçamento");
        });
        assertThat(operatorPanel.queue().waitingCount()).isEqualTo(1);
        assertThat(operatorPanel.queue().conversations()).anySatisfy(item -> {
            assertThat(item.contactId()).isEqualTo(contactId);
            assertThat(item.status()).isEqualTo("WAITING");
            assertThat(item.reason()).isEqualTo(AiFundsHandoff.REASON);
        });
    }

    @Test
    void anotherInboundWhileExhaustedStaysSilentAndDoesNotRepeatTheHandoffNotice() {
        primeExhaustion();
        InboundWhatsAppMessage first = message("5511999999999", "wamid-silent-1", "Primeira mensagem");
        String contactId = WebhookCanonicalEventMapper.fromWhatsApp(first, NOW).contactId();
        webhookHandler.handle(first, NOW);
        int notices = operatorEmails.sent().size();

        webhookHandler.handle(message("5511999999999", "wamid-silent-2", "Segunda mensagem"), NOW.plusSeconds(30));

        ReceptionConversation conversation = conversations.findByContactId(contactId).orElseThrow();
        assertThat(messages(conversation)).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND, ReceptionMessageDirection.INBOUND);
        assertThat(operatorEmails.sent()).hasSize(notices);
        verify(hermesSessions, never()).chat(anyString(), any());
        verify(whatsapp, never()).sendTextMessage(anyString(), anyString());
    }

    @Test
    void statusQueryAndDuplicateWhileQueuedForMissingBalanceStaySilentAndCreateNoConfirmation() {
        primeExhaustion();
        InboundWhatsAppMessage first = message("5511999999999", "wamid-funds-1", "Oi");
        String contactId = WebhookCanonicalEventMapper.fromWhatsApp(first, NOW).contactId();
        webhookHandler.handle(first, NOW);
        int notices = operatorEmails.sent().size();

        InboundWhatsAppMessage status = message("5511999999999", "wamid-funds-status-1",
                "status do atendimento");
        webhookHandler.handle(status, NOW.plusSeconds(10));
        webhookHandler.handle(status, NOW.plusSeconds(10));
        webhookHandler.handle(message("5511999999999", "wamid-funds-status-2",
                "Qual o status do atendimento?"), NOW.plusSeconds(20));

        ReceptionConversation conversation = conversations.findByContactId(contactId).orElseThrow();
        assertThat(conversation.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(conversation.handoffReason()).isEqualTo(AiFundsHandoff.REASON);
        assertThat(messages(conversation)).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND, ReceptionMessageDirection.INBOUND,
                        ReceptionMessageDirection.INBOUND);
        assertThat(operatorEmails.sent()).hasSize(notices);
        verify(hermesSessions, never()).createSession(anyString());
        verify(hermesSessions, never()).chat(anyString(), any());
        verify(whatsapp, never()).sendTextMessage(anyString(), anyString());
        assertThat(mongoTemplate.findAll(Document.class, "reception_handoff_confirmations")).isEmpty();
    }

    @Test
    void explicitReturnToUrbaIsBlockedWhileFundsRemainExhausted() {
        primeExhaustion();
        InboundWhatsAppMessage message = message("5511999999999", "wamid-return-1", "Oi");
        String contactId = WebhookCanonicalEventMapper.fromWhatsApp(message, NOW).contactId();
        webhookHandler.handle(message, NOW);
        reset(resumeGateway);

        ReceptionOrchestrator.ResumeReceipt receipt = orchestrator.returnToUrba(
                contactId, "return-while-exhausted", -1, resumeGateway);

        assertThat(receipt.ownership()).isEqualTo("HUMAN");
        assertThat(receipt.status()).isEqualTo(ResumeStatus.FAILED_SAFE);
        assertThat(receipt.message()).isNull();
        verify(resumeGateway, never()).synchronize(anyString(), any());
        verify(resumeGateway, never()).decide(anyString(), any());
        ReceptionConversation conversation = conversations.findByContactId(contactId).orElseThrow();
        assertThat(conversation.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(conversation.resumeFailureCode()).isEqualTo("AI_FUNDS_EXHAUSTED");
        assertThat(messages(conversation)).extracting(ReceptionMessage::direction)
                .containsExactly(ReceptionMessageDirection.INBOUND);
        verify(whatsapp, never()).sendTextMessage(anyString(), anyString());
    }

    @Test
    void rechargeAllowsNewWorkButKeepsQueuedConversationsWaitingForExplicitReturn() {
        primeExhaustion();
        InboundWhatsAppMessage queuedMessage = message("5511999999999", "wamid-recharge-1", "Oi");
        String queuedContact = WebhookCanonicalEventMapper.fromWhatsApp(queuedMessage, NOW).contactId();
        webhookHandler.handle(queuedMessage, NOW);
        assertThat(conversations.findByContactId(queuedContact).orElseThrow().mode())
                .isEqualTo(ReceptionMode.HUMAN);

        when(provider.fetch()).thenReturn(new AiFundsBalance(
                new BigDecimal("110.00"), new BigDecimal("100.00"), clock.instant()));
        monitor.pollOnce();
        assertThat(monitor.status().orElseThrow().exhausted()).isFalse();

        webhookHandler.handle(message("5511888888888", "wamid-recharge-new", "Olá, quero um orçamento"),
                NOW.plusSeconds(60));
        verify(hermesSessions, times(1)).chat(anyString(), any());
        verify(whatsapp, times(1)).sendTextMessage(anyString(), anyString());

        webhookHandler.handle(message("5511999999999", "wamid-recharge-2", "Ainda estou aqui"),
                NOW.plusSeconds(90));
        verify(hermesSessions, times(1)).chat(anyString(), any());
        verify(whatsapp, times(1)).sendTextMessage(anyString(), anyString());

        ReceptionOrchestrator.ResumeReceipt returned = orchestrator.returnToUrba(
                queuedContact, "explicit-return", -1, resumeGateway);
        assertThat(returned.ownership()).isEqualTo("URBA");
        assertThat(returned.message()).isNull();

        webhookHandler.handle(message("5511999999999", "wamid-recharge-3", "Voltei"),
                NOW.plusSeconds(120));
        verify(hermesSessions, times(2)).chat(anyString(), any());
        verify(whatsapp, times(2)).sendTextMessage(anyString(), anyString());
    }

    @Test
    void anExistingHumanConversationIsNotRequeuedOrRewrittenByFundsExhaustion() {
        InboundWhatsAppMessage message = message("5511777777777", "wamid-existing-human", "Oi");
        String contactId = WebhookCanonicalEventMapper.fromWhatsApp(message, NOW).contactId();
        conversations.save(ReceptionConversation.start(contactId, NOW));
        ReceptionConversation existing = conversations.save(conversations.findByContactId(contactId)
                .orElseThrow()
                .requestHumanHandoff("cliente pediu uma pessoa", NOW));
        primeExhaustion();

        webhookHandler.handle(message, NOW.plusSeconds(10));

        ReceptionConversation after = conversations.findByContactId(contactId).orElseThrow();
        assertThat(after.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(after.handoffReason()).isEqualTo("cliente pediu uma pessoa");
        assertThat(after.id()).isEqualTo(existing.id());
        verify(hermesSessions, never()).chat(anyString(), any());
        verify(whatsapp, never()).sendTextMessage(anyString(), anyString());
    }

    private void primeExhaustion() {
        when(provider.fetch()).thenReturn(new AiFundsBalance(
                new BigDecimal("100.00"), new BigDecimal("100.00"), clock.instant()));
        monitor.pollOnce();
        assertThat(monitor.status().orElseThrow().exhausted()).isTrue();
    }

    private List<ReceptionMessage> messages(ReceptionConversation conversation) {
        return transcript.findByConversationId(conversation.id());
    }

    private static InboundWhatsAppMessage message(String phone, String providerMessageId, String text) {
        return new InboundWhatsAppMessage(phone, text, "", "", "text", providerMessageId);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestWiring {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(NOW, ZoneOffset.UTC);
        }

        @Bean
        RecordingOperatorEmailGateway recordingOperatorEmailGateway() {
            return new RecordingOperatorEmailGateway();
        }

        @Bean
        @Primary
        RecordingAiFundsAlertEmailGateway recordingAiFundsAlertEmailGateway() {
            return new RecordingAiFundsAlertEmailGateway();
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    static final class RecordingOperatorEmailGateway implements OperatorEmailGateway {
        private final List<OperatorEmail> sent = new ArrayList<>();

        @Override
        public void send(OperatorEmail email) {
            sent.add(email);
        }

        List<OperatorEmail> sent() {
            return sent;
        }

        void clear() {
            sent.clear();
        }
    }

    static final class RecordingAiFundsAlertEmailGateway implements AiFundsAlertEmailGateway {
        private final List<AiFundsAlertEmail> sent = new ArrayList<>();

        @Override
        public void send(AiFundsAlertEmail email) {
            sent.add(email);
        }
    }
}
