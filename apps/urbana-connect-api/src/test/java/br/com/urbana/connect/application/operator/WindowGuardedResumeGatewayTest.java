package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WindowGuardedResumeGatewayTest {
    @Test
    void convertsAProactiveSendToWaitWhenTheWindowIsClosed() {
        HermesResumeGateway delegate = mock(HermesResumeGateway.class);
        HermesResumeGateway.ResumeDecision send = new HermesResumeGateway.ResumeDecision(
                "resume-1", "session-1", HermesResumeGateway.Action.SEND_MESSAGE, "BRIEFING",
                "Próximo passo", List.of("message-1"), "READY", 0.9);
        HermesResumeGateway.ResumeCommand command = command();
        org.mockito.Mockito.when(delegate.decide("session-1", command)).thenReturn(send);
        WindowGuardedResumeGateway guarded = new WindowGuardedResumeGateway(delegate, () -> false);

        HermesResumeGateway.ResumeDecision result = guarded.decide("session-1", command);

        assertThat(result.action()).isEqualTo(HermesResumeGateway.Action.WAIT);
        assertThat(result.message()).isNull();
        assertThat(result.nextStep()).isEqualTo("NONE");
        assertThat(result.evidenceMessageIds()).containsExactly("message-1");
        verify(delegate).decide("session-1", command);
    }

    @Test
    void preservesTheProviderDecisionWhileTheWindowIsOpen() {
        HermesResumeGateway delegate = mock(HermesResumeGateway.class);
        HermesResumeGateway.ResumeDecision send = new HermesResumeGateway.ResumeDecision(
                "resume-1", "session-1", HermesResumeGateway.Action.SEND_MESSAGE, "BRIEFING",
                "Próximo passo", List.of("message-1"), "READY", 0.9);
        HermesResumeGateway.ResumeCommand command = command();
        org.mockito.Mockito.when(delegate.decide("session-1", command)).thenReturn(send);
        WindowGuardedResumeGateway guarded = new WindowGuardedResumeGateway(delegate, () -> true);

        assertThat(guarded.decide("session-1", command)).isSameAs(send);
    }

    private static HermesResumeGateway.ResumeCommand command() {
        return new HermesResumeGateway.ResumeCommand(1, "resume-1", "lineage-1", "key-1",
                new HermesResumeGateway.ContextSyncReceipt("resume-1", "lineage-1", "session-1",
                        "sha256:checksum", 1, 1), Map.of());
    }
}
