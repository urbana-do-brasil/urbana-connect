package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;

import java.util.List;
import java.util.Objects;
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
        if (existing.isEmpty() || existing.get().status() != HumanAttendanceStatus.ASSUMED
                || !operatorId.equals(existing.get().operatorId())) {
            return false;
        }
        deleteByConversationId(conversationId);
        return true;
    }

    /**
     * Attendances currently attributed to a specific operator, used to release
     * conversations on account deactivation.
     */
    default List<HumanAttendance> findByOperatorId(String operatorId) {
        return List.of();
    }

    /**
     * Removes the attendance only while it still belongs to the given operator
     * and remains assumed. Durable adapters use one conditional delete.
     */
    default boolean releaseOwnedBy(String conversationId, String operatorId) {
        Optional<HumanAttendance> existing = findByConversationId(conversationId);
        if (existing.isEmpty() || existing.get().status() != HumanAttendanceStatus.ASSUMED
                || operatorId == null || !Objects.equals(existing.get().operatorId(), operatorId)) {
            return false;
        }
        deleteByConversationId(conversationId);
        return true;
    }

    /**
     * Removes the attendance only while it still equals the record read by the
     * caller, so a new claim made after the read is never deleted.
     */
    default boolean releaseIfUnchanged(HumanAttendance expected) {
        Optional<HumanAttendance> existing = findByConversationId(expected.conversationId());
        if (existing.isEmpty() || !existing.get().equals(expected)) {
            return false;
        }
        deleteByConversationId(expected.conversationId());
        return true;
    }
}
