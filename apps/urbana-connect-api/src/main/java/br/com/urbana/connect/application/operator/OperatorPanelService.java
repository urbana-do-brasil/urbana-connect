package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.reception.ReceptionOrchestrator;
import br.com.urbana.connect.application.reception.ReceptionTurnCoordinator;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionEventIds;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Authorized operator-panel use cases over the canonical reception state.
 * Customer content stays in the transcript and is never copied into internal
 * e-mail notifications.
 */
public final class OperatorPanelService {
    private static final Logger LOGGER = LoggerFactory.getLogger(OperatorPanelService.class);
    private static final int MAX_MESSAGE_LENGTH = 8000;
    private static final Duration CUSTOMER_SERVICE_WINDOW = Duration.ofHours(24);

    private final ReceptionConversationGateway conversations;
    private final ReceptionTranscriptGateway transcript;
    private final HumanAttendanceGateway attendance;
    private final ChannelAddressGateway addresses;
    private final WhatsAppMessageGateway whatsapp;
    private final ReceptionOrchestrator orchestrator;
    private final HermesResumeGateway resumeGateway;
    private final ReceptionTurnCoordinator coordinator;
    private final Clock clock;

    public OperatorPanelService(ReceptionConversationGateway conversations,
                                ReceptionTranscriptGateway transcript,
                                HumanAttendanceGateway attendance,
                                ChannelAddressGateway addresses,
                                WhatsAppMessageGateway whatsapp,
                                ReceptionOrchestrator orchestrator,
                                HermesResumeGateway resumeGateway,
                                ReceptionTurnCoordinator coordinator,
                                Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.transcript = Objects.requireNonNull(transcript, "transcript");
        this.attendance = Objects.requireNonNull(attendance, "attendance");
        this.addresses = Objects.requireNonNull(addresses, "addresses");
        this.whatsapp = Objects.requireNonNull(whatsapp, "whatsapp");
        this.orchestrator = Objects.requireNonNull(orchestrator, "orchestrator");
        this.resumeGateway = Objects.requireNonNull(resumeGateway, "resumeGateway");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public QueueSnapshot queue() {
        List<ReceptionConversation> humanConversations = new ArrayList<>(
                conversations.findByMode(ReceptionMode.HUMAN));
        Map<String, HumanAttendance> attendanceByConversation = new java.util.HashMap<>();
        for (ReceptionConversation conversation : humanConversations) {
            attendance.findByConversationId(conversation.id())
                    .ifPresent(current -> attendanceByConversation.put(conversation.id(), current));
        }
        humanConversations.sort(Comparator
                .comparing((ReceptionConversation conversation) ->
                        attendanceByConversation.containsKey(conversation.id()))
                .thenComparing(ReceptionConversation::updatedAt)
                .thenComparing(ReceptionConversation::contactId));
        List<QueueItem> items = humanConversations.stream().map(conversation -> {
            HumanAttendance current = attendanceByConversation.get(conversation.id());
            return new QueueItem(conversation.contactId(),
                    current == null ? "WAITING" : "ASSUMED",
                    conversation.handoffReason(), conversation.selectedService(),
                    conversation.commercialStage().name(), conversation.paymentStatus().name(),
                    conversation.updatedAt(), current == null ? null : current.assumedAt());
        }).toList();
        int waiting = (int) items.stream().filter(item -> "WAITING".equals(item.status())).count();
        return new QueueSnapshot(items, waiting);
    }

    public ConversationHistory history(String contactId) {
        ReceptionConversation conversation = requireHuman(contactId);
        List<ReceptionMessage> messages = transcript.findByConversationId(conversation.id()).stream()
                .sorted(Comparator.comparing(ReceptionMessage::createdAt)
                        .thenComparing(ReceptionMessage::eventId))
                .toList();
        Optional<HumanAttendance> current = attendance.findByConversationId(conversation.id());
        return new ConversationHistory(conversation.contactId(), "HUMAN",
                current.isPresent() ? "ASSUMED" : "WAITING",
                current.map(HumanAttendance::assumedAt).orElse(null), conversation, messages);
    }

    public AttendanceReceipt assume(String contactId) {
        ReceptionConversation conversation = requireHuman(contactId);
        Optional<HumanAttendance> existing = attendance.findByConversationId(conversation.id());
        if (existing.isPresent()) {
            return new AttendanceReceipt(contactId, "ASSUMED", existing.orElseThrow().assumedAt(), true);
        }
        HumanAttendance saved = attendance.save(HumanAttendance.assumed(conversation.id(), clock.instant()));
        return new AttendanceReceipt(contactId, saved.status().name(), saved.assumedAt(), false);
    }

    public SendReceipt send(String contactId, String idempotencyKey, String text, Instant occurredAt) {
        require(contactId, "contactId");
        require(idempotencyKey, "idempotencyKey");
        if (text == null || text.isBlank() || text.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("text is invalid");
        }
        String messageText = text.trim();
        Instant at = occurredAt == null ? clock.instant() : occurredAt;
        return coordinator.serialize(contactId, () -> sendUnderLock(contactId, idempotencyKey, messageText, at));
    }

    private SendReceipt sendUnderLock(String contactId, String idempotencyKey, String text, Instant occurredAt) {
        ReceptionConversation conversation = requireHuman(contactId);
        if (attendance.findByConversationId(conversation.id()).isEmpty()) {
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_ASSUMED,
                    "Assuma a conversa antes de responder.");
        }
        String eventId = ReceptionEventIds.outbound("operator-message:" + idempotencyKey, conversation.id());
        Optional<ReceptionMessage> existing = transcript.findByEventId(eventId);
        if (existing.isPresent()) {
            return new SendReceipt(eventId, "DUPLICATE", true, "Mensagem já enviada.");
        }
        String address = resolveRecipient(contactId)
                .orElseThrow(() -> new OperatorPanelException(
                        OperatorPanelException.Code.RECIPIENT_UNAVAILABLE,
                        "O destinatário desta conversa não está disponível."));
        boolean synthetic = isSyntheticRecipient(address);
        if (!synthetic && !customerWindowOpen(conversation.id())) {
            throw new OperatorPanelException(OperatorPanelException.Code.WINDOW_CLOSED,
                    "A janela de atendimento do WhatsApp expirou. Nenhuma mensagem foi enviada.");
        }
        if (synthetic) {
            // POC-only fictitious conversations are recorded in the canonical
            // transcript but never call the WhatsApp provider.
            LOGGER.info("Simulated operator message recorded for synthetic contact {}", contactId);
        } else {
            try {
                whatsapp.sendTextMessage(address, text);
            } catch (RuntimeException failure) {
                throw new OperatorPanelException(OperatorPanelException.Code.SEND_FAILED,
                        "A mensagem não foi aceita pelo canal.", failure);
            }
        }
        ReceptionMessage message = new ReceptionMessage(UUID.randomUUID().toString(), eventId,
                "operator:" + idempotencyKey, conversation.id(), contactId,
                ReceptionMessageDirection.OUTBOUND, ReceptionMessageSender.HUMAN,
                ReceptionMessageType.TEXT, text, null, null, occurredAt);
        boolean appended = transcript.appendIfAbsent(message);
        return appended
                ? new SendReceipt(eventId, "SENT", false, "Mensagem enviada.")
                : new SendReceipt(eventId, "DUPLICATE", true, "Mensagem já registrada.");
    }

    public ReceptionOrchestrator.ResumeReceipt returnToUrba(String contactId, String idempotencyKey,
                                                             long expectedVersion) {
        require(contactId, "contactId");
        require(idempotencyKey, "idempotencyKey");
        ReceptionConversation conversation = requireHuman(contactId);
        if (attendance.findByConversationId(conversation.id()).isEmpty()) {
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_ASSUMED,
                    "Assuma a conversa antes de devolvê-la.");
        }
        boolean synthetic = isSyntheticContact(contactId);
        HermesResumeGateway gateway = synthetic
                ? resumeGateway
                : new WindowGuardedResumeGateway(resumeGateway,
                        () -> customerWindowOpen(conversation.id()));
        ReceptionOrchestrator.ResumeReceipt receipt = orchestrator.returnToUrba(
                contactId, idempotencyKey, expectedVersion, gateway);
        if ("URBA".equals(receipt.ownership())) {
            attendance.deleteByConversationId(conversation.id());
            if (!receipt.duplicate() && receipt.customerMessage() != null
                    && !receipt.customerMessage().isBlank()) {
                sendProactiveContinuation(contactId, conversation.id(), receipt.customerMessage(), synthetic);
            }
        }
        return receipt;
    }

    private void sendProactiveContinuation(String contactId, String conversationId,
                                           String message, boolean synthetic) {
        Optional<String> address = resolveRecipient(contactId);
        if (address.isEmpty()) {
            LOGGER.warn("Proactive return message skipped: channel address unavailable for contact {}", contactId);
            return;
        }
        if (synthetic || isSyntheticRecipient(address.orElseThrow())) {
            LOGGER.info("Simulated proactive message recorded for synthetic contact {}", contactId);
            return;
        }
        if (!customerWindowOpen(conversationId)) {
            LOGGER.info("Proactive return message suppressed: WhatsApp customer window closed for contact {}",
                    contactId);
            return;
        }
        try {
            whatsapp.sendTextMessage(address.orElseThrow(), message);
        } catch (RuntimeException failure) {
            // Ownership already moved to Urba. Re-sending on a retry could
            // duplicate the accumulated context, so fail closed and log.
            LOGGER.warn("Proactive return message not delivered for contact {}", contactId, failure);
        }
    }

    private boolean customerWindowOpen(String conversationId) {
        Instant now = clock.instant();
        return transcript.findByConversationId(conversationId).stream()
                .filter(message -> message.direction() == ReceptionMessageDirection.INBOUND
                        && message.senderType() == ReceptionMessageSender.CONTACT)
                .map(ReceptionMessage::createdAt)
                .max(Comparator.naturalOrder())
                .map(lastInbound -> now.isBefore(lastInbound.plus(CUSTOMER_SERVICE_WINDOW)))
                .orElse(false);
    }

    private boolean isSyntheticContact(String contactId) {
        return resolveRecipient(contactId).map(OperatorPanelService::isSyntheticRecipient)
                .orElseGet(() -> contactId.startsWith("poc:"));
    }

    private Optional<String> resolveRecipient(String contactId) {
        return addresses.findAddress(contactId)
                .filter(value -> !value.isBlank())
                .or(() -> contactId.startsWith("poc:")
                        ? Optional.of(contactId) : Optional.empty());
    }

    private static boolean isSyntheticRecipient(String address) {
        return address.startsWith("poc:");
    }

    private ReceptionConversation requireHuman(String contactId) {
        require(contactId, "contactId");
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElseThrow(() -> new OperatorPanelException(OperatorPanelException.Code.NOT_FOUND,
                        "Conversa não encontrada."));
        if (conversation.mode() != ReceptionMode.HUMAN) {
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_HUMAN,
                    "A conversa não está em atendimento humano.");
        }
        return conversation;
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    public record QueueItem(String contactId, String status, String reason, String serviceType,
                            String commercialStage, String paymentStatus, Instant updatedAt,
                            Instant assumedAt) { }

    public record QueueSnapshot(List<QueueItem> conversations, int waitingCount) {
        public QueueSnapshot {
            conversations = conversations == null ? List.of() : List.copyOf(conversations);
        }
    }

    public record ConversationHistory(String contactId, String ownership, String status,
                                      Instant assumedAt, ReceptionConversation conversation,
                                      List<ReceptionMessage> messages) {
        public ConversationHistory {
            messages = messages == null ? List.of() : List.copyOf(messages);
        }
    }

    public record AttendanceReceipt(String contactId, String status, Instant assumedAt, boolean duplicate) { }

    public record SendReceipt(String eventId, String status, boolean duplicate, String message) { }
}
