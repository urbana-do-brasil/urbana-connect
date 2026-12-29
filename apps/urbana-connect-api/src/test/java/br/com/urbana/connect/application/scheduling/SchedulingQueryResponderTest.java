package br.com.urbana.connect.application.scheduling;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulingQueryResponderTest {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final String BOOKING = "https://calendar.app.google/fixture-booking";

    @Test
    void confirmedUnitReturnsItsOwnLinkInTheChannelAndRedactsTheTranscript() {
        var response = SchedulingQueryResponder.respond(List.of(
                view("unit-sala", "Sala", "HANDOFF_READY", BOOKING, NOW, null)));

        assertThat(response.channelMessage())
                .contains("Decor Interiores (Sala)", BOOKING)
                .contains("já foi encaminhado")
                .doesNotContain("Quarto", "poc:ana");
        assertThat(response.storedMessage())
                .contains("Decor Interiores (Sala)")
                .doesNotContain(BOOKING, "https://", "Quarto", "poc:ana");
    }

    @Test
    void twoUnitsKeepTheirOwnLinksAndStatesWithoutCrossUnitLeak() {
        String other = "https://calendar.app.google/fixture-booking-quarto";
        var response = SchedulingQueryResponder.respond(List.of(
                view("unit-sala", "Sala", "HANDOFF_READY", BOOKING, NOW, null),
                view("unit-quarto", "Quarto", "QUEUED", other, null, "RECIPIENT_UNAVAILABLE")));

        assertThat(response.channelMessage())
                .contains("Decor Interiores (Sala)", BOOKING, "já foi encaminhado")
                .contains("Decor Interiores (Quarto)", "ainda não foi enviado", "número", "arquiteta")
                .doesNotContain(other);
        assertThat(response.storedMessage())
                .doesNotContain(BOOKING, other, "https://");
    }

    @Test
    void pendingAndFailedStatesNeverReturnALinkOrConfirmDelivery() {
        for (String reason : List.of("RECIPIENT_UNAVAILABLE", "WINDOW_CLOSED",
                "DELIVERY_REJECTED", "DELIVERY_UNKNOWN", "DELIVERY_UNCERTAIN",
                "HUMAN_PAUSE", "FUNDS_PAUSE", "OPERATOR_CANCELLED")) {
            var response = SchedulingQueryResponder.respond(List.of(
                    view("unit-sala", "Sala", "QUEUED", BOOKING, null, reason)));

            assertThat(response.channelMessage())
                    .as(reason)
                    .contains("Decor Interiores (Sala)", "arquiteta")
                    .doesNotContain(BOOKING, "https://", "já foi encaminhado");
            assertThat(response.storedMessage()).doesNotContain(BOOKING, "https://");
        }
    }

    @Test
    void withoutAHandoffExplainsThatSchedulingOpensOnlyAfterApproval() {
        var response = SchedulingQueryResponder.respond(List.of());

        assertThat(response.channelMessage())
                .contains("depois da confirmação do pagamento", "aprovação da ficha",
                        "Ainda não há link da agenda confirmado")
                .doesNotContain("https://", "já foi");
        assertThat(response.channelMessage()).isEqualTo(response.storedMessage());
    }

    private static SchedulingHandoffService.SchedulingHandoffView view(
            String unit, String environment, String status, String bookingUrl,
            Instant sentAt, String blockedReason) {
        boolean ready = "HANDOFF_READY".equals(status);
        return new SchedulingHandoffService.SchedulingHandoffView(
                "handoff-" + unit, "briefing-" + unit, 1, "charge-" + unit, unit,
                "DECOR_INTERIORES", "Decor Interiores", environment, bookingUrl, status,
                NOW.minusSeconds(60), sentAt, ready ? sentAt : null, blockedReason,
                NOW.minusSeconds(30), 1, ready);
    }
}
