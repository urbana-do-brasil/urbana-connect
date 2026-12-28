package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import jakarta.servlet.http.Cookie;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
        OperatorConversationReturnIntegrationTest.TimeConfig.class})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class OperatorConversationReturnIntegrationTest extends OperatorConversationReturnTestSupport {
    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-return-test"));
    }

    @Test
    void confirmedReturnRemovesFromQueuePreservesHistoryAndCallsResumeOnce() throws Exception {
        saveConversation("conv-return", "wa:return", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 3, BASE);
        saveAttendance("conv-return", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-1", "event-1", "conv-return", "wa:return", "INBOUND",
                "CONTACT", "TEXT", "historico-privado-123", BASE.minusSeconds(60));
        saveMessage("message-2", "event-2", "conv-return", "wa:return", "OUTBOUND",
                "HUMAN", "TEXT", "resposta-humana-456", BASE.minusSeconds(30));
        saveSessionLink("wa:return", "session-return", BASE);
        stubWaitDecision("session-return");
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:return", attendant, "return-1", 3))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.contactId").value("wa:return"))
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.version").value(6))
                .andExpect(jsonPath("$.proactiveMessage.status").value("NOT_APPLICABLE"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(false));

        Document conversation = mongoTemplate.findById("conv-return", Document.class,
                "reception_conversations");
        assertThat(conversation).isNotNull();
        assertThat(conversation.getString("mode")).isEqualTo("AI");
        assertThat(conversation.getString("resumeStatus")).isEqualTo("COMPLETED");
        assertThat(conversation.getString("resumeIdempotencyKey")).isEqualTo("return-1");
        assertThat(conversation.getLong("version")).isEqualTo(6L);
        assertThat(mongoTemplate.findById("conv-return", Document.class,
                "reception_human_attendance")).isNull();
        List<Document> messages = mongoTemplate.findAll(Document.class, "reception_messages");
        assertThat(messages).extracting(message -> message.getString("text"))
                .containsExactlyInAnyOrder("historico-privado-123", "resposta-humana-456");
        Document idempotency = mongoTemplate.findById(sha256("return-1"),
                Document.class, "operator_conversation_returns");
        assertThat(idempotency).isNotNull();
        assertThat(idempotency.getString("state")).isEqualTo("COMPLETED");
        assertThat(idempotency.getString("outcome")).isEqualTo("URBA_CONFIRMED");
        assertThat(idempotency.getString("actorId")).isEqualTo(ATTENDANT_A_ID);
        assertThat(idempotency.getString("conversationId")).isEqualTo("conv-return");

        verify(resumeGateway, times(1)).synchronize(eq("session-return"), any());
        verify(resumeGateway, times(1)).decide(eq("session-return"), any());
        verifyNoInteractions(whatsAppMessageGateway);

        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(0))
                .andExpect(jsonPath("$.conversations.length()").value(0));
        mvc.perform(get(CONVERSATIONS + "/wa:return").cookie(attendant))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_HUMAN"));
    }

    @Test
    void repeatedRequestWithSameKeyRecoversResultWithoutCallingResumeAgain() throws Exception {
        saveConversation("conv-repeat", "wa:repeat", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 3, BASE);
        saveAttendance("conv-repeat", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-repeat", "event-repeat", "conv-repeat", "wa:repeat", "INBOUND",
                "CONTACT", "TEXT", "historico-repetido", BASE.minusSeconds(60));
        saveSessionLink("wa:repeat", "session-repeat", BASE);
        stubWaitDecision("session-repeat");
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:repeat", attendant, "repeat-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.version").value(6));
        clock.advance(Duration.ofMinutes(3));
        mvc.perform(returnPost("wa:repeat", attendant, "repeat-key", 3))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.version").value(6));

        verify(resumeGateway, times(1)).synchronize(eq("session-repeat"), any());
        verify(resumeGateway, times(1)).decide(eq("session-repeat"), any());
        verifyNoInteractions(whatsAppMessageGateway);
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages")).hasSize(1);
        assertThat(mongoTemplate.findById("conv-repeat", Document.class,
                "reception_human_attendance")).isNull();
    }

    @Test
    void rejectsDivergentReuseOfTheSameIdempotencyKey() throws Exception {
        saveConversation("conv-a", "wa:a", "HUMAN", "dúvida técnica", "DECOR_INTERIORES", 3, BASE);
        saveAttendance("conv-a", ATTENDANT_A_ID, BASE, BASE);
        saveSessionLink("wa:a", "session-a", BASE);
        saveConversation("conv-b", "wa:b", "HUMAN", "orçamento", "DECOR_PINTURA", 2,
                BASE.plusSeconds(10));
        saveAttendance("conv-b", ATTENDANT_B_ID, BASE.plusSeconds(10), BASE.plusSeconds(10));
        saveSessionLink("wa:b", "session-b", BASE);
        stubWaitDecision("session-a");
        stubWaitDecision("session-b");
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie attendantB = signIn(ATTENDANT_B_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:a", attendantA, "shared-key", 3))
                .andExpect(status().isOk());
        mvc.perform(returnPost("wa:a", attendantA, "shared-key", 4))
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        mvc.perform(returnPost("wa:a", attendantB, "shared-key", 3))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        mvc.perform(returnPost("wa:b", attendantB, "shared-key", 2))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        verify(resumeGateway, times(1)).synchronize(eq("session-a"), any());
        verify(resumeGateway, never()).synchronize(eq("session-b"), any());
        verifyNoInteractions(whatsAppMessageGateway);
        Document conversationB = mongoTemplate.findById("conv-b", Document.class,
                "reception_conversations");
        assertThat(conversationB.getString("mode")).isEqualTo("HUMAN");
        assertThat(conversationB.getLong("version")).isEqualTo(2L);
        assertThat(mongoTemplate.findById("conv-b", Document.class,
                "reception_human_attendance")).isNotNull();
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages")).isEmpty();
    }

    @Test
    void staleExpectedVersionReturnsVersionConflictAndAllowsNewConfirmation() throws Exception {
        saveConversation("conv-stale", "wa:stale", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 4, BASE);
        saveAttendance("conv-stale", ATTENDANT_A_ID, BASE, BASE);
        saveSessionLink("wa:stale", "session-stale", BASE);
        stubWaitDecision("session-stale");
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:stale", attendant, "stale-key", 3))
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"))
                .andExpect(jsonPath("$.message", containsString("atualize")))
                .andExpect(jsonPath("$.currentVersion").value(4))
                .andExpect(jsonPath("$.conversation.version").value(4))
                .andExpect(jsonPath("$.conversation.mode").value("HUMAN"));

        verifyNoInteractions(resumeGateway);
        verifyNoInteractions(whatsAppMessageGateway);
        assertThat(mongoTemplate.findById("conv-stale", Document.class,
                "reception_conversations").getLong("version")).isEqualTo(4L);
        assertThat(mongoTemplate.findById("conv-stale", Document.class,
                "reception_human_attendance")).isNotNull();
        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(0))
                .andExpect(jsonPath("$.conversations[0].contactId").value("wa:stale"))
                .andExpect(jsonPath("$.conversations[0].status").value("ASSUMED"))
                .andExpect(jsonPath("$.conversations[0].version").value(4));

        mvc.perform(returnPost("wa:stale", attendant, "fresh-key", 4))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.version").value(7));
        verify(resumeGateway, times(1)).synchronize(eq("session-stale"), any());
    }

    @Test
    void refusedResumeKeepsHumanOwnershipAndExplainsResult() throws Exception {
        saveConversation("conv-refused", "wa:refused", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 3, BASE);
        saveAttendance("conv-refused", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-refused", "event-refused", "conv-refused", "wa:refused",
                "INBOUND", "CONTACT", "TEXT", "historico-refusado", BASE.minusSeconds(60));
        saveSessionLink("wa:refused", "session-refused", BASE);
        stubDecision("session-refused", HermesResumeGateway.Action.RETURN_TO_HUMAN, "SUPPORT", null);
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:refused", attendant, "refused-key", 3))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ownership").value("HUMAN"))
                .andExpect(jsonPath("$.status").value("RETURNED_TO_HUMAN"))
                .andExpect(jsonPath("$.result").value("resume_refused"))
                .andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.version").value(6))
                .andExpect(jsonPath("$.proactiveMessage.status").value("NOT_APPLICABLE"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(false))
                .andExpect(jsonPath("$.message", containsString("continua")));

        Document conversation = mongoTemplate.findById("conv-refused", Document.class,
                "reception_conversations");
        assertThat(conversation.getString("mode")).isEqualTo("HUMAN");
        assertThat(conversation.getString("resumeStatus")).isEqualTo("RETURNED_TO_HUMAN");
        assertThat(conversation.getLong("version")).isEqualTo(6L);
        Document attendance = mongoTemplate.findById("conv-refused", Document.class,
                "reception_human_attendance");
        assertThat(attendance).isNotNull();
        assertThat(attendance.getString("operatorId")).isEqualTo(ATTENDANT_A_ID);
        assertThat(mongoTemplate.findById("message-refused", Document.class,
                "reception_messages").getString("text")).isEqualTo("historico-refusado");
        verify(resumeGateway, times(1)).synchronize(eq("session-refused"), any());
        verify(resumeGateway, times(1)).decide(eq("session-refused"), any());
        verifyNoInteractions(whatsAppMessageGateway);

        mvc.perform(returnPost("wa:refused", attendant, "refused-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("HUMAN"))
                .andExpect(jsonPath("$.status").value("RETURNED_TO_HUMAN"))
                .andExpect(jsonPath("$.result").value("resume_refused"))
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.version").value(6));
        verify(resumeGateway, times(1)).synchronize(eq("session-refused"), any());
        verify(resumeGateway, times(1)).decide(eq("session-refused"), any());
        mvc.perform(get(CONVERSATIONS).cookie(attendant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(0))
                .andExpect(jsonPath("$.conversations[0].contactId").value("wa:refused"))
                .andExpect(jsonPath("$.conversations[0].status").value("ASSUMED"));
    }

    @Test
    void resumeFailureKeepsHumanOwnershipAndIsNotRetriedAutomatically() throws Exception {
        saveConversation("conv-failed", "wa:failed", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 3, BASE);
        saveAttendance("conv-failed", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-failed", "event-failed", "conv-failed", "wa:failed",
                "INBOUND", "CONTACT", "TEXT", "historico-falho", BASE.minusSeconds(60));
        saveSessionLink("wa:failed", "session-failed", BASE);
        when(resumeGateway.synchronize(eq("session-failed"), any()))
                .thenThrow(new IllegalStateException("resume provider down"));
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:failed", attendant, "failed-key", 3))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ownership").value("HUMAN"))
                .andExpect(jsonPath("$.status").value("FAILED_SAFE"))
                .andExpect(jsonPath("$.result").value("resume_failed"))
                .andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.version").value(5))
                .andExpect(jsonPath("$.proactiveMessage.status").value("NOT_APPLICABLE"))
                .andExpect(jsonPath("$.message", containsString("continua")));

        Document conversation = mongoTemplate.findById("conv-failed", Document.class,
                "reception_conversations");
        assertThat(conversation.getString("mode")).isEqualTo("HUMAN");
        assertThat(conversation.getString("resumeStatus")).isEqualTo("FAILED_SAFE");
        assertThat(conversation.getString("resumeFailureCode")).isEqualTo("RESUME_UNAVAILABLE");
        assertThat(conversation.getLong("version")).isEqualTo(5L);
        assertThat(mongoTemplate.findById("conv-failed", Document.class,
                "reception_human_attendance")).isNotNull();
        verify(resumeGateway, times(1)).synchronize(eq("session-failed"), any());
        verify(resumeGateway, never()).decide(eq("session-failed"), any());
        verifyNoInteractions(whatsAppMessageGateway);

        mvc.perform(returnPost("wa:failed", attendant, "failed-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.status").value("FAILED_SAFE"))
                .andExpect(jsonPath("$.result").value("resume_failed"))
                .andExpect(jsonPath("$.version").value(5));
        verify(resumeGateway, times(1)).synchronize(eq("session-failed"), any());
        verify(resumeGateway, never()).decide(eq("session-failed"), any());
    }

    @Test
    void deliversProactiveMessageOnlyAfterConfirmedResumeAndNeverResendsOnReplay() throws Exception {
        saveConfirmedConversation("conv-proactive", "wa:proactive", 3, BASE);
        saveAttendance("conv-proactive", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-proactive", "event-proactive", "conv-proactive", "wa:proactive",
                "INBOUND", "CONTACT", "TEXT", "mensagem do cliente", BASE.minusSeconds(3600));
        saveAddress("wa:proactive", "5511999990001", BASE);
        saveSessionLink("wa:proactive", "session-proactive", BASE);
        stubDecision("session-proactive", HermesResumeGateway.Action.SEND_MESSAGE, "BRIEFING",
                "Podemos continuar o atendimento por aqui.");
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:proactive", attendant, "proactive-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.proactiveMessage.status").value("SENT"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(true))
                .andExpect(jsonPath("$.duplicate").value(false));

        verify(resumeGateway, times(1)).synchronize(eq("session-proactive"), any());
        verify(resumeGateway, times(1)).decide(eq("session-proactive"), any());
        verify(whatsAppMessageGateway, times(1))
                .sendTextMessage("5511999990001", "Podemos continuar o atendimento por aqui.");
        List<Document> messages = mongoTemplate.findAll(Document.class, "reception_messages");
        assertThat(messages).extracting(message -> message.getString("text"))
                .containsExactlyInAnyOrder("mensagem do cliente",
                        "Podemos continuar o atendimento por aqui.");
        assertThat(mongoTemplate.findById("conv-proactive", Document.class,
                "reception_human_attendance")).isNull();
        assertThat(mongoTemplate.findById("conv-proactive", Document.class,
                "reception_conversations").getString("mode")).isEqualTo("AI");

        mvc.perform(returnPost("wa:proactive", attendant, "proactive-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.proactiveMessage.status").value("SENT"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(true));
        verify(resumeGateway, times(1)).synchronize(eq("session-proactive"), any());
        verify(resumeGateway, times(1)).decide(eq("session-proactive"), any());
        verify(whatsAppMessageGateway, times(1))
                .sendTextMessage("5511999990001", "Podemos continuar o atendimento por aqui.");
    }

    @Test
    void confirmsResumeWhenWindowClosedWithoutClaimingOrFabricatingProactiveDelivery() throws Exception {
        saveConfirmedConversation("conv-closed", "wa:closed", 3, BASE);
        saveAttendance("conv-closed", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-closed", "event-closed", "conv-closed", "wa:closed",
                "INBOUND", "CONTACT", "TEXT", "mensagem antiga", BASE.minus(Duration.ofHours(25)));
        saveAddress("wa:closed", "5511999990002", BASE);
        saveSessionLink("wa:closed", "session-closed", BASE);
        stubDecision("session-closed", HermesResumeGateway.Action.SEND_MESSAGE, "BRIEFING",
                "Mensagem proativa que não deve sair.");
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:closed", attendant, "closed-key", 3))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.proactiveMessage.status").value("SKIPPED_WINDOW_CLOSED"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(false));

        verify(resumeGateway, times(1)).synchronize(eq("session-closed"), any());
        verify(resumeGateway, times(1)).decide(eq("session-closed"), any());
        verifyNoInteractions(whatsAppMessageGateway);
        List<Document> messages = mongoTemplate.findAll(Document.class, "reception_messages");
        assertThat(messages).hasSize(1);
        assertThat(messages.getFirst().getString("text")).isEqualTo("mensagem antiga");
        Document conversation = mongoTemplate.findById("conv-closed", Document.class,
                "reception_conversations");
        assertThat(conversation.getString("mode")).isEqualTo("AI");
        assertThat(conversation.getString("resumeStatus")).isEqualTo("COMPLETED");
        assertThat(mongoTemplate.findById("conv-closed", Document.class,
                "reception_human_attendance")).isNull();

        mvc.perform(returnPost("wa:closed", attendant, "closed-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.proactiveMessage.status").value("SKIPPED_WINDOW_CLOSED"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(false));
        verify(resumeGateway, times(1)).synchronize(eq("session-closed"), any());
        verify(resumeGateway, times(1)).decide(eq("session-closed"), any());
        verifyNoInteractions(whatsAppMessageGateway);
    }

    @Test
    void recordsProactiveProviderFailureWithoutReversingUrbaOwnershipOrRetrying() throws Exception {
        saveConfirmedConversation("conv-provider", "wa:provider", 3, BASE);
        saveAttendance("conv-provider", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-provider", "event-provider", "conv-provider", "wa:provider",
                "INBOUND", "CONTACT", "TEXT", "mensagem do cliente", BASE.minusSeconds(3600));
        saveAddress("wa:provider", "5511999990003", BASE);
        saveSessionLink("wa:provider", "session-provider", BASE);
        stubDecision("session-provider", HermesResumeGateway.Action.SEND_MESSAGE, "BRIEFING",
                "Podemos continuar o atendimento por aqui.");
        doThrow(new IllegalStateException("provider down")).when(whatsAppMessageGateway)
                .sendTextMessage(anyString(), anyString());
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:provider", attendant, "provider-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.proactiveMessage.status").value("DELIVERY_FAILED"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(false));

        Document conversation = mongoTemplate.findById("conv-provider", Document.class,
                "reception_conversations");
        assertThat(conversation.getString("mode")).isEqualTo("AI");
        assertThat(mongoTemplate.findById("conv-provider", Document.class,
                "reception_human_attendance")).isNull();
        verify(whatsAppMessageGateway, times(1))
                .sendTextMessage("5511999990003", "Podemos continuar o atendimento por aqui.");

        mvc.perform(returnPost("wa:provider", attendant, "provider-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.proactiveMessage.status").value("DELIVERY_FAILED"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(false));
        verify(whatsAppMessageGateway, times(1))
                .sendTextMessage("5511999990003", "Podemos continuar o atendimento por aqui.");
        verify(resumeGateway, times(1)).synchronize(eq("session-provider"), any());
        verify(resumeGateway, times(1)).decide(eq("session-provider"), any());
    }

    @Test
    void skipsProactiveDeliveryWhenRecipientIsUnavailableOrContactIsSynthetic() throws Exception {
        saveConfirmedConversation("conv-noaddr", "wa:noaddr", 3, BASE);
        saveAttendance("conv-noaddr", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-noaddr", "event-noaddr", "conv-noaddr", "wa:noaddr",
                "INBOUND", "CONTACT", "TEXT", "mensagem do cliente", BASE.minusSeconds(3600));
        saveSessionLink("wa:noaddr", "session-noaddr", BASE);
        stubDecision("session-noaddr", HermesResumeGateway.Action.SEND_MESSAGE, "BRIEFING",
                "Mensagem sem destinatário.");
        saveConfirmedConversation("conv-synthetic", "poc:synthetic", 3, BASE.plusSeconds(5));
        saveAttendance("conv-synthetic", ATTENDANT_A_ID, BASE.plusSeconds(5), BASE.plusSeconds(5));
        saveSessionLink("poc:synthetic", "session-synthetic", BASE);
        stubDecision("session-synthetic", HermesResumeGateway.Action.SEND_MESSAGE, "BRIEFING",
                "Mensagem simulada.");
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:noaddr", attendant, "noaddr-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.proactiveMessage.status")
                        .value("SKIPPED_RECIPIENT_UNAVAILABLE"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(false));
        mvc.perform(returnPost("poc:synthetic", attendant, "synthetic-key", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.proactiveMessage.status").value("SIMULATED"))
                .andExpect(jsonPath("$.proactiveMessage.delivered").value(false));

        verifyNoInteractions(whatsAppMessageGateway);
        verify(resumeGateway, times(1)).synchronize(eq("session-noaddr"), any());
        verify(resumeGateway, times(1)).synchronize(eq("session-synthetic"), any());
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages"))
                .extracting(message -> message.getString("text"))
                .contains("Mensagem simulada.", "Mensagem sem destinatário.");
    }

    @Test
    void validatesOriginSessionRoleInputAndOwnershipWithoutSideEffects() throws Exception {
        saveConversation("conv-guard", "wa:guard", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE);
        saveAttendance("conv-guard", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-guard", "event-guard", "conv-guard", "wa:guard",
                "INBOUND", "CONTACT", "TEXT", "conteudo-protegido", BASE.minusSeconds(60));
        saveConversation("conv-ai", "wa:ai", "AI", null, null, 1, BASE.plusSeconds(5));
        saveConversation("conv-wait", "wa:wait", "HUMAN", "dúvida técnica",
                "DECOR_PINTURA", 1, BASE.plusSeconds(10));
        saveConversation("conv-legacy", "wa:legacy", "HUMAN", "dúvida técnica",
                "DECOR_REFORMA", 1, BASE.plusSeconds(15));
        saveAttendance("conv-legacy", null, BASE.plusSeconds(15), BASE.plusSeconds(15));
        saveConversation("conv-other", "wa:other", "HUMAN", "dúvida técnica",
                "DECOR_FACHADA", 3, BASE.plusSeconds(20));
        saveAttendance("conv-other", ATTENDANT_B_ID, BASE.plusSeconds(20), BASE.plusSeconds(20));
        insertAccount("viewer-0001", "Pessoa sem perfil", "viewer@example.test", "VIEWER");
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie attendantB = signIn(ATTENDANT_B_EMAIL, ATTENDANT_PASSWORD);
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);
        Cookie viewer = signIn("viewer@example.test", ATTENDANT_PASSWORD);

        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .cookie(attendantA)
                        .header("Idempotency-Key", "guard-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":2}"))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .header(HttpHeaders.ORIGIN, "https://other.example.test")
                        .cookie(attendantA)
                        .header("Idempotency-Key", "guard-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":2}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("Idempotency-Key", "guard-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":2}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token")
                        .header("Idempotency-Key", "guard-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":2}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(viewer)
                        .header("Idempotency-Key", "guard-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":2}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("role_not_allowed"));

        mvc.perform(returnPost("bad!contact", attendantA, "guard-key", 2))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_contact"));
        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("invalid_idempotency_key"));
        mvc.perform(returnPost("wa:guard", attendantA, "   ", 2))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_idempotency_key"));
        mvc.perform(returnPost("wa:guard", attendantA, "k".repeat(129), 2))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_idempotency_key"));
        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendantA)
                        .header("Idempotency-Key", "guard-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendantA)
                        .header("Idempotency-Key", "guard-key"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        for (String invalidBody : List.of("{\"expectedVersion\":2,\"operatorId\":\"x\"}",
                "{\"expectedVersion\":\"2\"}", "{\"expectedVersion\":-1}",
                "{\"expectedVersion\":2.5}", "{}")) {
            mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                            .header(HttpHeaders.ORIGIN, ORIGIN)
                            .cookie(attendantA)
                            .header("Idempotency-Key", "guard-key")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(invalidBody))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("invalid_request"));
        }

        mvc.perform(returnPost("wa:missing", attendantA, "guard-key", 2))
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(returnPost("wa:ai", attendantA, "guard-key", 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_HUMAN"));
        mvc.perform(returnPost("wa:wait", attendantA, "guard-key", 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ASSUMED"));
        mvc.perform(returnPost("wa:legacy", attendantA, "guard-key", 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));
        mvc.perform(returnPost("wa:other", attendantA, "guard-key", 3))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));
        mvc.perform(post(CONVERSATIONS + "/wa:guard/ownership/urba")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .header("X-Operator-Id", ATTENDANT_A_ID)
                        .cookie(attendantB)
                        .header("Idempotency-Key", "forged-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":2}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));
        mvc.perform(returnPost("wa:guard", ceo, "guard-key", 2))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_ASSUMED"));

        verifyNoInteractions(resumeGateway);
        verifyNoInteractions(whatsAppMessageGateway);
        Document guard = mongoTemplate.findById("conv-guard", Document.class,
                "reception_conversations");
        assertThat(guard.getString("mode")).isEqualTo("HUMAN");
        assertThat(guard.getLong("version")).isEqualTo(2L);
        Document attendance = mongoTemplate.findById("conv-guard", Document.class,
                "reception_human_attendance");
        assertThat(attendance.getString("operatorId")).isEqualTo(ATTENDANT_A_ID);
        assertThat(mongoTemplate.findById("message-guard", Document.class,
                "reception_messages").getString("text")).isEqualTo("conteudo-protegido");
        assertThat(mongoTemplate.findAll(Document.class, "operator_conversation_returns")).isEmpty();
    }

    @Test
    void ceoCanReturnAConversationSheOwnsUnderTheSameContract() throws Exception {
        String ceoId = mongoTemplate.findOne(
                Query.query(org.springframework.data.mongodb.core.query.Criteria.where("email")
                        .is(CEO_EMAIL)), Document.class, "operator_accounts").getString("_id");
        saveConversation("conv-ceo", "wa:ceo", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 2, BASE);
        saveAttendance("conv-ceo", ceoId, BASE, BASE);
        saveSessionLink("wa:ceo", "session-ceo", BASE);
        stubWaitDecision("session-ceo");
        Cookie ceo = signIn(CEO_EMAIL, PASSWORD);

        mvc.perform(returnPost("wa:ceo", ceo, "ceo-key", 2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.version").value(5));
        verify(resumeGateway, times(1)).synchronize(eq("session-ceo"), any());
        assertThat(mongoTemplate.findById("conv-ceo", Document.class,
                "reception_human_attendance")).isNull();
    }

    @Test
    void subsequentMessageFollowsUrbaAndNewHandoffCreatesANewWaitWithHistory() throws Exception {
        saveConversation("conv-cycle", "wa:cycle", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 3, BASE);
        saveAttendance("conv-cycle", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-cycle-1", "event-cycle-1", "conv-cycle", "wa:cycle",
                "INBOUND", "CONTACT", "TEXT", "primeira mensagem", BASE.minusSeconds(120));
        saveMessage("message-cycle-2", "event-cycle-2", "conv-cycle", "wa:cycle",
                "OUTBOUND", "HUMAN", "TEXT", "resposta humana", BASE.minusSeconds(60));
        saveSessionLink("wa:cycle", "session-cycle", BASE);
        stubWaitDecision("session-cycle");
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie attendantB = signIn(ATTENDANT_B_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:cycle", attendantA, "cycle-return-1", 3))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.version").value(6));
        mvc.perform(get(CONVERSATIONS).cookie(attendantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversations.length()").value(0));
        mvc.perform(get(CONVERSATIONS + "/wa:cycle").cookie(attendantA))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_HUMAN"));

        saveMessage("message-cycle-3", "event-cycle-3", "conv-cycle", "wa:cycle",
                "INBOUND", "CONTACT", "TEXT", "mensagem posterior", BASE.plusSeconds(120));
        ReceptionConversation ai = conversationGateway.findByContactId("wa:cycle").orElseThrow();
        assertThat(ai.mode()).isEqualTo(ReceptionMode.AI);
        assertThat(ai.version()).isEqualTo(6L);
        ReceptionConversation humanAgain = ai.requestHumanHandoff("novo encaminhamento humano",
                clock.instant());
        conversationGateway.saveExpected(humanAgain, ai.version());

        mvc.perform(get(CONVERSATIONS).cookie(attendantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.conversations[0].contactId").value("wa:cycle"))
                .andExpect(jsonPath("$.conversations[0].status").value("WAITING"))
                .andExpect(jsonPath("$.conversations[0].version").value(7))
                .andExpect(jsonPath("$.conversations[0].responsible").doesNotExist());
        mvc.perform(get(CONVERSATIONS + "/wa:cycle").cookie(attendantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("HUMAN"))
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.version").value(7))
                .andExpect(jsonPath("$.messages.length()").value(3))
                .andExpect(jsonPath("$.messages[0].text").value("primeira mensagem"))
                .andExpect(jsonPath("$.messages[1].text").value("resposta humana"))
                .andExpect(jsonPath("$.messages[2].text").value("mensagem posterior"));

        mvc.perform(post(CONVERSATIONS + "/wa:cycle/assume")
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSUMED"))
                .andExpect(jsonPath("$.duplicate").value(false));
        mvc.perform(returnPost("wa:cycle", attendantB, "cycle-return-2", 7))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"))
                .andExpect(jsonPath("$.result").value("confirmed"))
                .andExpect(jsonPath("$.version").value(10));

        verify(resumeGateway, times(2)).synchronize(eq("session-cycle"), any());
        verify(resumeGateway, times(2)).decide(eq("session-cycle"), any());
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages")).hasSize(3);
        assertThat(mongoTemplate.findById("conv-cycle", Document.class,
                "reception_human_attendance")).isNull();
    }

    @Test
    void concurrentReturnsWithDifferentKeysHaveASingleEffect() throws Exception {
        saveConfirmedConversation("conv-race", "wa:race", 3, BASE);
        saveAttendance("conv-race", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-race", "event-race", "conv-race", "wa:race", "INBOUND",
                "CONTACT", "TEXT", "mensagem do cliente", BASE.minusSeconds(3600));
        saveAddress("wa:race", "5511999990004", BASE);
        saveSessionLink("wa:race", "session-race", BASE);
        stubDecision("session-race", HermesResumeGateway.Action.SEND_MESSAGE, "BRIEFING",
                "Podemos continuar o atendimento por aqui.");
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        List<MvcResult> results = raceReturns("wa:race", attendant,
                List.of("race-key-1", "race-key-2"), 3);
        List<Integer> statuses = results.stream().map(result -> result.getResponse().getStatus()).toList();
        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        MvcResult winner = results.stream()
                .filter(result -> result.getResponse().getStatus() == 200)
                .findFirst().orElseThrow();
        MvcResult loser = results.stream()
                .filter(result -> result.getResponse().getStatus() == 409)
                .findFirst().orElseThrow();
        assertThat(winner.getResponse().getContentAsString())
                .contains("\"ownership\":\"URBA\"")
                .contains("\"result\":\"confirmed\"");
        assertThat(loser.getResponse().getContentAsString())
                .contains("\"code\":\"NOT_HUMAN\"");

        verify(resumeGateway, times(1)).synchronize(eq("session-race"), any());
        verify(resumeGateway, times(1)).decide(eq("session-race"), any());
        verify(whatsAppMessageGateway, times(1))
                .sendTextMessage("5511999990004", "Podemos continuar o atendimento por aqui.");
        Document conversation = mongoTemplate.findById("conv-race", Document.class,
                "reception_conversations");
        assertThat(conversation.getString("mode")).isEqualTo("AI");
        assertThat(conversation.getLong("version")).isEqualTo(6L);
        assertThat(mongoTemplate.findById("conv-race", Document.class,
                "reception_human_attendance")).isNull();
        assertThat(mongoTemplate.findAll(Document.class, "reception_messages"))
                .extracting(message -> message.getString("text"))
                .containsExactlyInAnyOrder("mensagem do cliente",
                        "Podemos continuar o atendimento por aqui.");
    }

    @Test
    void concurrentConversationChangeDuringResumeReturnsVersionConflictWithoutTransfer()
            throws Exception {
        saveConversation("conv-change", "wa:change", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 3, BASE);
        saveAttendance("conv-change", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-change", "event-change", "conv-change", "wa:change",
                "INBOUND", "CONTACT", "TEXT", "historico-alteracao", BASE.minusSeconds(60));
        saveSessionLink("wa:change", "session-change", BASE);
        when(resumeGateway.synchronize(eq("session-change"), any())).thenAnswer(invocation -> {
            ReceptionConversation current = conversationGateway.findByContactId("wa:change")
                    .orElseThrow();
            ReceptionConversation changed = current.selectService("DECOR_FACHADA", clock.instant());
            conversationGateway.saveExpected(changed, current.version());
            HermesResumeGateway.ResumeContext context = invocation.getArgument(1);
            return new HermesResumeGateway.ContextSyncReceipt(context.resumeId(),
                    context.lineageId(), "session-change", context.checksum(), 1, context.watermark());
        });
        when(resumeGateway.decide(eq("session-change"), any())).thenAnswer(invocation -> {
            HermesResumeGateway.ResumeCommand command = invocation.getArgument(1);
            return new HermesResumeGateway.ResumeDecision(command.resumeId(), "session-change",
                    HermesResumeGateway.Action.WAIT, "NONE", null, List.of(), "READY", 0.9);
        });
        Cookie attendant = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);

        mvc.perform(returnPost("wa:change", attendant, "change-key", 3))
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"))
                .andExpect(jsonPath("$.currentVersion").value(5))
                .andExpect(jsonPath("$.conversation.version").value(5))
                .andExpect(jsonPath("$.conversation.mode").value("HUMAN"))
                .andExpect(jsonPath("$.conversation.selectedService").value("DECOR_FACHADA"));

        Document conversation = mongoTemplate.findById("conv-change", Document.class,
                "reception_conversations");
        assertThat(conversation.getString("mode")).isEqualTo("HUMAN");
        assertThat(conversation.getLong("version")).isEqualTo(5L);
        assertThat(mongoTemplate.findById("conv-change", Document.class,
                "reception_human_attendance")).isNotNull();
        verify(resumeGateway, times(1)).synchronize(eq("session-change"), any());
        verify(resumeGateway, never()).decide(eq("session-change"), any());
        verifyNoInteractions(whatsAppMessageGateway);

        mvc.perform(returnPost("wa:change", attendant, "change-key", 3))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"))
                .andExpect(jsonPath("$.currentVersion").value(5));
        verify(resumeGateway, times(1)).synchronize(eq("session-change"), any());
        verify(resumeGateway, never()).decide(eq("session-change"), any());
    }

    @Test
    void auditsReturnTransitionsWithoutCopyingContentOrSecrets(CapturedOutput output)
            throws Exception {
        saveConversation("conv-audit", "wa:audit", "HUMAN", "dúvida técnica",
                "DECOR_INTERIORES", 3, BASE);
        saveAttendance("conv-audit", ATTENDANT_A_ID, BASE, BASE);
        saveMessage("message-audit", "event-audit", "conv-audit", "wa:audit",
                "INBOUND", "CONTACT", "TEXT", "segredo-conteudo-xyz", BASE.minusSeconds(60));
        saveSessionLink("wa:audit", "session-audit", BASE);
        stubWaitDecision("session-audit");
        saveConversation("conv-audit-owner", "wa:audit-owner", "HUMAN", "dúvida técnica",
                "DECOR_PINTURA", 2, BASE.plusSeconds(10));
        saveAttendance("conv-audit-owner", ATTENDANT_A_ID, BASE.plusSeconds(10),
                BASE.plusSeconds(10));
        saveConversation("conv-audit-refused", "wa:audit-refused", "HUMAN", "dúvida técnica",
                "DECOR_REFORMA", 2, BASE.plusSeconds(20));
        saveAttendance("conv-audit-refused", ATTENDANT_A_ID, BASE.plusSeconds(20),
                BASE.plusSeconds(20));
        saveMessage("message-audit-refused", "event-audit-refused", "conv-audit-refused",
                "wa:audit-refused", "INBOUND", "CONTACT", "TEXT", "segredo-refusado-xyz",
                BASE.minusSeconds(60));
        saveSessionLink("wa:audit-refused", "session-audit-refused", BASE);
        stubDecision("session-audit-refused", HermesResumeGateway.Action.RETURN_TO_HUMAN,
                "SUPPORT", null);
        Cookie attendantA = signIn(ATTENDANT_A_EMAIL, ATTENDANT_PASSWORD);
        Cookie attendantB = signIn(ATTENDANT_B_EMAIL, ATTENDANT_PASSWORD);
        String tokenA = attendantA.getValue();

        mvc.perform(returnPost("wa:audit", attendantA, "audit-key-version", 99))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mvc.perform(returnPost("wa:audit", attendantA, "audit-key-secret", 3))
                .andExpect(status().isOk());
        mvc.perform(returnPost("wa:audit", attendantA, "audit-key-secret", 3))
                .andExpect(status().isOk());
        mvc.perform(returnPost("wa:audit", attendantA, "audit-key-secret", 4))
                .andExpect(status().isConflict());
        mvc.perform(returnPost("wa:audit-owner", attendantB, "audit-key-owner", 2))
                .andExpect(status().isConflict());
        mvc.perform(returnPost("wa:audit-refused", attendantA, "audit-key-refused", 2))
                .andExpect(status().isOk());

        String audit = output.getOut().lines()
                .filter(line -> line.contains("event=operator_conversation_return"))
                .reduce("", (left, right) -> left + "\n" + right);
        assertThat(audit)
                .contains("event=operator_conversation_return")
                .contains("at=2026-12-23T12:00:00Z")
                .contains("action=return_to_urba")
                .contains("operatorId=" + ATTENDANT_A_ID)
                .contains("operatorId=" + ATTENDANT_B_ID)
                .contains("conversationRef=conv-audit")
                .contains("conversationRef=conv-audit-refused")
                .contains("transition=HUMAN->URBA")
                .contains("transition=HUMAN->HUMAN")
                .contains("result=confirmed")
                .contains("result=idempotent")
                .contains("result=version_conflict")
                .contains("result=idempotency_conflict")
                .contains("result=not_owner")
                .contains("result=resume_refused")
                .doesNotContain("segredo-conteudo-xyz")
                .doesNotContain("segredo-refusado-xyz")
                .doesNotContain("wa:audit")
                .doesNotContain("wa:audit-owner")
                .doesNotContain("wa:audit-refused")
                .doesNotContain("poc:")
                .doesNotContain("audit-key-secret")
                .doesNotContain("audit-key-version")
                .doesNotContain("audit-key-owner")
                .doesNotContain("audit-key-refused")
                .doesNotContain("forged")
                .doesNotContain(tokenA)
                .doesNotContain(ATTENDANT_A_EMAIL)
                .doesNotContain(ATTENDANT_B_EMAIL)
                .doesNotContain(CEO_EMAIL)
                .doesNotContain(PASSWORD_HASH)
                .doesNotContain(PASSWORD);
    }

    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary MutableClock operatorClock() { return new MutableClock(); }
    }
}
