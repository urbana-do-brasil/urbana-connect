package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Shared guard for outbound mutations (C05 send/reservation and C06 return)
 * racing with account deactivation or administrative release. Callers execute
 * the ownership check together with the reservation/dispatch inside the same
 * durable conversation lock used by release operations.
 */
public final class OperatorConversationMutationGuard {
    private final OperatorConversationLock locks;
    private final HumanAttendanceGateway attendance;

    public OperatorConversationMutationGuard(OperatorConversationLock locks,
                                             HumanAttendanceGateway attendance) {
        this.locks = Objects.requireNonNull(locks, "locks");
        this.attendance = Objects.requireNonNull(attendance, "attendance");
    }

    public <T> T withActiveOwnership(String conversationId, String operatorId, Supplier<T> action) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("conversationId must not be blank");
        }
        if (operatorId == null || operatorId.isBlank()) {
            throw new IllegalArgumentException("operatorId must not be blank");
        }
        Objects.requireNonNull(action, "action");
        return locks.withLock(conversationId, () -> {
            Optional<HumanAttendance> current = attendance.findByConversationId(conversationId);
            if (current.isEmpty() || current.get().status() != HumanAttendanceStatus.ASSUMED) {
                throw new OperatorPanelException(OperatorPanelException.Code.NOT_ASSUMED,
                        "A conversa não está mais em atendimento humano.");
            }
            if (!operatorId.equals(current.get().operatorId())) {
                throw new OperatorPanelException(OperatorPanelException.Code.ALREADY_ASSUMED,
                        "A conversa está em atendimento por outra pessoa.");
            }
            return action.get();
        });
    }
}
