package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.conversation.InboundWhatsAppMessage;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.interfaces.rest.WebhookCanonicalEventMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** Hermes-first adapter for the official WhatsApp webhook. */
public final class HermesWebhookMessageHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(HermesWebhookMessageHandler.class);
    private static final int PERSISTENCE_ATTEMPTS = 2;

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
                && event.type() != ReceptionMessageType.INTERACTIVE
                && !event.isPaymentProof()) {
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
     * Claims the deterministic handoff confirmation before touching the
     * channel, so concurrent webhooks can never send it twice. A channel
     * failure releases the claim for retry; a persistence failure after a
     * successful channel send keeps the claim held and retries only the write
     * that records success.
     */
    private void deliverHandoffConfirmation(InboundWhatsAppMessage message, String contactId) {
        Optional<HandoffConfirmation> pending = orchestrator.claimHandoffConfirmation(contactId);
        if (pending.isEmpty()) {
            return;
        }
        HandoffConfirmation confirmation = pending.orElseThrow();
        try {
            whatsapp.sendTextMessage(message.phoneNumber(), confirmation.text());
        } catch (RuntimeException channelFailure) {
            try {
                orchestrator.markHandoffConfirmationFailed(confirmation, channelFailure);
            } catch (RuntimeException persistenceFailure) {
                channelFailure.addSuppressed(persistenceFailure);
            }
            throw channelFailure;
        }
        persistSent(confirmation);
    }

    private void persistSent(HandoffConfirmation confirmation) {
        RuntimeException lastFailure = null;
        for (int attempt = 1; attempt <= PERSISTENCE_ATTEMPTS; attempt++) {
            try {
                orchestrator.markHandoffConfirmationSent(confirmation);
                return;
            } catch (RuntimeException failure) {
                lastFailure = failure;
            }
        }
        throw lastFailure == null
                ? new IllegalStateException("handoff confirmation persistence failed")
                : lastFailure;
    }
}
