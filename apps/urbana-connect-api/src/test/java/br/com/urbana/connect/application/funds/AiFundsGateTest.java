package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsState;
import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class AiFundsGateTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void allowsPaidInferenceBeforeAnyObservationSoTheDefaultOffIntegrationKeepsThePriorBaseline() {
        assertThat(new AiFundsGate(new MemoryState(null)).paidInferenceAllowed()).isTrue();
    }

    @Test
    void blocksPaidInferenceOnlyWhileTheDurableObservationSaysTheAccountIsExhausted() {
        AiFundsState exhausted = AiFundsState.initial(
                new br.com.urbana.connect.domain.funds.model.AiFundsBalance(
                        new BigDecimal("100.00"), new BigDecimal("100.00"), NOW),
                YearMonth.of(2026, 11));

        assertThat(new AiFundsGate(new MemoryState(exhausted)).paidInferenceAllowed()).isFalse();
    }

    @Test
    void allowsNewWorkAgainAfterARechargeObservationClearsTheExhaustedFlag() {
        AiFundsState exhausted = AiFundsState.initial(
                new br.com.urbana.connect.domain.funds.model.AiFundsBalance(
                        new BigDecimal("100.00"), new BigDecimal("100.00"), NOW),
                YearMonth.of(2026, 11));
        AiFundsState recharged = exhausted.apply(
                new br.com.urbana.connect.domain.funds.model.AiFundsBalance(
                        new BigDecimal("110.00"), new BigDecimal("100.00"), NOW.plusSeconds(60)),
                YearMonth.of(2026, 11));

        assertThat(new AiFundsGate(new MemoryState(recharged)).paidInferenceAllowed()).isTrue();
    }

    private record MemoryState(AiFundsState state) implements AiFundsStateGateway {
        @Override
        public Optional<AiFundsState> find() {
            return Optional.ofNullable(state);
        }

        @Override
        public AiFundsState save(AiFundsState value) {
            return value;
        }
    }
}
