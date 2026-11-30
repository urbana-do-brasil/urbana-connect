package br.com.urbana.connect.domain.reception.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/** Immutable snapshot of the disclosed summary at one business revision. */
public record ContractingOrderRevision(
        long revision,
        String changeType,
        String summary,
        BigDecimal total,
        Instant recordedAt) {

    public ContractingOrderRevision {
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be positive");
        }
        changeType = require(changeType, "changeType");
        summary = require(summary, "summary");
        total = Objects.requireNonNull(total, "total");
        recordedAt = Objects.requireNonNull(recordedAt, "recordedAt");
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
