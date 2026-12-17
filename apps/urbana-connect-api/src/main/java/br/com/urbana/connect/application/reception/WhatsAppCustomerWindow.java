package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

public final class WhatsAppCustomerWindow {
    private WhatsAppCustomerWindow() {}

    public static boolean isOpen(List<ReceptionMessage> messages, Instant now) {
        Instant cutoff = now.minus(Duration.ofHours(24));
        return messages.stream().anyMatch(message -> message.direction() == ReceptionMessageDirection.INBOUND
                && message.senderType() == ReceptionMessageSender.CONTACT
                && message.createdAt().isAfter(cutoff) && !message.createdAt().isAfter(now));
    }
}
