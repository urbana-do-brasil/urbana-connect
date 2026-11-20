package br.com.urbana.connect.domain.scheduling.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UnitSchedulingHandoffTest {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");

    @Test
    void aQueuedLinkIsNotSentOrReady() {
        UnitSchedulingHandoff handoff = queued();

        assertThat(handoff.isQueued()).isTrue();
        assertThat(handoff.sentAt()).isNull();
        assertThat(handoff.handoffReadyAt()).isNull();
        assertThat(handoff.deliveryAttempts()).isZero();
        assertThat(handoff.briefingRevisionKey()).isEqualTo("briefing-1:2");
    }

    @Test
    void transportAcceptanceMarksSentBeforeTheContextBecomesReady() {
        UnitSchedulingHandoff sent = queued().sent(NOW.plusSeconds(5));
        UnitSchedulingHandoff ready = sent.handoffReady(NOW.plusSeconds(6));

        assertThat(sent.isSent()).isTrue();
        assertThat(sent.sentAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(sent.handoffReadyAt()).isNull();
        assertThat(ready.isHandoffReady()).isTrue();
        assertThat(ready.handoffReadyAt()).isEqualTo(NOW.plusSeconds(6));
    }

    @Test
    void aBlockedAttemptStaysQueuedAndRecordsTheReason() {
        UnitSchedulingHandoff blocked = queued().blocked("HUMAN_PAUSE", NOW.plusSeconds(5));

        assertThat(blocked.isQueued()).isTrue();
        assertThat(blocked.sentAt()).isNull();
        assertThat(blocked.deliveryBlockedReason()).isEqualTo("HUMAN_PAUSE");
        assertThat(blocked.deliveryAttempts()).isEqualTo(1);
    }

    @Test
    void sentStateCannotBeReachedTwice() {
        UnitSchedulingHandoff sent = queued().sent(NOW);

        assertThatThrownBy(() -> sent.sent(NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("only a queued handoff");
    }

    @Test
    void readyStateRequiresTransportAcceptance() {
        assertThatThrownBy(() -> queued().handoffReady(NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("only a sent handoff");
    }

    private static UnitSchedulingHandoff queued() {
        return UnitSchedulingHandoff.queued("handoff-1", "briefing-1", 2, "charge-1", "unit-1",
                "conversation-1", "contact-1", "architect-1", "DECOR_INTERIORES", "Decor Interiores",
                "Sala", "https://calendar.app.google/fixture", NOW);
    }
}
