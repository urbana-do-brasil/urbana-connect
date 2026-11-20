package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsAlert;
import br.com.urbana.connect.domain.funds.model.AiFundsBalance;
import br.com.urbana.connect.domain.funds.model.AiFundsProviderUnavailableException;
import br.com.urbana.connect.domain.funds.model.AiFundsState;
import br.com.urbana.connect.domain.funds.port.out.AiFundsBalanceGateway;
import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;

/**
 * Polls the read-only OpenRouter account balance, persists the last known state
 * and emits at most one low-balance and one exhausted notice per manual
 * recharge cycle. It never purchases credits or calls a paid inference path.
 */
public final class AiFundsMonitorService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiFundsMonitorService.class);

    private final AiFundsBalanceGateway provider;
    private final AiFundsStateGateway states;
    private final AiFundsAlertNotifier alerts;
    private final Clock clock;
    private final BigDecimal lowBalanceUsd;

    public AiFundsMonitorService(AiFundsBalanceGateway provider, AiFundsStateGateway states,
                                 AiFundsAlertNotifier alerts, Clock clock, BigDecimal lowBalanceUsd) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.states = Objects.requireNonNull(states, "states");
        this.alerts = Objects.requireNonNull(alerts, "alerts");
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.lowBalanceUsd = Objects.requireNonNull(lowBalanceUsd, "lowBalanceUsd");
        if (this.lowBalanceUsd.signum() < 0) {
            throw new IllegalArgumentException("lowBalanceUsd must not be negative");
        }
    }

    /** Reads the provider once. A provider failure preserves the prior durable state. */
    public Optional<AiFundsStatus> pollOnce() {
        AiFundsBalance balance;
        try {
            balance = provider.fetch();
        } catch (RuntimeException failure) {
            LOGGER.warn("ai_funds_observation_failed status={}", failureStatus(failure));
            return status();
        }
        YearMonth month = YearMonth.from(clock.instant().atZone(ZoneOffset.UTC));
        AiFundsState previous = states.find().orElse(null);
        AiFundsState observed = previous == null
                ? AiFundsState.initial(balance, month) : previous.apply(balance, month);
        AiFundsState saved = states.save(observed);
        saved = deliverThresholdNotices(saved);
        LOGGER.info("ai_funds_observed remainingUsd={} monthlyUsageUsd={} usageMonth={} exhausted={} cycle={}",
                saved.remainingUsd().toPlainString(), saved.monthlyUsageUsd().toPlainString(),
                saved.usageMonth(), saved.isExhausted(), saved.cycle());
        return Optional.of(toStatus(saved));
    }

    public Optional<AiFundsStatus> status() {
        return states.find().map(AiFundsMonitorService::toStatus);
    }

    private AiFundsState deliverThresholdNotices(AiFundsState state) {
        if (state.isExhausted() && !state.exhaustedAlertSent()) {
            AiFundsState claimed = claim(AiFundsAlert.exhausted(state.cycle(), state.remainingUsd(),
                    state.monthlyUsageUsd(), state.observedAt()), state, true);
            if (!claimed.lowAlertSent()) {
                claimed = states.save(claimed.markLowAlertSent());
            }
            return claimed;
        }
        if (state.isLow(lowBalanceUsd) && !state.lowAlertSent()) {
            return claim(AiFundsAlert.low(state.cycle(), state.remainingUsd(),
                    state.monthlyUsageUsd(), state.observedAt()), state, false);
        }
        return state;
    }

    private AiFundsState claim(AiFundsAlert alert, AiFundsState state, boolean exhausted) {
        try {
            // A duplicate claim is expected after a crash between the durable
            // insert and this state flag update; it must not send twice.
            alerts.notifyIfAbsent(alert);
        } catch (RuntimeException failure) {
            LOGGER.warn("ai_funds_alert_delivery_deferred type={} failure={}",
                    alert.type(), failure.getClass().getSimpleName());
            return state;
        }
        return states.save(exhausted ? state.markExhaustedAlertSent() : state.markLowAlertSent());
    }

    private static int failureStatus(RuntimeException failure) {
        return failure instanceof AiFundsProviderUnavailableException unavailable
                ? unavailable.status() : 0;
    }

    private static AiFundsStatus toStatus(AiFundsState state) {
        return new AiFundsStatus(state.remainingUsd(), state.monthlyUsageUsd(), state.usageMonth(),
                state.isExhausted(), state.lowAlertSent(), state.exhaustedAlertSent(),
                state.cycle(), state.observedAt());
    }
}
