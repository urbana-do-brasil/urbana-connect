package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorPanelException;
import br.com.urbana.connect.application.operator.OperatorPanelService;
import br.com.urbana.connect.application.reception.ReceptionOrchestrator;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OperatorPanelControllerTest {
    private static final String TOKEN = "operator-test-token";
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void refusesToStartAnEnabledPanelWithoutAConfiguredToken() {
        OperatorPanelService service = mock(OperatorPanelService.class);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new OperatorPanelController(service, "  "))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("operator.panel.api-token");
    }

    @Test
    void requiresTheBearerTokenBeforeReadingAnyConversation() throws Exception {
        OperatorPanelService service = mock(OperatorPanelService.class);
        MockMvc mvc = mvc(service);

        mvc.perform(get("/api/operator/conversations"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/operator/conversations/poc:ana"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/operator/conversations/poc:ana/assume"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/operator/conversations/poc:ana/messages")
                        .header("Idempotency-Key", "operator-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Oi\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/operator/conversations/poc:ana/ownership/urba")
                        .header("Idempotency-Key", "return-1"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(service);
    }

    @Test
    void listsTheWaitingQueueWithOperationalContextOnly() throws Exception {
        OperatorPanelService service = mock(OperatorPanelService.class);
        when(service.queue()).thenReturn(new OperatorPanelService.QueueSnapshot(List.of(
                new OperatorPanelService.QueueItem("poc:ana", "WAITING", "dúvida técnica",
                        "DECOR_INTERIORES", "ICP", "NOT_STARTED", NOW, null)), 1));
        MockMvc mvc = mvc(service);

        mvc.perform(get("/api/operator/conversations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitingCount").value(1))
                .andExpect(jsonPath("$.conversations[0].contactId").value("poc:ana"))
                .andExpect(jsonPath("$.conversations[0].status").value("WAITING"))
                .andExpect(jsonPath("$.conversations[0].reason").value("dúvida técnica"))
                .andExpect(jsonPath("$.conversations[0].serviceType").value("DECOR_INTERIORES"));
    }

    @Test
    void readsTheCanonicalHistoryOfAHumanConversation() throws Exception {
        OperatorPanelService service = mock(OperatorPanelService.class);
        ReceptionConversation conversation = ReceptionConversation.start("conversation-1", "poc:ana", NOW)
                .requestHumanHandoff("dúvida técnica", NOW);
        when(service.history("poc:ana")).thenReturn(new OperatorPanelService.ConversationHistory(
                "poc:ana", "HUMAN", "WAITING", null, conversation, List.of(
                new ReceptionMessage("message-1", "event-1", "corr-1", conversation.id(), "poc:ana",
                        ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT,
                        ReceptionMessageType.TEXT, "Preciso de ajuda", null, null, NOW))));
        MockMvc mvc = mvc(service);

        mvc.perform(get("/api/operator/conversations/poc:ana")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactId").value("poc:ana"))
                .andExpect(jsonPath("$.ownership").value("HUMAN"))
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.messages[0].text").value("Preciso de ajuda"))
                .andExpect(jsonPath("$.messages[0].senderType").value("CONTACT"));
    }

    @Test
    void assumesAndSendsThroughTheAuthorizedOperatorRoutes() throws Exception {
        OperatorPanelService service = mock(OperatorPanelService.class);
        when(service.assume("wa:abc")).thenReturn(
                new OperatorPanelService.AttendanceReceipt("wa:abc", "ASSUMED", NOW, false));
        when(service.send(eq("wa:abc"), eq("operator-1"), eq("Vou verificar."), any()))
                .thenReturn(new OperatorPanelService.SendReceipt("event-1", "SENT", false, "Mensagem enviada."));
        MockMvc mvc = mvc(service);

        mvc.perform(post("/api/operator/conversations/wa:abc/assume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSUMED"))
                .andExpect(jsonPath("$.duplicate").value(false));

        mvc.perform(post("/api/operator/conversations/wa:abc/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .header("Idempotency-Key", "operator-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Vou verificar.\",\"occurredAt\":\"2026-11-19T12:00:00Z\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));

        verify(service).assume("wa:abc");
        verify(service).send(eq("wa:abc"), eq("operator-1"), eq("Vou verificar."),
                eq(Instant.parse("2026-11-19T12:00:00Z")));
    }

    @Test
    void reportsTheClosedWhatsAppWindowWithoutPretendingTheMessageWasSent() throws Exception {
        OperatorPanelService service = mock(OperatorPanelService.class);
        when(service.send(eq("wa:closed"), eq("operator-closed"), eq("Oi"), any()))
                .thenThrow(new OperatorPanelException(OperatorPanelException.Code.WINDOW_CLOSED,
                        "A janela de atendimento do WhatsApp expirou. Nenhuma mensagem foi enviada."));
        MockMvc mvc = mvc(service);

        mvc.perform(post("/api/operator/conversations/wa:closed/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .header("Idempotency-Key", "operator-closed")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Oi\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WINDOW_CLOSED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("janela")));
    }

    @Test
    void returnsTheConversationToUrbaAndMapsSafeConflicts() throws Exception {
        OperatorPanelService service = mock(OperatorPanelService.class);
        when(service.returnToUrba("wa:abc", "return-1", 4L)).thenReturn(
                new ReceptionOrchestrator.ResumeReceipt("resume-1", ResumeStatus.COMPLETED, "URBA",
                        null, false, null));
        when(service.assume("wa:missing")).thenThrow(new OperatorPanelException(
                OperatorPanelException.Code.NOT_FOUND, "Conversa não encontrada."));
        when(service.assume("wa:ai")).thenThrow(new OperatorPanelException(
                OperatorPanelException.Code.NOT_HUMAN, "A conversa não está em atendimento humano."));
        MockMvc mvc = mvc(service);

        mvc.perform(post("/api/operator/conversations/wa:abc/ownership/urba")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .header("Idempotency-Key", "return-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownership").value("URBA"));

        mvc.perform(post("/api/operator/conversations/wa:missing/assume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/operator/conversations/wa:ai/assume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN))
                .andExpect(status().isConflict());

        verify(service).returnToUrba("wa:abc", "return-1", 4L);
    }

    private static MockMvc mvc(OperatorPanelService service) {
        return MockMvcBuilders.standaloneSetup(new OperatorPanelController(service, TOKEN)).build();
    }
}
