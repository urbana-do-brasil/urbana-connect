package br.com.urbana.connect.application.scheduling;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulingQueryDetectorTest {
    @Test
    void recognizesSchedulingQuestionsAndLinkRequests() {
        assertThat(SchedulingQueryDetector.matches("Qual é o link da agenda?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("Pode mandar o link do agendamento?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("Pode reenviar o link da agenda?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("A agenda já está liberada?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("Qual o status da agenda?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("Pode mandar a agenda?")).isTrue();
        assertThat(SchedulingQueryDetector.matches("O link da agenda já chegou?")).isTrue();
    }

    @Test
    void keepsGeneralServiceHoursAndPrePurchaseTimingWithTheAgent() {
        assertThat(SchedulingQueryDetector.matches("Qual o horário de atendimento?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Qual o horário de funcionamento?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Que horas vocês atendem?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Quando posso agendar?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Como faço para agendar?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Quando posso escolher o horário?")).isFalse();
        assertThat(SchedulingQueryDetector.matches("Quero agendar")).isFalse();
    }

    @Test
    void keepsMessagesWithPurchaseOrHumanTransferIntentWithTheAgent() {
        assertThat(SchedulingQueryDetector.matches(
                "Quero comprar o Decor e receber o link da agenda?")).isFalse();
        assertThat(SchedulingQueryDetector.matches(
                "Quero contratar outro ambiente e ver a agenda.")).isFalse();
        assertThat(SchedulingQueryDetector.matches(
                "Vou pagar agora e quero o link da agenda.")).isFalse();
        assertThat(SchedulingQueryDetector.matches(
                "Quero falar com a arquiteta e saber o link da agenda.")).isFalse();
        assertThat(SchedulingQueryDetector.matches(
                "Me transfere para a arquiteta e manda a agenda.")).isFalse();
        assertThat(SchedulingQueryDetector.matches(
                "Quero uma pessoa para me mandar o link da agenda.")).isFalse();
        assertThat(SchedulingQueryDetector.matches(
                "Chama a arquiteta e me manda a agenda.")).isFalse();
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
