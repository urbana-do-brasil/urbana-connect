package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Read model for the individual-session operator panel. It only exposes
 * conversations in human mode, resolves the responsible person from the
 * stored attendance record and audits access without conversation content or
 * secrets.
 */
public final class OperatorConversationQueryService {
    private static final Logger AUDIT = LoggerFactory.getLogger(OperatorConversationQueryService.class);

    private final ReceptionConversationGateway conversations;
    private final ReceptionTranscriptGateway transcript;
    private final HumanAttendanceGateway attendance;
    private final OperatorIdentity identity;
    private final Clock clock;

    public OperatorConversationQueryService(ReceptionConversationGateway conversations,
                                            ReceptionTranscriptGateway transcript,
                                            HumanAttendanceGateway attendance,
                                            OperatorIdentity identity,
                                            Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.transcript = Objects.requireNonNull(transcript, "transcript");
        this.attendance = Objects.requireNonNull(attendance, "attendance");
        this.identity = Objects.requireNonNull(identity, "identity");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public QueueSnapshot queue(OperatorIdentity.Principal actor) {
        Objects.requireNonNull(actor, "actor");
        try {
            List<ReceptionConversation> humanConversations = new ArrayList<>(
                    conversations.findByMode(ReceptionMode.HUMAN).stream()
                            .filter(conversation -> conversation.mode() == ReceptionMode.HUMAN)
                            .toList());
            Map<String, HumanAttendance> attendanceByConversation = new HashMap<>();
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
                        conversation.updatedAt(), current == null ? null : current.assumedAt(),
                        conversation.version(), responsible(current));
            }).toList();
            int waiting = (int) items.stream().filter(item -> "WAITING".equals(item.status())).count();
            audit(actor, "queue", "-", "ok", " count=" + items.size());
            return new QueueSnapshot(items, waiting);
        } catch (RuntimeException failure) {
            audit(actor, "queue", "-", "error", "");
            throw failure;
        }
    }

    public ConversationHistory history(String contactId, OperatorIdentity.Principal actor) {
        Objects.requireNonNull(actor, "actor");
        Optional<ReceptionConversation> found = conversations.findByContactId(contactId);
        if (found.isEmpty()) {
            audit(actor, "history", "-", "not_found", "");
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_FOUND,
                    "Conversa não encontrada.");
        }
        ReceptionConversation conversation = found.get();
        if (conversation.mode() != ReceptionMode.HUMAN) {
            audit(actor, "history", conversation.id(), "not_human", "");
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_HUMAN,
                    "A conversa não está em atendimento humano.");
        }
        try {
            List<ReceptionMessage> messages = transcript.findByConversationId(conversation.id()).stream()
                    .sorted(Comparator.comparing(ReceptionMessage::createdAt)
                            .thenComparing(ReceptionMessage::eventId))
                    .toList();
            Optional<HumanAttendance> current = attendance.findByConversationId(conversation.id());
            ConversationHistory history = new ConversationHistory(conversation.contactId(), "HUMAN",
                    current.isPresent() ? "ASSUMED" : "WAITING",
                    current.map(HumanAttendance::assumedAt).orElse(null),
                    responsible(current.orElse(null)), conversation.version(),
                    conversation, messages);
            audit(actor, "history", conversation.id(), "ok", "");
            return history;
        } catch (RuntimeException failure) {
            audit(actor, "history", conversation.id(), "error", "");
            throw failure;
        }
    }

    private Responsible responsible(HumanAttendance current) {
        if (current == null || current.operatorId() == null) {
            return null;
        }
        String operatorId = current.operatorId();
        String name = identity.displayName(operatorId).orElse(null);
        return new Responsible(name, maskedReference(operatorId));
    }

    private static String maskedReference(String operatorId) {
        String value = operatorId.strip();
        String suffix = value.length() <= 4 ? "" : value.substring(value.length() - 4);
        return "op_****" + suffix;
    }

    private void audit(OperatorIdentity.Principal actor, String action, String conversationRef,
                       String result, String extra) {
        AUDIT.info("event=operator_read at={} action={} operatorId={} conversationRef={} result={}{}",
                clock.instant(), action, actor.id(), conversationRef, result, extra);
    }

    public record Responsible(String name, String maskedReference) { }

    public record QueueItem(String contactId, String status, String reason, String serviceType,
                            String commercialStage, String paymentStatus, Instant updatedAt,
                            Instant assumedAt, long version, Responsible responsible) { }

    public record QueueSnapshot(List<QueueItem> conversations, int waitingCount) {
        public QueueSnapshot {
            conversations = conversations == null ? List.of() : List.copyOf(conversations);
        }
    }

    public record ConversationHistory(String contactId, String ownership, String status,
                                      Instant assumedAt, Responsible responsible, long version,
                                      ReceptionConversation conversation,
                                      List<ReceptionMessage> messages) {
        public ConversationHistory {
            messages = messages == null ? List.of() : List.copyOf(messages);
        }
    }
}
