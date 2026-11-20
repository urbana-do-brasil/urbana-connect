package br.com.urbana.connect.domain.funds.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Read-only provider/account balance snapshot. OpenRouter exposes purchased
 * credits and lifetime usage in USD; the remaining account balance is their
 * difference. This is deliberately not the API-key credit cap exposed by the
 * key endpoint.
 */
public record AiFundsBalance(BigDecimal totalCreditsUsd,
                             BigDecimal totalUsageUsd,
                             Instant observedAt) {

    public AiFundsBalance {
        totalCreditsUsd = nonNegative(totalCreditsUsd, "totalCreditsUsd");
        totalUsageUsd = nonNegative(totalUsageUsd, "totalUsageUsd");
        observedAt = Objects.requireNonNull(observedAt, "observedAt");
    }

    public BigDecimal remainingUsd() {
        return totalCreditsUsd.subtract(totalUsageUsd).max(BigDecimal.ZERO);
    }

    public boolean isExhausted() {
        return totalCreditsUsd.subtract(totalUsageUsd).signum() <= 0;
    }

    private static BigDecimal nonNegative(BigDecimal value, String field) {
        Objects.requireNonNull(value, field);
        if (value.signum() < 0) {
            throw new IllegalArgumentException(field + " must not be negative");
        }
        return value;
    }
}
