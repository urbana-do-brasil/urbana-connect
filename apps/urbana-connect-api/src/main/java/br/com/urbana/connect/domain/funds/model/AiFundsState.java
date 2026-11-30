package br.com.urbana.connect.domain.funds.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Objects;

/**
 * Durable singleton state for the OpenRouter account balance monitor. The
 * recharge cycle changes only when the provider reports newly purchased
 * credits; usage in the current UTC month is tracked from cumulative account
 * usage so no extra provider endpoint is required.
 */
public record AiFundsState(String id,
                           long cycle,
                           BigDecimal remainingUsd,
                           BigDecimal totalCreditsUsd,
                           BigDecimal totalUsageUsd,
                           String usageMonth,
                           BigDecimal monthUsageBaselineUsd,
                           BigDecimal monthlyUsageUsd,
                           boolean lowAlertSent,
                           boolean exhaustedAlertSent,
                           Instant observedAt,
                           long version) {

    public static final String SINGLETON_ID = "openrouter";

    public AiFundsState {
        id = require(id, "id");
        if (cycle < 1) {
            throw new IllegalArgumentException("cycle must be positive");
        }
        remainingUsd = nonNegative(remainingUsd, "remainingUsd");
        totalCreditsUsd = nonNegative(totalCreditsUsd, "totalCreditsUsd");
        totalUsageUsd = nonNegative(totalUsageUsd, "totalUsageUsd");
        usageMonth = require(usageMonth, "usageMonth");
        monthUsageBaselineUsd = nonNegative(monthUsageBaselineUsd, "monthUsageBaselineUsd");
        monthlyUsageUsd = nonNegative(monthlyUsageUsd, "monthlyUsageUsd");
        observedAt = Objects.requireNonNull(observedAt, "observedAt");
        if (version < 0) {
            throw new IllegalArgumentException("version must not be negative");
        }
    }

    public static AiFundsState initial(AiFundsBalance balance, YearMonth month) {
        Objects.requireNonNull(balance, "balance");
        Objects.requireNonNull(month, "month");
        return new AiFundsState(SINGLETON_ID, 1L, balance.remainingUsd(), balance.totalCreditsUsd(),
                balance.totalUsageUsd(), month.toString(), balance.totalUsageUsd(), BigDecimal.ZERO,
                false, false, balance.observedAt(), 0L);
    }

    public AiFundsState apply(AiFundsBalance balance, YearMonth month) {
        Objects.requireNonNull(balance, "balance");
        Objects.requireNonNull(month, "month");
        boolean recharged = balance.totalCreditsUsd().compareTo(totalCreditsUsd) > 0;
        long nextCycle = recharged ? cycle + 1 : cycle;
        boolean nextLowAlert = recharged ? false : lowAlertSent;
        boolean nextExhaustedAlert = recharged ? false : exhaustedAlertSent;
        String nextMonth = month.toString();
        BigDecimal nextBaseline = nextMonth.equals(usageMonth)
                ? monthUsageBaselineUsd : totalUsageUsd;
        BigDecimal nextMonthlyUsage = balance.totalUsageUsd().subtract(nextBaseline).max(BigDecimal.ZERO);
        return new AiFundsState(id, nextCycle, balance.remainingUsd(), balance.totalCreditsUsd(),
                balance.totalUsageUsd(), nextMonth, nextBaseline, nextMonthlyUsage,
                nextLowAlert, nextExhaustedAlert, balance.observedAt(), version + 1);
    }

    public AiFundsState markLowAlertSent() {
        if (lowAlertSent) {
            return this;
        }
        return new AiFundsState(id, cycle, remainingUsd, totalCreditsUsd, totalUsageUsd, usageMonth,
                monthUsageBaselineUsd, monthlyUsageUsd, true, exhaustedAlertSent, observedAt, version + 1);
    }

    public AiFundsState markExhaustedAlertSent() {
        if (exhaustedAlertSent) {
            return this;
        }
        return new AiFundsState(id, cycle, remainingUsd, totalCreditsUsd, totalUsageUsd, usageMonth,
                monthUsageBaselineUsd, monthlyUsageUsd, lowAlertSent, true, observedAt, version + 1);
    }

    public boolean isExhausted() {
        return remainingUsd.signum() <= 0;
    }

    public boolean isLow(BigDecimal thresholdUsd) {
        Objects.requireNonNull(thresholdUsd, "thresholdUsd");
        return remainingUsd.compareTo(thresholdUsd) <= 0;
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
