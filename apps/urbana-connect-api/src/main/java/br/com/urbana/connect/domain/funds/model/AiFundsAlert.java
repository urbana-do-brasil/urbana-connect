package br.com.urbana.connect.domain.funds.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/** One durable, per-recharge-cycle internal balance notice. */
public record AiFundsAlert(String id,
                           AiFundsAlertType type,
                           long cycle,
                           BigDecimal remainingUsd,
                           BigDecimal monthlyUsageUsd,
                           Instant observedAt) {

    public AiFundsAlert {
        id = require(id, "id");
        type = Objects.requireNonNull(type, "type");
        if (cycle < 1) {
            throw new IllegalArgumentException("cycle must be positive");
        }
        remainingUsd = nonNegative(remainingUsd, "remainingUsd");
        monthlyUsageUsd = nonNegative(monthlyUsageUsd, "monthlyUsageUsd");
        observedAt = Objects.requireNonNull(observedAt, "observedAt");
    }

    public static AiFundsAlert low(long cycle, BigDecimal remainingUsd,
                                   BigDecimal monthlyUsageUsd, Instant observedAt) {
        return new AiFundsAlert(id(cycle, AiFundsAlertType.LOW_BALANCE),
                AiFundsAlertType.LOW_BALANCE, cycle, remainingUsd, monthlyUsageUsd, observedAt);
    }

    public static AiFundsAlert exhausted(long cycle, BigDecimal remainingUsd,
                                         BigDecimal monthlyUsageUsd, Instant observedAt) {
        return new AiFundsAlert(id(cycle, AiFundsAlertType.EXHAUSTED),
                AiFundsAlertType.EXHAUSTED, cycle, remainingUsd, monthlyUsageUsd, observedAt);
    }

    private static String id(long cycle, AiFundsAlertType type) {
        if (cycle < 1) {
            throw new IllegalArgumentException("cycle must be positive");
        }
        return AiFundsState.SINGLETON_ID + ":" + cycle + ":" + type.name();
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static BigDecimal nonNegative(BigDecimal value, String field) {
        Objects.requireNonNull(value, field);
        if (value.signum() < 0) {
            throw new IllegalArgumentException(field + " must not be negative");
        }
        return value;
    }
}
