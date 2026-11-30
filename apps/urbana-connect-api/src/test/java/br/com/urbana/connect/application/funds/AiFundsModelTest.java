package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsBalance;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiFundsModelTest {

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    @Test
    void theRemainingBalanceNeverGoesBelowZero() {
        AiFundsBalance balance = new AiFundsBalance(new BigDecimal("10.00"), new BigDecimal("12.50"), NOW);

        assertThat(balance.remainingUsd()).isEqualByComparingTo("0");
        assertThat(balance.isExhausted()).isTrue();
    }

    @Test
    void aPositiveBalanceIsNotExhausted() {
        AiFundsBalance balance = new AiFundsBalance(new BigDecimal("10.00"), new BigDecimal("2.50"), NOW);

        assertThat(balance.remainingUsd()).isEqualByComparingTo("7.5");
        assertThat(balance.isExhausted()).isFalse();
    }

    @Test
    void aNegativeProviderValueIsRejected() {
        assertThatThrownBy(() -> new AiFundsBalance(new BigDecimal("-1"), BigDecimal.ZERO, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("totalCreditsUsd must not be negative");
    }

    @Test
    void theSilentHandoffIsRecognizedOnlyForTheFundsReason() {
        ReceptionConversation queued = ReceptionConversation.start("conversation-1", "contact-1", NOW)
                .requestHumanHandoff(AiFundsHandoff.REASON, NOW.plusSeconds(1));

        assertThat(AiFundsHandoff.isQueued(queued)).isTrue();
        assertThat(AiFundsHandoff.isQueued(null)).isFalse();
        assertThat(AiFundsHandoff.isQueued(ReceptionConversation.start(
                "conversation-2", "contact-2", NOW))).isFalse();
    }

    @Test
    void theAlertEmailTrimsAndRejectsEmptyRecipients() {
        AiFundsAlertEmail email = new AiFundsAlertEmail(
                Arrays.asList(" ops@example.test ", " ", null), "Saldo baixo", "Corpo");

        assertThat(email.recipients()).containsExactly("ops@example.test");
        assertThatThrownBy(() -> new AiFundsAlertEmail(List.of(" "), "Assunto", "Corpo"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("at least one alert recipient is required");
        assertThatThrownBy(() -> new AiFundsAlertEmail(List.of("ops@example.test"), " ", "Corpo"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("subject and body are required");
    }
}
