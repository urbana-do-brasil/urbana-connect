package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Binds conversation ownership to the person authenticated in the Connect
 * session. The legacy shared token and any browser-supplied identifier are
 * never used as authority. The first valid claim wins atomically; repeating
 * the same person's claim is idempotent and another person receives a
 * conflict. Session logout or expiration never releases ownership.
 */
public final class OperatorConversationOwnershipService {
    private static final Logger AUDIT = LoggerFactory.getLogger(OperatorConversationOwnershipService.class);

    private final ReceptionConversationGateway conversations;
    private final HumanAttendanceGateway attendance;
    private final Clock clock;

    public OperatorConversationOwnershipService(ReceptionConversationGateway conversations,
                                                HumanAttendanceGateway attendance,
                                                Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.attendance = Objects.requireNonNull(attendance, "attendance");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public AttendanceReceipt assume(String contactId, OperatorIdentity.Principal actor) {
        Objects.requireNonNull(actor, "actor");
        if (actor.id() == null || actor.id().isBlank()) {
            throw new IllegalArgumentException("actor id must not be blank");
        }
        if (contactId == null || contactId.isBlank()) {
            throw new IllegalArgumentException("contactId must not be blank");
        }
        ReceptionConversation conversation;
        try {
            Optional<ReceptionConversation> found = conversations.findByContactId(contactId);
            if (found.isEmpty()) {
                audit(actor, "assume", "-", "not_found");
                throw new OperatorPanelException(OperatorPanelException.Code.NOT_FOUND,
                        "Conversa não encontrada.");
            }
            conversation = found.get();
        } catch (OperatorPanelException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            audit(actor, "assume", "-", "error");
            throw failure;
        }
        if (conversation.mode() != ReceptionMode.HUMAN) {
            audit(actor, "assume", conversation.id(), "not_human");
            throw new OperatorPanelException(OperatorPanelException.Code.NOT_HUMAN,
                    "A conversa não está em atendimento humano.");
        }
        Instant now = clock.instant();
        boolean created;
        try {
            created = attendance.claim(
                    HumanAttendance.assumedBy(conversation.id(), actor.id(), now));
        } catch (RuntimeException failure) {
            audit(actor, "assume", conversation.id(), "error");
            throw failure;
        }
        if (created) {
            audit(actor, "assume", conversation.id(), "ok");
            return new AttendanceReceipt(contactId, HumanAttendanceStatus.ASSUMED.name(), now, false);
        }
        Optional<HumanAttendance> existing;
        try {
            existing = attendance.findByConversationId(conversation.id());
        } catch (RuntimeException failure) {
            audit(actor, "assume", conversation.id(), "error");
            throw failure;
        }
        if (existing.isPresent()
                && existing.get().status() == HumanAttendanceStatus.ASSUMED
                && actor.id().equals(existing.get().operatorId())) {
            audit(actor, "assume", conversation.id(), "idempotent");
            return new AttendanceReceipt(contactId, HumanAttendanceStatus.ASSUMED.name(),
                    existing.get().assumedAt(), true);
        }
        audit(actor, "assume", conversation.id(), "conflict");
        throw new OperatorPanelException(OperatorPanelException.Code.ALREADY_ASSUMED,
                "A conversa já está em atendimento por outra pessoa.");
    }

    private void audit(OperatorIdentity.Principal actor, String action, String conversationRef,
                       String result) {
        AUDIT.info("event=operator_ownership at={} action={} operatorId={} conversationRef={} result={}",
                clock.instant(), action, actor.id(), conversationRef, result);
    }

    public record AttendanceReceipt(String contactId, String status, Instant assumedAt, boolean duplicate) { }
}
