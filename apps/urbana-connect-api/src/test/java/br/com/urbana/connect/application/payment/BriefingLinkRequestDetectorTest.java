package br.com.urbana.connect.application.payment;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BriefingLinkRequestDetectorTest {
    @Test
    void recognizesExplicitRequestsForTheBriefingLocator() {
        assertThat(BriefingLinkRequestDetector.matches("Qual é o link do briefing?")).isTrue();
        assertThat(BriefingLinkRequestDetector.matches("Pode reenviar o link do briefing?")).isTrue();
        assertThat(BriefingLinkRequestDetector.matches("Perdi o link do briefing")).isTrue();
        assertThat(BriefingLinkRequestDetector.matches("Como acesso o briefing?")).isTrue();
        assertThat(BriefingLinkRequestDetector.matches("Manda o questionário de novo")).isTrue();
    }

    @Test
    void ignoresUnrelatedOrNegativeMessages() {
        assertThat(BriefingLinkRequestDetector.matches("Qual é o preço do Decor?")).isFalse();
        assertThat(BriefingLinkRequestDetector.matches("Não quero o link do briefing")).isFalse();
        assertThat(BriefingLinkRequestDetector.matches("Não preciso do briefing agora")).isFalse();
        assertThat(BriefingLinkRequestDetector.matches(null)).isFalse();
    }
}
