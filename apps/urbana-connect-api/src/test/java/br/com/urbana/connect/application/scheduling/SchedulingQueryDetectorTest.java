package br.com.urbana.connect.application.scheduling;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulingQueryDetectorTest {
    @Test
    void recognizesSchedulingQuestionsAndLinkRequests() {
        assertThat(SchedulingQueryDetector.matches("Qual é o link da agenda?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("Pode mandar o link do agendamento?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("Pode reenviar o link da agenda?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("Como faço para agendar?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("A agenda já está liberada?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("Quando posso escolher o horário?")).isTrue();
    }

    @Test
    void keepsBriefingRequestsAndUnrelatedQuestionsOutOfScheduling() {
        assertThat(SchedulingQueryDetector.matches(
                "Pode reenviar o link do briefing para eu preencher antes do agendamento?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Qual é o link do briefing?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Quanto tempo leva para ser atendida?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Qual é o preço do Decor?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Não quero o link da agenda")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Não preciso agendar agora")).isFalse();
        assertThat(SchedulingQueryDetector.matches(null)).isFalse();
    }

    @Test
    void distinguishesPositiveSentClaimsFromHonestPendingStatements() {
        assertThat(SchedulingQueryDetector.claimsLinkSent("Enviei o link da agenda para você.")).isTrue();
        assertThat(SchedulingQueryDetector.claimsLinkSent("O link do agendamento foi encaminhado.")).isTrue();
        assertThat(SchedulingQueryDetector.claimsLinkSent("O link da agenda ainda não foi enviado.")).isFalse();
        assertThat(SchedulingQueryDetector.claimsLinkSent("Não tenho confirmação do envio do link da agenda."))
                .isFalse();
        assertThat(SchedulingQueryDetector.claimsLinkSent("Enviei o link do briefing.")).isFalse();
    }
}
