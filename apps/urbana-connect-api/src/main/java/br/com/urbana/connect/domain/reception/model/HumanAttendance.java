package br.com.urbana.connect.domain.reception.model;

import java.time.Instant;
import java.util.Objects;

/** A person has explicitly taken ownership of an already handed-off conversation. */
public record HumanAttendance(
        String conversationId,
        HumanAttendanceStatus status,
        Instant assumedAt,
        Instant updatedAt) {

    public HumanAttendance {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("conversationId must not be blank");
        }
        status = Objects.requireNonNull(status, "status");
        assumedAt = Objects.requireNonNull(assumedAt, "assumedAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public static HumanAttendance assumed(String conversationId, Instant now) {
        return new HumanAttendance(conversationId, HumanAttendanceStatus.ASSUMED, now, now);
    }
}
