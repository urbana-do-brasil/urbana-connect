package br.com.urbana.connect.domain.payment.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/** Server-owned Pix charge bound to one contracting unit and one accepted terms presentation. */
public record PixChargeRequest(
        String customerId,
        BigDecimal value,
        LocalDate dueDate,
        String description,
        String externalReference) {

    public PixChargeRequest {
        customerId = require(customerId, "customerId");
        value = Objects.requireNonNull(value, "value");
        if (value.signum() <= 0) {
            throw new IllegalArgumentException("value must be positive");
        }
        dueDate = Objects.requireNonNull(dueDate, "dueDate");
        description = require(description, "description");
        externalReference = require(externalReference, "externalReference");
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
