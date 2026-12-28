package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OperatorCustomerWindowTest {
    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");

    @Test
    void staysClosedWithoutInboundCustomerMessage() {
        assertThat(OperatorCustomerWindow.isOpen(List.of(), NOW)).isFalse();
        assertThat(OperatorCustomerWindow.isOpen(List.of(
                message("outbound", ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN, NOW)),
                NOW)).isFalse();
        assertThat(OperatorCustomerWindow.isOpen(List.of(
                message("system", ReceptionMessageDirection.INBOUND, ReceptionMessageSender.SYSTEM, NOW)),
                NOW)).isFalse();
    }

    @Test
    void opensForTwentyFourHoursAfterTheLatestCustomerMessage() {
        ReceptionMessage recent = message("recent", ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, NOW.minus(Duration.ofHours(23)));
        ReceptionMessage old = message("old", ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, NOW.minus(Duration.ofHours(30)));

        assertThat(OperatorCustomerWindow.isOpen(List.of(old, recent), NOW)).isTrue();
        assertThat(OperatorCustomerWindow.isOpen(List.of(old), NOW)).isFalse();
        assertThat(OperatorCustomerWindow.isOpen(List.of(message("edge", ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, NOW.minus(Duration.ofHours(24)))), NOW)).isFalse();
    }

    private static ReceptionMessage message(String id, ReceptionMessageDirection direction,
                                            ReceptionMessageSender sender, Instant at) {
        return new ReceptionMessage(id, "event-" + id, "correlation-" + id, "conversation-1",
                "contact-1", direction, sender, ReceptionMessageType.TEXT, "Oi", null, null, at);
    }
}
