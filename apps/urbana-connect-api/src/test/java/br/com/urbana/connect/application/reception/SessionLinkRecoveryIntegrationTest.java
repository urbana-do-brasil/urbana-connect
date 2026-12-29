package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.funds.port.out.AiFundsBalanceGateway;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.AgentSessionLink;
import br.com.urbana.connect.domain.reception.model.AgentUsage;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.SessionLinkStatus;
import br.com.urbana.connect.domain.reception.port.out.AgentSessionLinkGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway;
import br.com.urbana.connect.infrastructure.persistence.mongodb.reception.AgentSessionLinkDocument;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
class SessionLinkRecoveryIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri",
                () -> mongoDBContainer.getReplicaSetUrl("session-link-recovery"));
    }

    @Autowired
    private AgentSessionLinkGateway links;

    @Autowired
    private ReceptionOrchestrator orchestrator;

    @Autowired
    private ReceptionConversationGateway conversations;

    @Autowired
    private ReceptionTranscriptGateway transcript;

    @Autowired
    private MongoTemplate mongoTemplate;

    @MockitoBean
    private HermesSessionsGateway hermesSessions;

    @MockitoBean
    private HermesResumeGateway resumeGateway;

    @MockitoBean
    private WhatsAppMessageGateway whatsapp;

    @MockitoBean
    private AiFundsBalanceGateway provider;

    @Test
    void newContactCreatesItsOwnLinkAndRepeatedEventDoesNotCallHermesTwice() {
        reset(hermesSessions);
        when(hermesSessions.createSession("poc:novo-115")).thenReturn("session-new-115");
        when(hermesSessions.chat(eq("session-new-115"), any())).thenReturn(chat("session-new-115",
                "{\"message\":\"primeira resposta\",\"nextAction\":\"AWAIT_CUSTOMER\"}"));
        when(hermesSessions.history(anyString())).thenReturn(List.of());

        InboundConversationEvent event = new InboundConversationEvent("event-new-115", "poc:novo-115",
                ReceptionMessageType.TEXT, "Quero pintar a sala", NOW);

        ReceptionOrchestrator.TurnReceipt first = orchestrator.process(event);
        ReceptionOrchestrator.TurnReceipt repeated = orchestrator.process(event);

        assertThat(first.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(repeated.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        verify(hermesSessions, times(1)).createSession("poc:novo-115");
        verify(hermesSessions, times(1)).chat(eq("session-new-115"), any());
        AgentSessionLinkDocument link = mongoTemplate.findById("poc:novo-115", AgentSessionLinkDocument.class);
        assertThat(link).isNotNull();
        assertThat(link.getHermesSessionId()).isEqualTo("session-new-115");
        assertThat(link.getStatus()).isEqualTo(SessionLinkStatus.ACTIVE);
        assertThat(transcript.findByConversationId(
                conversations.findByContactId("poc:novo-115").orElseThrow().id()))
                .filteredOn(message -> message.direction() == ReceptionMessageDirection.OUTBOUND)
                .singleElement().satisfies(message -> assertThat(message.text()).contains("primeira resposta"));
    }

    @Test
    void lostLinkIsReplacedWhileOldSessionHistoryAndOtherContactsRemainIntact() {
        reset(hermesSessions);
        links.createIfAbsent(AgentSessionLink.active("poc:alheio-115", "session-other-115", NOW));
        AgentSessionLinkDocument otherBefore = mongoTemplate.findById(
                "poc:alheio-115", AgentSessionLinkDocument.class);
        links.createIfAbsent(AgentSessionLink.active("poc:perdido-115", "session-lost-115", NOW));
        when(hermesSessions.chat(eq("session-lost-115"), any()))
                .thenThrow(HttpHermesSessionsGateway.HermesSessionsException.fromStatus(404, "session missing"));
        when(hermesSessions.createSession("poc:perdido-115")).thenReturn("session-replacement-115");
        when(hermesSessions.chat(eq("session-replacement-115"), any())).thenReturn(chat("session-replacement-115",
                "{\"message\":\"retomada\",\"nextAction\":\"AWAIT_CUSTOMER\"}"));
        when(hermesSessions.history(anyString())).thenReturn(List.of());

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "event-lost-115", "poc:perdido-115", ReceptionMessageType.TEXT, "Oi novamente", NOW));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        AgentSessionLinkDocument replaced = mongoTemplate.findById(
                "poc:perdido-115", AgentSessionLinkDocument.class);
        assertThat(replaced.getHermesSessionId()).isEqualTo("session-replacement-115");
        assertThat(replaced.getStatus()).isEqualTo(SessionLinkStatus.ACTIVE);
        assertThat(replaced.getLineage()).singleElement().satisfies(lineage -> {
            assertThat(lineage.getHermesSessionId()).isEqualTo("session-lost-115");
            assertThat(lineage.getStatus()).isEqualTo(SessionLinkStatus.LOST);
            assertThat(lineage.getReplacedBySessionId()).isEqualTo("session-replacement-115");
        });
        assertThat(links.findBySessionId("session-lost-115")).isPresent()
                .get().extracting(AgentSessionLink::status).isEqualTo(SessionLinkStatus.LOST);
        AgentSessionLinkDocument otherAfter = mongoTemplate.findById(
                "poc:alheio-115", AgentSessionLinkDocument.class);
        assertThat(otherAfter.getHermesSessionId()).isEqualTo(otherBefore.getHermesSessionId());
        assertThat(otherAfter.getStatus()).isEqualTo(otherBefore.getStatus());
        assertThat(otherAfter.getLineage()).isEqualTo(otherBefore.getLineage());
        assertThat(otherAfter.getVersion()).isEqualTo(otherBefore.getVersion());
    }

    @Test
    void concurrentFirstContactStoresOneWinningLink() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<AgentSessionLink> a = pool.submit(() -> createAfter(start, "session-race-a-115"));
            Future<AgentSessionLink> b = pool.submit(() -> createAfter(start, "session-race-b-115"));
            start.countDown();
            AgentSessionLink first = a.get(5, TimeUnit.SECONDS);
            AgentSessionLink second = b.get(5, TimeUnit.SECONDS);
            assertThat(first.hermesSessionId()).isEqualTo(second.hermesSessionId());
        }
        AgentSessionLinkDocument stored = mongoTemplate.findById(
                "poc:corrida-115", AgentSessionLinkDocument.class);
        assertThat(stored).isNotNull();
        assertThat(stored.getHermesSessionId()).isIn("session-race-a-115", "session-race-b-115");
        assertThat(mongoTemplate.findAll(AgentSessionLinkDocument.class))
                .filteredOn(document -> "poc:corrida-115".equals(document.getContactId())).hasSize(1);
    }

    @Test
    void humanOwnedConversationRemainsSilentAndDoesNotCreateASession() {
        reset(hermesSessions);
        ReceptionConversation started = conversations.save(ReceptionConversation.start("poc:humano-115", NOW));
        conversations.save(started.requestHumanHandoff("arquiteta assumiu", NOW.plusSeconds(1)));

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(new InboundConversationEvent(
                "event-human-115", "poc:humano-115", ReceptionMessageType.TEXT, "Ainda estou aqui", NOW.plusSeconds(2)));

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.BLOCKED_BY_HUMAN);
        assertThat(receipt.output()).isNull();
        verify(hermesSessions, never()).createSession(anyString());
        verify(hermesSessions, never()).chat(anyString(), any());
        assertThat(conversations.findByContactId("poc:humano-115").orElseThrow().mode())
                .isEqualTo(ReceptionMode.HUMAN);
        assertThat(mongoTemplate.findById("poc:humano-115", AgentSessionLinkDocument.class)).isNull();
    }

    private AgentSessionLink createAfter(CountDownLatch start, String sessionId) throws Exception {
        start.await(2, TimeUnit.SECONDS);
        return links.createIfAbsent(AgentSessionLink.active("poc:corrida-115", sessionId, NOW));
    }

    private static HermesSessionsGateway.HermesChatResult chat(String sessionId, String content) {
        return new HermesSessionsGateway.HermesChatResult(sessionId, sessionId, content,
                AgentUsage.empty(), Map.of());
    }
}
