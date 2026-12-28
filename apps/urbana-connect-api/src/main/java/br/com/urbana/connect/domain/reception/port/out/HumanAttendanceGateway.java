package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;

import java.util.List;
import java.util.Optional;

public interface HumanAttendanceGateway {
    Optional<HumanAttendance> findByConversationId(String conversationId);

    HumanAttendance save(HumanAttendance attendance);

    void deleteByConversationId(String conversationId);

    /** Atomically inserts the attendance only when the conversation has no attendance record. */
    boolean claim(HumanAttendance attendance);

    /** Finds legacy attendance records without operator attribution. */
    List<HumanAttendance> findUnattributed();

    /** Atomically removes a legacy attendance only while it has no operator. */
    boolean deleteUnattributed(String conversationId);

    /** Finds assumed conversations currently attributed to the operator. */
    List<HumanAttendance> findByOperatorId(String operatorId);

    /** Atomically removes the attendance only while the same operator owns it. */
    boolean releaseOwnedBy(String conversationId, String operatorId);

    default boolean deleteIfOwnedBy(String conversationId, String operatorId) {
        return releaseOwnedBy(conversationId, operatorId);
    }

    /** Atomically removes the attendance only while it matches the record read by the caller. */
    boolean releaseIfUnchanged(HumanAttendance expected);
}
