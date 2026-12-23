package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;

import java.util.List;
import java.util.Optional;

public interface HumanAttendanceGateway {
    Optional<HumanAttendance> findByConversationId(String conversationId);

    HumanAttendance save(HumanAttendance attendance);

    void deleteByConversationId(String conversationId);

    /**
     * Atomically inserts the attendance only when no record exists for the
     * conversation. Durable adapters override this with a unique-key insert;
     * small in-memory fakes keep the deterministic fallback for unit tests.
     */
    default boolean claim(HumanAttendance attendance) {
        if (findByConversationId(attendance.conversationId()).isPresent()) {
            return false;
        }
        save(attendance);
        return true;
    }

    /**
     * Legacy attendance records created before operator attribution. Durable
     * adapters query the missing owner field directly.
     */
    default List<HumanAttendance> findUnattributed() {
        return List.of();
    }

    /**
     * Removes a legacy record only while it still has no operator, so a
     * concurrent claim or attribution is never overwritten.
     */
    default boolean deleteUnattributed(String conversationId) {
        Optional<HumanAttendance> existing = findByConversationId(conversationId);
        if (existing.isEmpty() || existing.get().operatorId() != null) {
            return false;
        }
        deleteByConversationId(conversationId);
        return true;
    }

    /**
     * Removes the attendance only while the conversation is still owned by the
     * given operator. Used when Urba ownership is confirmed, so a newer
     * handoff or another owner is never released by accident.
     */
    default boolean deleteIfOwnedBy(String conversationId, String operatorId) {
        if (operatorId == null || operatorId.isBlank()) {
            return false;
        }
        Optional<HumanAttendance> existing = findByConversationId(conversationId);
        if (existing.isEmpty() || !operatorId.equals(existing.get().operatorId())) {
            return false;
        }
        deleteByConversationId(conversationId);
        return true;
    }
}
