package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Sends credentials without putting them in the tool result or canonical transcript. */
public final class PrivateLinkDelivery {
    private final ChannelAddressGateway addresses;
    private final ReceptionTranscriptGateway transcript;
    private final WhatsAppMessageGateway whatsapp;
    private final Clock clock;
    private final ConcurrentMap<LocalRecipient, LocalDelivery> simulator = new ConcurrentHashMap<>();

    public PrivateLinkDelivery(ChannelAddressGateway addresses, ReceptionTranscriptGateway transcript,
                               WhatsAppMessageGateway whatsapp, Clock clock) {
        this.addresses = addresses;
        this.transcript = transcript;
        this.whatsapp = whatsapp;
        this.clock = clock;
    }

    public void send(ReceptionConversation conversation, Kind kind, String url, String code, Instant expiresAt) {
        Instant now = clock.instant();
        String linkMessage = kind.label + ": " + url;
        String codeMessage = "Código de confirmação (" + kind.label + "): " + code;
        if (conversation.contactId().startsWith("poc:")) {
            simulator.put(new LocalRecipient(conversation.contactId(), kind, null), new LocalDelivery(expiresAt,
                    List.of(message(conversation, linkMessage, now), message(conversation, codeMessage, now))));
            return;
        }
        if (!WhatsAppCustomerWindow.isOpen(transcript.findByConversationId(conversation.id()), now)) {
            throw new IllegalStateException("private links require an open WhatsApp customer window");
        }
        String recipient = addresses.findAddress(conversation.contactId())
                .orElseThrow(() -> new IllegalStateException("private link recipient is unavailable"));
        whatsapp.sendPrivateTextMessage(recipient, linkMessage);
        whatsapp.sendPrivateTextMessage(recipient, codeMessage);
    }

    public List<ReceptionMessage> simulatorMessages(String contactId) {
        Instant now = clock.instant();
        return simulator.entrySet().stream()
                .filter(entry -> entry.getKey().contactId().equals(contactId)
                        && entry.getValue().expiresAt().isAfter(now))
                .flatMap(entry -> entry.getValue().messages().stream())
                .sorted(Comparator.comparing(ReceptionMessage::createdAt))
                .toList();
    }

    public void showBriefingInSimulator(ReceptionConversation conversation, String url) {
        showBriefingInSimulator(conversation, conversation.contractingUnitId(), null, url);
    }

    public void showBriefingInSimulator(ReceptionConversation conversation, String unitId, String environment, String url) {
        if (!conversation.contactId().startsWith("poc:")) {
            return;
        }
        Instant now = clock.instant();
        String prefix = environment == null
                ? "Aqui está o link da sua ficha do ambiente (briefing): "
                : "Ficha do ambiente (briefing — " + environment + "): ";
        String text = prefix + url;
        simulator.compute(new LocalRecipient(conversation.contactId(), Kind.BRIEFING, unitId), (recipient, previous) ->
                previous != null && previous.expiresAt().isAfter(now)
                        && previous.messages().getFirst().text().endsWith(": " + url)
                        ? previous : new LocalDelivery(now.plus(Duration.ofHours(24)),
                                List.of(message(conversation, text, now))));
    }

    public void showSchedulingInSimulator(ReceptionConversation conversation, String unitLabel, String url) {
        if (!conversation.contactId().startsWith("poc:")) {
            return;
        }
        Instant now = clock.instant();
        String text = "Agenda (" + unitLabel + "): " + url;
        simulator.compute(new LocalRecipient(conversation.contactId(), Kind.SCHEDULING, unitLabel),
                (recipient, previous) -> previous != null && previous.expiresAt().isAfter(now)
                        && previous.messages().getFirst().text().endsWith(": " + url)
                        ? previous : new LocalDelivery(now.plus(Duration.ofHours(24)),
                                List.of(message(conversation, text, now))));
    }

    @Scheduled(fixedDelay = 60_000)
    public void discardExpiredSimulatorMessages() {
        Instant now = clock.instant();
        simulator.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }

    private static ReceptionMessage message(ReceptionConversation conversation, String text, Instant now) {
        String id = UUID.randomUUID().toString();
        return new ReceptionMessage(id, id, id, conversation.id(), conversation.contactId(),
                ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.SYSTEM,
                ReceptionMessageType.TEXT, text, null, null, now);
    }

    public enum Kind {
        FISCAL("Dados fiscais"),
        MINOR_CONSENT("Consentimento do responsável legal"),
        BRIEFING("Briefing"),
        SCHEDULING("Agenda");

        private final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private record LocalRecipient(String contactId, Kind kind, String unitId) {}

    private record LocalDelivery(Instant expiresAt, List<ReceptionMessage> messages) {}
}
