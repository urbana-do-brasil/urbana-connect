package br.com.urbana.connect.domain.reception.model;

import java.time.Instant;
import java.util.Objects;

/** A person has explicitly taken ownership of an already handed-off conversation. */
public record HumanAttendance(
        String conversationId,
        HumanAttendanceStatus status,
        String operatorId,
        Instant assumedAt,
        Instant updatedAt) {

    public HumanAttendance {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("conversationId must not be blank");
        }
        status = Objects.requireNonNull(status, "status");
        operatorId = operatorId == null || operatorId.isBlank() ? null : operatorId.trim();
        assumedAt = Objects.requireNonNull(assumedAt, "assumedAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
    }

    /** Compatibility constructor for records created before operator attribution. */
    public HumanAttendance(String conversationId, HumanAttendanceStatus status,
                           Instant assumedAt, Instant updatedAt) {
        this(conversationId, status, null, assumedAt, updatedAt);
    }

    public static HumanAttendance assumed(String conversationId, Instant now) {
        return new HumanAttendance(conversationId, HumanAttendanceStatus.ASSUMED, null, now, now);
    }

    public static HumanAttendance assumedBy(String conversationId, String operatorId, Instant now) {
        if (operatorId == null || operatorId.isBlank()) {
            throw new IllegalArgumentException("operatorId must not be blank");
        }
        return new HumanAttendance(conversationId, HumanAttendanceStatus.ASSUMED, operatorId, now, now);
    }
}
