package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.conversation.InboundWhatsAppMessage;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.interfaces.rest.WebhookCanonicalEventMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Objects;

/** Hermes-first adapter for the official WhatsApp webhook. */
public final class HermesWebhookMessageHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(HermesWebhookMessageHandler.class);

    private final ReceptionOrchestrator orchestrator;
    private final WhatsAppMessageGateway whatsapp;
    private final ChannelAddressGateway addresses;

    public HermesWebhookMessageHandler(ReceptionOrchestrator orchestrator,
                                       WhatsAppMessageGateway whatsapp) {
        this(orchestrator, whatsapp, null);
    }

    public HermesWebhookMessageHandler(ReceptionOrchestrator orchestrator,
                                       WhatsAppMessageGateway whatsapp,
                                       ChannelAddressGateway addresses) {
        this.orchestrator = Objects.requireNonNull(orchestrator, "orchestrator");
        this.whatsapp = Objects.requireNonNull(whatsapp, "whatsapp");
        this.addresses = addresses;
    }

    public void handle(InboundWhatsAppMessage message, Instant receivedAt) {
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(receivedAt, "receivedAt");

        InboundConversationEvent event = WebhookCanonicalEventMapper.fromWhatsApp(message, receivedAt);
        if (addresses != null) {
            addresses.remember(event.contactId(), message.phoneNumber());
        }
        if (event.type() != ReceptionMessageType.TEXT
                && event.type() != ReceptionMessageType.INTERACTIVE) {
            LOGGER.info("Mensagem WhatsApp ignorada pelo fluxo textual Hermes: type={} providerMessageId={}",
                    event.type(), event.providerMessageId());
            return;
        }

        ReceptionOrchestrator.TurnReceipt receipt = orchestrator.process(event);
        if (receipt.status() != ReceptionOrchestrator.TurnStatus.COMPLETED || receipt.output() == null) {
            LOGGER.info("Resposta WhatsApp não publicada: status={} eventId={} error={}",
                    receipt.status(), receipt.eventId(), receipt.error());
            if (receipt.output() == null) {
                deliverHandoffConfirmation(message, event.contactId());
            }
            return;
        }

        whatsapp.sendTextMessage(message.phoneNumber(), receipt.output().message());
    }

    /**
     * Sends the deterministic handoff confirmation once. The transcript record
     * is written by the backend when the queue accepts the conversation; only
     * a successful channel send marks this separate delivery as complete, so a
     * provider failure can be retried without duplicating the message.
     */
    private void deliverHandoffConfirmation(InboundWhatsAppMessage message, String contactId) {
        java.util.Optional<br.com.urbana.connect.domain.reception.model.HandoffConfirmation> pending =
                orchestrator.pendingHandoffConfirmation(contactId);
        if (pending.isEmpty()) {
            return;
        }
        br.com.urbana.connect.domain.reception.model.HandoffConfirmation confirmation = pending.orElseThrow();
        try {
            whatsapp.sendTextMessage(message.phoneNumber(), confirmation.text());
            orchestrator.markHandoffConfirmationSent(confirmation);
        } catch (RuntimeException failure) {
            orchestrator.markHandoffConfirmationFailed(confirmation, failure);
            throw failure;
        }
    }
}
