package br.com.urbana.connect.application.scheduling;

import br.com.urbana.connect.domain.scheduling.model.SchedulingLinkMessage;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultSchedulingMessageRendererTest {

    @Test
    void rendersOnlyTheApprovedUnitAndTheAuthoritativeLink() {
        String text = new DefaultSchedulingMessageRenderer().render(new SchedulingLinkMessage(
                "5511999999999", "https://calendar.app.google/fixture", "briefing-a", 1,
                "unit-a", "Decor Interiores", "Sala"));

        assertThat(text)
                .contains("Decor Interiores (Sala)")
                .contains("https://calendar.app.google/fixture")
                .contains("não confirma reserva")
                .contains("Google Agenda")
                .doesNotContain("5511999999999", "briefing-a", "unit-a", "Quarto");
    }

    @Test
    void rendersTheServiceWhenTheEnvironmentIsMissing() {
        String text = new DefaultSchedulingMessageRenderer().render(new SchedulingLinkMessage(
                "5511999999999", "https://calendar.app.google/fixture", "briefing-a", 1,
                "unit-a", "Decor Fachada", null));

        assertThat(text).contains("Seu material de Decor Fachada foi aprovado");
    }
}
