package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.reception.model.ReceptionEventIds;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

public record FiscalReleaseNotice(ChannelAddressGateway addresses, ReceptionTranscriptGateway transcript,
                                  WhatsAppMessageGateway whatsapp, Clock clock) {
    static final String TEXT = "Seu cadastro fiscal foi liberado pelo financeiro. "
            + "Para continuar o mesmo pedido, reenvie os dados no link que recebeu. "
            + "Se ele expirou, peça outro por aqui. Nenhuma cobrança foi feita nesta revisão.";

    public enum Status { SENT, SIMULATED, WINDOW_CLOSED, NO_ADDRESS, DELIVERY_UNCERTAIN }

    public Status send(FiscalProfile profile) {
        try {
            return deliver(profile);
        } catch (RuntimeException failure) {
            // A provider may already have accepted the message. Never replay the release.
            return Status.DELIVERY_UNCERTAIN;
        }
    }

    private Status deliver(FiscalProfile profile) {
        var now = clock.instant();
        boolean simulated = profile.contactId().startsWith("poc:");
        if (!simulated) {
            var cutoff = now.minus(Duration.ofHours(24));
            boolean open = transcript.findByConversationId(profile.conversationId()).stream()
                    .anyMatch(message -> message.direction() == ReceptionMessageDirection.INBOUND
                            && message.senderType() == ReceptionMessageSender.CONTACT
                            && message.createdAt().isAfter(cutoff) && !message.createdAt().isAfter(now));
            if (!open) {
                return Status.WINDOW_CLOSED;
            }
            var address = addresses.findAddress(profile.contactId())
                    .filter(value -> !value.isBlank() && !value.startsWith("poc:"));
            if (address.isEmpty()) {
                return Status.NO_ADDRESS;
            }
            whatsapp.sendTextMessage(address.get(), TEXT);
        }
        String source = "fiscal-release:" + profile.id();
        transcript.appendIfAbsent(new ReceptionMessage(UUID.randomUUID().toString(),
                ReceptionEventIds.outbound(source, profile.conversationId()), source,
                profile.conversationId(), profile.contactId(), ReceptionMessageDirection.OUTBOUND,
                ReceptionMessageSender.URBA, ReceptionMessageType.TEXT, TEXT, null, null, now));
        return simulated ? Status.SIMULATED : Status.SENT;
    }
}
