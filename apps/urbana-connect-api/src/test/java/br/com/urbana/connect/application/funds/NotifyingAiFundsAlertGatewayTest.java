package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsAlert;
import br.com.urbana.connect.domain.funds.port.out.AiFundsAlertStore;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class NotifyingAiFundsAlertGatewayTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void sendsOneInternalEmailToTheResponsibleAndCeoWithoutCredentialsOrCustomerData() {
        MemoryStore store = new MemoryStore();
        RecordingEmail email = new RecordingEmail();
        NotifyingAiFundsAlertGateway gateway = new NotifyingAiFundsAlertGateway(
                store, email, List.of("responsavel@test.local", "ceo@test.local"));

        AiFundsAlert alert = AiFundsAlert.low(2L, new BigDecimal("0.50"),
                new BigDecimal("42.25"), NOW);

        assertThat(gateway.notifyIfAbsent(alert)).isTrue();
        assertThat(gateway.notifyIfAbsent(alert)).isFalse();

        assertThat(email.sent).singleElement().satisfies(message -> {
            assertThat(message.recipients()).containsExactly("responsavel@test.local", "ceo@test.local");
            assertThat(message.subject()).containsIgnoringCase("saldo").containsIgnoringCase("baixo");
            assertThat(message.body()).contains("0.50", "42.25", "recarga manual");
            assertThat(message.body()).doesNotContain("Bearer", "management-key", "5511999999999",
                    "conversation", "contact");
        });
        assertThat(store.keys).contains(alert.id());
    }

    @Test
    void sendsAnExhaustedNoticeThatRequiresManualRechargeAndNoCustomerMessage() {
        RecordingEmail email = new RecordingEmail();
        NotifyingAiFundsAlertGateway gateway = new NotifyingAiFundsAlertGateway(
                new MemoryStore(), email, List.of("responsavel@test.local", "ceo@test.local"));

        gateway.notifyIfAbsent(AiFundsAlert.exhausted(3L, BigDecimal.ZERO,
                new BigDecimal("17.00"), NOW));

        assertThat(email.sent).singleElement().satisfies(message -> {
            assertThat(message.subject()).containsIgnoringCase("esgotado");
            assertThat(message.body())
                    .containsIgnoringCase("esgotado")
                    .containsIgnoringCase("recarga")
                    .containsIgnoringCase("atendimento humano")
                    .doesNotContain("Bearer", "management-key", "5511999999999");
        });
    }

    @Test
    void anEmailFailureNeverUndoesTheDurableAlertClaimOrThrowsIntoTheCaller() {
        MemoryStore store = new MemoryStore();
        RecordingEmail email = new RecordingEmail();
        email.failure = new IllegalStateException("smtp unavailable");
        NotifyingAiFundsAlertGateway gateway = new NotifyingAiFundsAlertGateway(
                store, email, List.of("responsavel@test.local", "ceo@test.local"));

        assertThat(gateway.notifyIfAbsent(AiFundsAlert.low(4L, new BigDecimal("0.10"),
                new BigDecimal("1.00"), NOW))).isTrue();
        assertThat(store.keys).hasSize(1);
    }

    private static final class MemoryStore implements AiFundsAlertStore {
        private final Set<String> keys = new HashSet<>();

        @Override
        public boolean insertIfAbsent(AiFundsAlert alert) {
            return keys.add(alert.id());
        }
    }

    private static final class RecordingEmail implements AiFundsAlertEmailGateway {
        private final List<AiFundsAlertEmail> sent = new ArrayList<>();
        private RuntimeException failure;

        @Override
        public void send(AiFundsAlertEmail email) {
            if (failure != null) {
                throw failure;
            }
            sent.add(email);
        }
    }
}
