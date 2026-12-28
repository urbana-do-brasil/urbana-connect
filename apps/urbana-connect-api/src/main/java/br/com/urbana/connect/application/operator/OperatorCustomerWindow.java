package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;

final class OperatorCustomerWindow {
    private static final Duration WINDOW = Duration.ofHours(24);

    private OperatorCustomerWindow() {
    }

    static boolean isOpen(Collection<ReceptionMessage> messages, Instant now) {
        return messages.stream()
                .filter(message -> message.direction() == ReceptionMessageDirection.INBOUND
                        && message.senderType() == ReceptionMessageSender.CONTACT)
                .anyMatch(message -> now.isBefore(message.createdAt().plus(WINDOW)));
    }
}
