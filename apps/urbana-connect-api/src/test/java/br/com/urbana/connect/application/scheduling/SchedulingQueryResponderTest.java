package br.com.urbana.connect.application.scheduling;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulingQueryResponderTest {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final String BOOKING = "https://calendar.app.google/fixture-booking";
    private static final String OTHER_BOOKING = "https://calendar.app.google/fixture-quarto-booking";

    @Test
    void greetingBeforeGenericRequestKeepsAllConfirmedUnits() {
        var units = List.of(view("one", "Sala 1", "HANDOFF_READY", BOOKING, NOW, null),
                view("two", "Sala 2", "HANDOFF_READY", OTHER_BOOKING, NOW, null));
        for (String query : List.of("Bom dia, pode mandar o link da agenda?",
                "Boa tarde! Pode enviar o link da agenda?", "Olá, tudo bem? Link da agenda?")) {
            assertThat(SchedulingQueryResponder.respond(units, query).channelMessage())
                    .as(query).contains(BOOKING, OTHER_BOOKING);
            assertThat(SchedulingQueryResponder.confirmedLinks(units, query))
                    .extracting(SchedulingQueryResponder.ConfirmedLink::bookingUrl)
                    .containsExactlyInAnyOrder(BOOKING, OTHER_BOOKING);
        }
    }

    @Test
    void greetingNeverErasesUnknownNamesOrConflicts() {
        var units = List.of(view("one", "Sala", "HANDOFF_READY", BOOKING, NOW, null));
        for (String query : List.of("Bom dia, link da agenda da Sala A?",
                "Oi, tudo bem? Me manda o link da agenda da Sala 1?",
                "Bom dia Varanda, link da agenda?", "Link da agenda da Sala Bom Dia?",
                "Oi, Sala A, link da agenda da Sala?", "Sala A link da agenda?", "Sala O link da agenda?",
                "Link da agenda da Sala Oi?")) {
            assertThat(SchedulingQueryResponder.confirmedLinks(units, query)).as(query).isEmpty();
            assertThat(SchedulingQueryResponder.respond(units, query).channelMessage())
                    .as(query).isEqualTo(SchedulingQueryResponder.NO_HANDOFF_MESSAGE);
        }
    }

    @Test
    void letterIdentifiersRequireTheCompleteEnvironmentInBothOutputs() {
        for (String name : List.of("Sala A", "Sala E", "Sala O", "Sala B", "Sala de jantar A")) {
            var base = view("base", name.substring(0, name.length() - 2), "HANDOFF_READY", BOOKING, NOW, null);
            var units = List.of(base, view("letter", name, "HANDOFF_READY", OTHER_BOOKING, NOW, null));
            String query = "Me envie o link da agenda da " + name + ", por favor";
            assertThat(SchedulingQueryResponder.confirmedLinks(List.of(base), query)).as(name).isEmpty();
            assertThat(SchedulingQueryResponder.respond(List.of(base), query).channelMessage())
                    .isEqualTo(SchedulingQueryResponder.NO_HANDOFF_MESSAGE);
            assertThat(SchedulingQueryResponder.confirmedLinks(units, query))
                    .extracting(SchedulingQueryResponder.ConfirmedLink::bookingUrl).containsExactly(OTHER_BOOKING);
            assertThat(SchedulingQueryResponder.respond(units, query).channelMessage())
                    .contains(OTHER_BOOKING).doesNotContain(BOOKING);
            String exact = "Link da agenda da " + base.environmentName();
            assertThat(SchedulingQueryResponder.confirmedLinks(units, exact))
                    .extracting(SchedulingQueryResponder.ConfirmedLink::bookingUrl).containsExactly(BOOKING);
            for (String conflict : List.of("Sala B, " + query + " da Sala A", query + " ou Sala C")) {
                assertThat(SchedulingQueryResponder.confirmedLinks(units, conflict)).isEmpty();
                assertThat(SchedulingQueryResponder.respond(units, conflict).channelMessage())
                        .isEqualTo(SchedulingQueryResponder.NO_HANDOFF_MESSAGE);
            }
        }
    }

    @Test
    void wholeQueryRejectsUnknownTargetsAndConflictsEvenWithKnownService() {
        var units = List.of(view("one", "Sala 1", "HANDOFF_READY", BOOKING, NOW, null),
                view("two", "Sala 2", "HANDOFF_READY", OTHER_BOOKING, NOW, null));
        for (String query : List.of("Sala 2, envie o link da agenda da Sala 1",
                "Sobre a Sala 10, pode reenviar o link da agenda?",
                "Varanda, pode reenviar o link da agenda do Decor Interiores?",
                "Sala 1 ou Sala 2, pode reenviar o link da agenda?",
                "Pode reenviar o link da agenda? Escritório B")) {
            assertThat(SchedulingQueryResponder.respond(units, query).channelMessage())
                    .as(query).isEqualTo(SchedulingQueryResponder.NO_HANDOFF_MESSAGE);
            assertThat(SchedulingQueryResponder.confirmedLinks(units, query)).as(query).isEmpty();
        }
    }

    @Test
    void wholeQueryPreservesGenericStatusAndExplicitServiceScope() {
        var units = List.of(view("one", "Sala 1", "HANDOFF_READY", BOOKING, NOW, null),
                new SchedulingHandoffService.SchedulingHandoffView(
                        "other", "brief", 1, "charge", "two", "DECOR_EXPRESS", "Decor Express",
                        "Sala 2", OTHER_BOOKING, "HANDOFF_READY", NOW, NOW, NOW, null, NOW, 1, true));
        for (String query : List.of("A agenda já está liberada?", "O link da agenda já chegou?",
                "Pode mandar o link do agendamento para mim, por favor?")) {
            assertThat(SchedulingQueryResponder.respond(units, query).channelMessage())
                    .as(query).contains(BOOKING, OTHER_BOOKING);
            assertThat(SchedulingQueryResponder.confirmedLinks(units, query)).as(query).hasSize(2);
        }
        for (String query : List.of("Decor Interiores, pode reenviar o link da agenda?",
                "Me envie o link da agenda do Decor Interiores")) {
            assertThat(SchedulingQueryResponder.respond(units, query).channelMessage())
                    .as(query).contains(BOOKING).doesNotContain(OTHER_BOOKING);
            assertThat(SchedulingQueryResponder.confirmedLinks(units, query))
                    .extracting(SchedulingQueryResponder.ConfirmedLink::bookingUrl).containsExactly(BOOKING);
        }
    }

    @Test
    void leadingEnvironmentMissingHasNoSimulatorLink() {
        var first = view("one", "Sala 1", "HANDOFF_READY", BOOKING, NOW, null);
        assertThat(SchedulingQueryResponder.confirmedLinks(List.of(first),
                "Para a Sala 2, pode reenviar o link da agenda?")).isEmpty();
    }

    @Test
    void leadingEnvironmentRespectsNumbersCourtesyAndAmbiguity() {
        var first = view("one", "Sala 1", "HANDOFF_READY", BOOKING, NOW, null);
        var tenth = view("ten", "Sala 10", "HANDOFF_READY", OTHER_BOOKING, NOW, null);
        var units = List.of(first, tenth);
        for (String query : List.of("Para a Sala, pode reenviar o link da agenda?",
                "Para a Sala 2, pode reenviar o link da agenda?",
                "Para a Sala 1 ou Sala 10, pode reenviar o link da agenda?",
                "Para a Sala 1, envie o link da agenda da Sala 10")) {
            assertThat(SchedulingQueryResponder.respond(units, query).channelMessage())
                    .as(query).isEqualTo(SchedulingQueryResponder.NO_HANDOFF_MESSAGE);
            assertThat(SchedulingQueryResponder.confirmedLinks(units, query)).as(query).isEmpty();
        }
        String exact = "Por favor, para a Sala 10, pode reenviar o link da agenda?";
        assertThat(SchedulingQueryResponder.respond(units, exact).channelMessage())
                .contains(OTHER_BOOKING).doesNotContain(BOOKING);
        assertThat(SchedulingQueryResponder.confirmedLinks(units, exact))
                .extracting(SchedulingQueryResponder.ConfirmedLink::bookingUrl).containsExactly(OTHER_BOOKING);
        for (String query : List.of("Pode reenviar o link da agenda, por favor?",
                "Para o Decor Interiores, pode reenviar o link da agenda?")) {
            assertThat(SchedulingQueryResponder.respond(units, query).channelMessage())
                    .contains(BOOKING, OTHER_BOOKING);
            assertThat(SchedulingQueryResponder.confirmedLinks(units, query)).hasSize(2);
        }
    }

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
        var response = SchedulingQueryResponder.respond(List.of(
                view("unit-sala", "Sala", "HANDOFF_READY", BOOKING, NOW, null),
                view("unit-quarto", "Quarto", "QUEUED", OTHER_BOOKING, null, "RECIPIENT_UNAVAILABLE")));

        assertThat(response.channelMessage())
                .contains("Decor Interiores (Sala)", BOOKING, "já foi encaminhado")
                .contains("Decor Interiores (Quarto)", "ainda não foi enviado", "número", "arquiteta")
                .doesNotContain(OTHER_BOOKING);
        assertThat(response.storedMessage())
                .doesNotContain(BOOKING, OTHER_BOOKING, "https://");
    }

    @Test
    void unitScopedQueryReturnsOnlyTheRequestedPendingUnitAndNeverAnotherLink() {
        List<SchedulingHandoffService.SchedulingHandoffView> handoffs = List.of(
                view("unit-sala", "Sala", "HANDOFF_READY", BOOKING, NOW, null),
                view("unit-quarto", "Quarto", "QUEUED", OTHER_BOOKING, null, "RECIPIENT_UNAVAILABLE"));

        var response = SchedulingQueryResponder.respond(handoffs, "Qual o link da agenda do Quarto?");

        assertThat(response.channelMessage())
                .contains("Decor Interiores (Quarto)", "ainda não foi enviado", "número", "arquiteta")
                .doesNotContain("Decor Interiores (Sala)", BOOKING, OTHER_BOOKING, "já foi encaminhado");
        assertThat(response.storedMessage())
                .doesNotContain(BOOKING, OTHER_BOOKING, "https://", "Decor Interiores (Sala)");
        assertThat(SchedulingQueryResponder.confirmedLinks(handoffs, "Qual o link da agenda do Quarto?"))
                .isEmpty();
    }

    @Test
    void multiWordEnvironmentRequiresFullQualifierAndAmbiguityNeverReturnsALink() {
        String estar = "https://calendar.app.google/fixture-sala-estar";
        String jantar = "https://calendar.app.google/fixture-sala-jantar";
        var estarReady = view("unit-estar", "Sala de estar", "HANDOFF_READY", estar, NOW, null,
                1, NOW.minusSeconds(120));
        var jantarPending = view("unit-jantar", "Sala de jantar", "QUEUED", jantar, null,
                "RECIPIENT_UNAVAILABLE", 1, NOW.minusSeconds(60));

        var jantarResponse = SchedulingQueryResponder.respond(
                List.of(estarReady, jantarPending), "Me envie o link da agenda da sala de jantar");
        assertThat(jantarResponse.channelMessage())
                .contains("Decor Interiores (Sala de jantar)", "ainda não foi enviado", "número")
                .doesNotContain("Sala de estar", estar, jantar, "já foi encaminhado");
        assertThat(jantarResponse.storedMessage())
                .doesNotContain("Sala de estar", estar, jantar, "https://");
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(estarReady, jantarPending),
                "Me envie o link da agenda da sala de jantar")).isEmpty();

        var estarResponse = SchedulingQueryResponder.respond(
                List.of(estarReady, jantarPending), "Me envie o link da agenda da sala de estar");
        assertThat(estarResponse.channelMessage())
                .contains("Decor Interiores (Sala de estar)", estar, "já foi encaminhado")
                .doesNotContain("Sala de jantar", jantar);
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(estarReady, jantarPending),
                "Me envie o link da agenda da sala de estar"))
                .containsExactly(new SchedulingQueryResponder.ConfirmedLink(
                        "Decor Interiores (Sala de estar)", estar));

        var missingJantar = SchedulingQueryResponder.respond(
                List.of(estarReady), "Me envie o link da agenda da sala de jantar");
        assertThat(missingJantar.channelMessage())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain("Sala de estar", estar, jantar, "já foi encaminhado");
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(estarReady), "Me envie o link da agenda da sala de jantar")).isEmpty();

        var ambiguousSala = SchedulingQueryResponder.respond(
                List.of(estarReady, jantarPending), "Me envie o link da agenda da sala");
        assertThat(ambiguousSala.channelMessage())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain("Sala de estar", "Sala de jantar", estar, jantar, "já foi encaminhado");
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(estarReady, jantarPending),
                "Me envie o link da agenda da sala")).isEmpty();
    }

    @Test
    void exactShortEnvironmentNameDoesNotAnswerForLongerQualifierAndPolitenessStillMatches() {
        var sala = view("unit-sala", "Sala", "HANDOFF_READY", BOOKING, NOW, null, 1,
                NOW.minusSeconds(60));

        var longer = SchedulingQueryResponder.respond(
                List.of(sala), "Me envie o link da agenda da sala de jantar");
        assertThat(longer.channelMessage())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain(BOOKING, "Decor Interiores (Sala)", "já foi encaminhado");
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(sala), "Me envie o link da agenda da sala de jantar")).isEmpty();

        var exact = SchedulingQueryResponder.respond(
                List.of(sala), "Me envie o link da agenda da Sala, por favor");
        assertThat(exact.channelMessage())
                .contains("Decor Interiores (Sala)", BOOKING, "já foi encaminhado");
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(sala), "Me envie o link da agenda da Sala, por favor"))
                .containsExactly(new SchedulingQueryResponder.ConfirmedLink(
                        "Decor Interiores (Sala)", BOOKING));
    }

    @Test
    void numberedEnvironmentsPreserveNumericTokensAndNeverShareLinks() {
        String sala1Link = "https://calendar.app.google/fixture-sala-primeira";
        String sala2Link = "https://calendar.app.google/fixture-sala-segunda";
        String sala10Link = "https://calendar.app.google/fixture-sala-decima";
        var sala1 = view("unit-sala-1", "Sala 1", "HANDOFF_READY", sala1Link, NOW, null);
        var sala2 = view("unit-sala-2", "Sala 2", "HANDOFF_READY", sala2Link, NOW, null);
        var sala10 = view("unit-sala-10", "Sala 10", "HANDOFF_READY", sala10Link, NOW, null);

        var missingSala2 = SchedulingQueryResponder.respond(
                List.of(sala1), "Me envie o link da agenda da Sala 2");
        assertThat(missingSala2.channelMessage())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain("Decor Interiores (Sala 1)", sala1Link, "já foi encaminhado");
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(sala1), "Me envie o link da agenda da Sala 2")).isEmpty();

        var exactSala2 = SchedulingQueryResponder.respond(
                List.of(sala1, sala2), "Me envie o link da agenda da Sala 2");
        assertThat(exactSala2.channelMessage())
                .contains("Decor Interiores (Sala 2)", sala2Link, "já foi encaminhado")
                .doesNotContain("Decor Interiores (Sala 1)", sala1Link);
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(sala1, sala2), "Me envie o link da agenda da Sala 2"))
                .containsExactly(new SchedulingQueryResponder.ConfirmedLink(
                        "Decor Interiores (Sala 2)", sala2Link));

        var missingSala10 = SchedulingQueryResponder.respond(
                List.of(sala1), "Me envie o link da agenda da Sala 10");
        assertThat(missingSala10.channelMessage())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain("Decor Interiores (Sala 1)", sala1Link, "já foi encaminhado");
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(sala1), "Me envie o link da agenda da Sala 10")).isEmpty();

        var exactSala10 = SchedulingQueryResponder.respond(
                List.of(sala1, sala10), "Me envie o link da agenda da Sala 10");
        assertThat(exactSala10.channelMessage())
                .contains("Decor Interiores (Sala 10)", sala10Link, "já foi encaminhado")
                .doesNotContain("Decor Interiores (Sala 1)", sala1Link);
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(sala1, sala10), "Me envie o link da agenda da Sala 10"))
                .containsExactly(new SchedulingQueryResponder.ConfirmedLink(
                        "Decor Interiores (Sala 10)", sala10Link));

        var generic = SchedulingQueryResponder.respond(
                List.of(sala1, sala2), "Pode reenviar o link da agenda?");
        assertThat(generic.channelMessage())
                .contains("Decor Interiores (Sala 1)", sala1Link)
                .contains("Decor Interiores (Sala 2)", sala2Link);
        assertThat(SchedulingQueryResponder.confirmedLinks(
                List.of(sala1, sala2), "Pode reenviar o link da agenda?"))
                .containsExactly(
                        new SchedulingQueryResponder.ConfirmedLink(
                                "Decor Interiores (Sala 1)", sala1Link),
                        new SchedulingQueryResponder.ConfirmedLink(
                                "Decor Interiores (Sala 2)", sala2Link));
    }

    @Test
    void compoundEnvironmentWithRequestWordIsNeverTruncatedToQuarto() {
        var quarto = view("unit-quarto", "Quarto", "HANDOFF_READY", BOOKING, NOW, null);

        for (String query : List.of("Me envie o link da agenda do Quarto de serviço",
                "Me envie o link da agenda do Quarto Novo")) {
            var response = SchedulingQueryResponder.respond(List.of(quarto), query);
            assertThat(response.channelMessage()).as(query)
                    .isEqualTo(SchedulingQueryResponder.NO_HANDOFF_MESSAGE)
                    .doesNotContain(BOOKING, "Decor Interiores (Quarto)");
            assertThat(SchedulingQueryResponder.confirmedLinks(List.of(quarto), query))
                    .as(query).isEmpty();
        }

        String servicoLink = "https://calendar.app.google/fixture-quarto-servico";
        String novoLink = "https://calendar.app.google/fixture-quarto-novo";
        var servico = view("unit-servico", "Quarto de serviço", "HANDOFF_READY",
                servicoLink, NOW, null);
        var novo = view("unit-novo", "Quarto Novo", "HANDOFF_READY", novoLink, NOW, null);
        List<SchedulingHandoffService.SchedulingHandoffView> units = List.of(quarto, servico, novo);

        var exactQuarto = SchedulingQueryResponder.respond(units,
                "Me envie o link da agenda do Quarto");
        assertThat(exactQuarto.channelMessage())
                .contains("Decor Interiores (Quarto)", BOOKING)
                .doesNotContain(servicoLink, novoLink, "Quarto de serviço", "Quarto Novo");
        assertThat(SchedulingQueryResponder.confirmedLinks(units,
                "Me envie o link da agenda do Quarto"))
                .containsExactly(new SchedulingQueryResponder.ConfirmedLink(
                        "Decor Interiores (Quarto)", BOOKING));

        var exactServico = SchedulingQueryResponder.respond(units,
                "Me envie o link da agenda do Quarto de serviço");
        assertThat(exactServico.channelMessage())
                .contains("Decor Interiores (Quarto de serviço)", servicoLink)
                .doesNotContain(BOOKING, novoLink, "Decor Interiores (Quarto)");
        assertThat(SchedulingQueryResponder.confirmedLinks(units,
                "Me envie o link da agenda do Quarto de serviço"))
                .containsExactly(new SchedulingQueryResponder.ConfirmedLink(
                        "Decor Interiores (Quarto de serviço)", servicoLink));

        var exactNovo = SchedulingQueryResponder.respond(units,
                "Me envie o link da agenda do Quarto Novo");
        assertThat(exactNovo.channelMessage())
                .contains("Decor Interiores (Quarto Novo)", novoLink)
                .doesNotContain(BOOKING, servicoLink, "Decor Interiores (Quarto)");
        assertThat(SchedulingQueryResponder.confirmedLinks(units,
                "Me envie o link da agenda do Quarto Novo"))
                .containsExactly(new SchedulingQueryResponder.ConfirmedLink(
                        "Decor Interiores (Quarto Novo)", novoLink));
    }

    @Test
    void namedUnitWithoutAHandoffNeverFallsBackToAnotherUnitsLink() {
        List<SchedulingHandoffService.SchedulingHandoffView> handoffs = List.of(
                view("unit-sala", "Sala", "HANDOFF_READY", BOOKING, NOW, null));

        var response = SchedulingQueryResponder.respond(handoffs, "Qual o link da agenda do Quarto?");

        assertThat(response.channelMessage())
                .contains("Ainda não há link da agenda confirmado")
                .doesNotContain(BOOKING, "https://", "Decor Interiores (Sala)", "já foi encaminhado");
        assertThat(SchedulingQueryResponder.confirmedLinks(handoffs, "Qual o link da agenda do Quarto?"))
                .isEmpty();
    }

    @Test
    void latestHandoffRevisionIsSharedByTheChannelAnswerAndSimulatorLinks() {
        List<SchedulingHandoffService.SchedulingHandoffView> pendingLatest = List.of(
                view("unit-sala", "Sala", "HANDOFF_READY", BOOKING, NOW, null, 1, NOW),
                view("unit-sala", "Sala", "QUEUED", OTHER_BOOKING, null, "RECIPIENT_UNAVAILABLE",
                        2, NOW));
        List<SchedulingHandoffService.SchedulingHandoffView> pendingLatestReversed = List.of(
                pendingLatest.get(1), pendingLatest.get(0));

        for (List<SchedulingHandoffService.SchedulingHandoffView> handoffs :
                List.of(pendingLatest, pendingLatestReversed)) {
            var response = SchedulingQueryResponder.respond(
                    handoffs, "Pode reenviar o link da agenda?");
            assertThat(response.channelMessage())
                    .contains("Decor Interiores (Sala)", "ainda não foi enviado")
                    .doesNotContain(BOOKING, OTHER_BOOKING, "já foi encaminhado");
            assertThat(SchedulingQueryResponder.confirmedLinks(
                    handoffs, "Pode reenviar o link da agenda?")).isEmpty();
        }

        List<SchedulingHandoffService.SchedulingHandoffView> readyLatest = List.of(
                view("unit-sala", "Sala", "HANDOFF_READY", BOOKING, NOW, null, 1, NOW),
                view("unit-sala", "Sala", "HANDOFF_READY", OTHER_BOOKING, NOW, null, 2, NOW));

        var response = SchedulingQueryResponder.respond(
                readyLatest, "Pode reenviar o link da agenda?");
        assertThat(response.channelMessage())
                .contains("Decor Interiores (Sala)", OTHER_BOOKING, "já foi encaminhado")
                .doesNotContain(BOOKING);
        assertThat(response.storedMessage()).doesNotContain(OTHER_BOOKING, BOOKING, "https://");
        assertThat(SchedulingQueryResponder.confirmedLinks(
                readyLatest, "Pode reenviar o link da agenda?"))
                .containsExactly(new SchedulingQueryResponder.ConfirmedLink(
                        "Decor Interiores (Sala)", OTHER_BOOKING));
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
        return view(unit, environment, status, bookingUrl, sentAt, blockedReason, 1,
                NOW.minusSeconds(60));
    }

    private static SchedulingHandoffService.SchedulingHandoffView view(
            String unit, String environment, String status, String bookingUrl,
            Instant sentAt, String blockedReason, long revision, Instant queuedAt) {
        boolean ready = "HANDOFF_READY".equals(status);
        return new SchedulingHandoffService.SchedulingHandoffView(
                "handoff-" + unit + "-r" + revision, "briefing-" + unit, revision,
                "charge-" + unit, unit, "DECOR_INTERIORES", "Decor Interiores", environment,
                bookingUrl, status, queuedAt, sentAt, ready ? sentAt : null, blockedReason,
                NOW.minusSeconds(30), 1, ready);
    }
}
