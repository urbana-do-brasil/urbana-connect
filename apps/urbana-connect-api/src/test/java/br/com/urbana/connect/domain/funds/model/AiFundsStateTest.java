package br.com.urbana.connect.domain.funds.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiFundsStateTest {

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final YearMonth MONTH = YearMonth.of(2026, 11);

    @Test
    void aRechargeStartsANewCycleAndClearsTheAlerts() {
        AiFundsState state = AiFundsState.initial(balance("10.00", "2.00"), MONTH)
                .markLowAlertSent()
                .markExhaustedAlertSent();

        AiFundsState recharged = state.apply(balance("50.00", "3.00"), MONTH);

        assertThat(recharged.cycle()).isEqualTo(2);
        assertThat(recharged.lowAlertSent()).isFalse();
        assertThat(recharged.exhaustedAlertSent()).isFalse();
        assertThat(recharged.version()).isEqualTo(state.version() + 1);
    }

    @Test
    void sendingTheSameAlertTwiceKeepsTheSameRecord() {
        AiFundsState low = AiFundsState.initial(balance("1.00", "0.50"), MONTH).markLowAlertSent();
        AiFundsState exhausted = low.markExhaustedAlertSent();

        assertThat(low.markLowAlertSent()).isSameAs(low);
        assertThat(exhausted.markExhaustedAlertSent()).isSameAs(exhausted);
    }

    @Test
    void rejectsAnInvalidCycleVersionAndFields() {
        assertThatThrownBy(() -> state(0L, "id", "1.00", 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cycle must be positive");
        assertThatThrownBy(() -> state(1L, "id", "1.00", -1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("version must not be negative");
        assertThatThrownBy(() -> state(1L, " ", "1.00", 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("id must not be blank");
        assertThatThrownBy(() -> state(1L, "id", "-1.00", 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("remainingUsd must not be negative");
    }

    @Test
    void theProviderExceptionNeverCarriesTheCredential() {
        AiFundsProviderUnavailableException unknown = new AiFundsProviderUnavailableException(0);
        AiFundsProviderUnavailableException rejected = new AiFundsProviderUnavailableException(503);

        assertThat(unknown.getMessage()).isEqualTo("OpenRouter balance query failed");
        assertThat(rejected.getMessage()).isEqualTo("OpenRouter balance query failed with HTTP 503");
        assertThat(rejected.status()).isEqualTo(503);
    }

    private static AiFundsState state(long cycle, String id, String remaining, long version) {
        return new AiFundsState(id, cycle, new BigDecimal(remaining), new BigDecimal("10.00"),
                new BigDecimal("9.00"), MONTH.toString(), BigDecimal.ZERO, BigDecimal.ZERO,
                false, false, NOW, version);
    }

    private static AiFundsBalance balance(String credits, String usage) {
        return new AiFundsBalance(new BigDecimal(credits), new BigDecimal(usage), NOW);
    }
}
