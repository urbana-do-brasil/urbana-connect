package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.HumanHandoffNotification;
import br.com.urbana.connect.domain.reception.port.out.HumanHandoffNotificationGateway;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class NotifyingHumanHandoffGatewayTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void sendsOneInternalEmailPerHandoffWithoutCustomerData() {
        MemoryStore store = new MemoryStore();
        RecordingEmail email = new RecordingEmail();
        NotifyingHumanHandoffGateway gateway = new NotifyingHumanHandoffGateway(store, email,
                "https://painel.test/");

        HumanHandoffNotification notification = HumanHandoffNotification.create(
                "handoff-key-1", "conversation-1", "turn-1", "João quer falar sobre o apartamento dele",
                "DECOR_INTERIORES", "ICP", "NOT_STARTED", List.of("OCCUPATION"), List.of("PRONOUN"), NOW);

        assertThat(gateway.notifyIfAbsent(notification)).isTrue();
        assertThat(gateway.notifyIfAbsent(notification)).isFalse();

        assertThat(email.sent).singleElement().satisfies(message -> {
            assertThat(message.subject()).contains("atendimento humano");
            assertThat(message.body()).contains("DECOR_INTERIORES", "ICP", "NOT_STARTED",
                    "https://painel.test/painel");
            assertThat(message.body()).doesNotContain("João", "apartamento", "conversation-1",
                    "5511999999999", "PRONOUN");
        });
    }

    @Test
    void doesNotSendAgainWhenTheDurableOutboxAlreadyHasTheHandoff() {
        MemoryStore store = new MemoryStore();
        store.inserted = false;
        RecordingEmail email = new RecordingEmail();
        NotifyingHumanHandoffGateway gateway = new NotifyingHumanHandoffGateway(store, email,
                "https://painel.test/");

        gateway.notifyIfAbsent(HumanHandoffNotification.create(
                "handoff-key-2", "conversation-2", "turn-2", "dúvida técnica",
                "DECOR_PINTURA", "ICP", "NOT_STARTED", List.of(), List.of(), NOW));

        assertThat(email.sent).isEmpty();
    }

    @Test
    void anEmailFailureNeverBreaksTheHumanHandoffTransition() {
        MemoryStore store = new MemoryStore();
        RecordingEmail email = new RecordingEmail();
        email.failure = new IllegalStateException("smtp unavailable");
        NotifyingHumanHandoffGateway gateway = new NotifyingHumanHandoffGateway(store, email,
                "https://painel.test/");

        boolean inserted = gateway.notifyIfAbsent(HumanHandoffNotification.create(
                "handoff-key-3", "conversation-3", "turn-3", "dúvida técnica",
                "DECOR_FACHADA", "ICP", "NOT_STARTED", List.of(), List.of(), NOW));

        assertThat(inserted).isTrue();
        assertThat(store.keys).contains("handoff-key-3");
    }

    private static final class MemoryStore implements HumanHandoffNotificationGateway {
        boolean inserted = true;
        final Set<String> keys = new HashSet<>();

        @Override public boolean notifyIfAbsent(HumanHandoffNotification notification) {
            if (!inserted) return false;
            return keys.add(notification.idempotencyKey());
        }
    }

    private static final class RecordingEmail implements OperatorEmailGateway {
        final List<OperatorEmail> sent = new ArrayList<>();
        RuntimeException failure;

        @Override public void send(OperatorEmail email) {
            if (failure != null) throw failure;
            sent.add(email);
        }
    }
}
