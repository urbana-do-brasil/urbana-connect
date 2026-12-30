package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.minorsconsent.MinorConsentGateService;
import br.com.urbana.connect.application.notice.NoticePreferenceService;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.application.reception.tools.DomainToolInvocationUseCase;
import br.com.urbana.connect.application.reception.tools.StatefulDomainToolService;
import br.com.urbana.connect.application.reception.tools.ToolExecutionContext;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentRequest;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentAcceptanceGateway;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentRequestGateway;
import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLease;
import br.com.urbana.connect.domain.reception.model.ActiveTurnLeaseStatus;
import br.com.urbana.connect.domain.reception.model.AgentSessionLink;
import br.com.urbana.connect.domain.reception.model.AgentUsage;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.DomainToolInvocation;
import br.com.urbana.connect.domain.reception.model.DomainToolInvocationStatus;
import br.com.urbana.connect.domain.reception.model.DomainToolName;
import br.com.urbana.connect.domain.reception.model.FactConfidence;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.model.ReceptionTurn;
import br.com.urbana.connect.domain.reception.model.ReceptionTurnStatus;
import br.com.urbana.connect.domain.reception.model.SessionLinkStatus;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.AgentSessionLinkGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.DomainToolInvocationGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTurnGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway.HermesSessionsException;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regressão cruzada #115 + #116 + #117 na base integrada. Exercita a entrada
 * real do orquestrador e os serviços reais de termos, avisos, perfil e
 * reconciliação com gateways locais controlados.
 */
class RegressaoSessaoCompraTest {
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final String CONTACT = "poc:regressao-115";
    private static final String CONVERSATION = "conversation-regressao-115";
    private static final String UNIT = "unit-regressao-115";
    private static final String LOST_SESSION = "session-lost-115";
    private static final String REPLACEMENT_SESSION = "session-replacement-115";

    @Test
    void recoversLostSessionWithTermsAndSingleNoticeOfferWithoutAcceptingOnRepeatedEvent() {
        Scenario s = new Scenario();
        s.conversations.value = baseConversation(s.clock);
        s.links.active = AgentSessionLink.active(CONTACT, LOST_SESSION, NOW);
        String termsUrl = s.policy.termsUrl("DECOR_INTERIORES");
        s.sessions.createdSession = REPLACEMENT_SESSION;
        s.sessions.enqueueSnapshots(REPLACEMENT_SESSION,
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-before", List.of()));
        s.sessions.chatActions.put(LOST_SESSION, (sessionId, request) -> {
            throw HermesSessionsException.fromStatus(404, "session missing");
        });
        s.sessions.chatActions.put(REPLACEMENT_SESSION, (sessionId, request) -> {
            if (s.conversations.value.termsStatus() == TermsStatus.NOT_PRESENTED) {
                s.invokeToolDuringChat(sessionId, "event-terms-115", DomainToolName.PREPARE_TERMS,
                        Map.of("serviceType", "DECOR_INTERIORES"));
                return s.chatResult(sessionId,
                        "Leia os termos em " + termsUrl + " e responda Aceito. "
                                + "Se quiser receber avisos, envie AVISOS SIM ou AVISOS NÃO.");
            }
            return s.chatResult(sessionId, "Termos aceitos.");
        });

        s.clock.advanceSeconds(2);
        // O texto parece aceite, mas os termos ainda não tinham sido apresentados
        // antes deste turno: o turno de apresentação não pode aceitar por engano.
        ReceptionOrchestrator.TurnReceipt first = s.process("event-terms-115", "Aceito os termos");

        assertThat(first.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(first.output().message())
                .contains("Leia os termos em " + termsUrl, "responda Aceito", NoticePreferenceService.OFFER_TEXT)
                .containsOnlyOnce("AVISOS SIM").containsOnlyOnce("AVISOS NÃO")
                .doesNotContain("Se quiser receber avisos");
        assertThat(s.sessions.chatSessions).containsExactly(LOST_SESSION, REPLACEMENT_SESSION);
        assertThat(s.links.active.hermesSessionId()).isEqualTo(REPLACEMENT_SESSION);
        assertThat(s.links.lastPreviousStatus).isEqualTo(SessionLinkStatus.LOST);
        assertThat(s.links.lastExpectedSessionId).isEqualTo(LOST_SESSION);
        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        assertThat(s.conversations.value.activeTermsConsentId()).isNotBlank();
        assertThat(s.conversations.value.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
        assertThat(s.audits.values).hasSize(1);
        String presentationId = s.conversations.value.activeTermsConsentId();
        assertThat(s.audits.findByPresentationId(presentationId)).hasValueSatisfying(audit -> {
            assertThat(audit.status()).isEqualTo(TermsConsentStatus.PRESENTED);
            assertThat(audit.acceptanceEventId()).isNull();
        });
        assertThat(s.preferences.values).hasSize(1);
        assertThat(s.preferences.offerCalls).isEqualTo(1);
        ReceptionMessage outbound = s.outboundMessages().getFirst();
        assertThat(s.preferences.find(CONTACT, UNIT)).hasValueSatisfying(preference -> {
            assertThat(preference.status()).isEqualTo(NoticePreferenceStatus.OFFERED);
            assertThat(preference.offerMessageId()).isEqualTo(outbound.id());
            assertThat(preference.termsPresentationId()).isEqualTo(presentationId);
        });

        s.clock.advanceSeconds(3);
        ReceptionOrchestrator.TurnReceipt repeated = s.process("event-terms-115", "Aceito os termos");

        assertThat(repeated.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        assertThat(s.sessions.chatSessions).containsExactly(LOST_SESSION, REPLACEMENT_SESSION);
        assertThat(s.outboundMessages()).hasSize(1);
        assertThat(s.audits.values).hasSize(1);
        assertThat(s.preferences.offerCalls).isEqualTo(1);
        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        assertThat(s.audits.findByPresentationId(presentationId)).hasValueSatisfying(audit -> {
            assertThat(audit.status()).isEqualTo(TermsConsentStatus.PRESENTED);
            assertThat(audit.acceptanceEventId()).isNull();
        });

        s.clock.advanceSeconds(3);
        ReceptionOrchestrator.TurnReceipt accepted = s.process("event-accept-115", "Aceito os termos");

        assertThat(accepted.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.ACCEPTED);
        assertThat(s.outboundMessages()).hasSize(2);
        assertThat(s.outboundMessages().getLast().text()).doesNotContain("AVISOS SIM", "AVISOS NÃO");
        assertThat(s.audits.values).hasSize(1);
        assertThat(s.audits.findByPresentationId(presentationId)).hasValueSatisfying(audit -> {
            assertThat(audit.status()).isEqualTo(TermsConsentStatus.ACCEPTED);
            assertThat(audit.acceptanceEventId()).isEqualTo("event-accept-115");
        });
        assertThat(s.preferences.offerCalls).isEqualTo(1);

        s.clock.advanceSeconds(3);
        ReceptionOrchestrator.TurnReceipt repeatedAcceptance = s.process(
                "event-accept-115", "Aceito os termos");

        assertThat(repeatedAcceptance.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        assertThat(s.outboundMessages()).hasSize(2);
        assertThat(s.audits.values).hasSize(1);
        assertThat(s.preferences.offerCalls).isEqualTo(1);
    }

    @Test
    void profileSkipAfterLostSessionIsAppliedWithoutBypassingTermsPaymentOrMinorConsent() {
        Scenario s = new Scenario();
        s.conversations.value = baseConversation(s.clock);
        s.links.active = AgentSessionLink.active(CONTACT, LOST_SESSION, NOW);
        s.sessions.createdSession = REPLACEMENT_SESSION;
        s.sessions.enqueueSnapshots(REPLACEMENT_SESSION,
                new HermesSessionsGateway.HermesHistorySnapshot("profile-before", List.of()));
        s.sessions.chatActions.put(LOST_SESSION, (sessionId, request) -> {
            throw HermesSessionsException.fromStatus(404, "session missing");
        });
        s.sessions.chatActions.put(REPLACEMENT_SESSION, (sessionId, request) -> {
            for (String factType : List.of("PRONOUN_PREFERENCE", "FIRST_TIME_HIRING", "OCCUPATION")) {
                s.invokeToolDuringChat(sessionId, "event-profile-115", DomainToolName.UPDATE_CUSTOMER_FACT,
                        Map.of("factType", factType, "value", "pular perfil", "confidence", "CONFIRMED"));
            }
            return s.chatResult(sessionId,
                    "Perfil atualizado. Ainda precisamos dos termos e do pagamento.");
        });

        s.clock.advanceSeconds(2);
        ReceptionOrchestrator.TurnReceipt receipt = s.process("event-profile-115", "pular perfil");

        assertThat(receipt.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(s.sessions.chatSessions).containsExactly(LOST_SESSION, REPLACEMENT_SESSION);
        assertThat(s.links.active.hermesSessionId()).isEqualTo(REPLACEMENT_SESSION);
        assertThat(s.links.lastPreviousStatus).isEqualTo(SessionLinkStatus.LOST);

        List<CustomerFact> facts = s.facts.findCurrentByContactId(CONTACT, s.clock.instant());
        assertThat(facts)
                .extracting(CustomerFact::type, CustomerFact::value, CustomerFact::confidence)
                .containsExactlyInAnyOrder(
                        tuple("PRONOUN_PREFERENCE", "NÃO INFORMADO", FactConfidence.CONFIRMED),
                        tuple("FIRST_TIME_HIRING", "NÃO INFORMADO", FactConfidence.CONFIRMED),
                        tuple("OCCUPATION", "NÃO INFORMADO", FactConfidence.CONFIRMED));
        assertThat(s.policy.missingIcpFields(facts, s.clock.instant())).isEmpty();

        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.NOT_PRESENTED);
        assertThat(s.conversations.value.activeTermsConsentId()).isNull();
        assertThat(s.conversations.value.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
        assertThat(s.audits.values).isEmpty();
        assertThat(s.preferences.values).isEmpty();

        assertThatThrownBy(() -> s.executeToolDirect("event-profile-115", DomainToolName.PREPARE_PAYMENT,
                Map.of("serviceType", "DECOR_INTERIORES", "method", "PIX")))
                .isInstanceOf(DomainToolInvocationUseCase.DomainRejectionException.class)
                .satisfies(failure -> assertThat(
                        ((DomainToolInvocationUseCase.DomainRejectionException) failure).code())
                        .isEqualTo("TERMS_NOT_ACCEPTED"));
        assertThat(s.conversations.value.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);

        FiscalDataService fiscalData = s.fiscalDataWithPendingMinorRequest();
        assertThatThrownBy(() -> fiscalData.requireReady(s.conversations.value))
                .isInstanceOf(MinorConsentException.class)
                .satisfies(failure -> assertThat(((MinorConsentException) failure).code())
                        .isEqualTo(MinorConsentException.Code.REQUIRED));
    }

    @Test
    void uncertainReplacementResultDoesNotRepeatDispatchOrPublishedEffects() {
        Scenario s = new Scenario();
        s.conversations.value = baseConversation(s.clock);
        s.links.active = AgentSessionLink.active(CONTACT, LOST_SESSION, NOW);
        String termsUrl = s.policy.termsUrl("DECOR_INTERIORES");
        s.sessions.createdSession = REPLACEMENT_SESSION;
        s.sessions.enqueueSnapshots(REPLACEMENT_SESSION,
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-before", List.of()),
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-after", List.of(
                        new HermesSessionsGateway.HermesHistoryMessage("user", "Aceito os termos"),
                        new HermesSessionsGateway.HermesHistoryMessage("assistant",
                                "Leia os termos em " + termsUrl + " e responda Aceito. "
                                        + "Se quiser receber avisos, envie AVISOS SIM ou AVISOS NÃO."))));
        s.sessions.chatActions.put(LOST_SESSION, (sessionId, request) -> {
            throw HermesSessionsException.fromStatus(404, "session missing");
        });
        s.sessions.chatActions.put(REPLACEMENT_SESSION, (sessionId, request) -> {
            s.invokeToolDuringChat(sessionId, "event-uncertain-115", DomainToolName.PREPARE_TERMS,
                    Map.of("serviceType", "DECOR_INTERIORES"));
            throw HermesSessionsException.ambiguous("timeout after dispatch");
        });

        s.clock.advanceSeconds(2);
        ReceptionOrchestrator.TurnReceipt uncertain = s.process("event-uncertain-115", "Aceito os termos");

        assertThat(uncertain.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
        assertThat(uncertain.output()).isNull();
        assertThat(s.sessions.chatSessions).containsExactly(LOST_SESSION, REPLACEMENT_SESSION);
        assertThat(s.links.active.hermesSessionId()).isEqualTo(REPLACEMENT_SESSION);
        assertThat(s.links.lastPreviousStatus).isEqualTo(SessionLinkStatus.LOST);
        ReceptionTurn pending = s.latestTurn();
        assertThat(pending.status()).isEqualTo(ReceptionTurnStatus.RECONCILING);
        assertThat(pending.hermesSessionId()).isEqualTo(REPLACEMENT_SESSION);
        assertThat(pending.historyCheckpoint()).isEqualTo("replacement-before|0");
        assertThat(s.outboundMessages()).isEmpty();
        assertThat(s.audits.values).isEmpty();
        assertThat(s.preferences.values).isEmpty();

        s.clock.advanceSeconds(2);
        ReceptionOrchestrator.TurnReceipt repeated = s.process("event-uncertain-115", "Aceito os termos");

        assertThat(repeated.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
        assertThat(repeated.output()).isNull();
        assertThat(s.sessions.chatSessions).containsExactly(LOST_SESSION, REPLACEMENT_SESSION);
        assertThat(s.outboundMessages()).isEmpty();
        assertThat(s.audits.values).isEmpty();
        assertThat(s.preferences.values).isEmpty();

        Optional<String> reconciled = s.reconciliation.reconcile(pending.id());

        assertThat(reconciled).isPresent();
        assertThat(reconciled.orElseThrow()).contains(termsUrl);
        assertThat(s.outboundMessages()).hasSize(1);
        assertThat(s.audits.values).hasSize(1);
        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        assertThat(s.conversations.value.activeTermsConsentId()).isNotBlank();
        assertThat(s.latestTurn().status()).isEqualTo(ReceptionTurnStatus.COMPLETED);
        String presentationId = s.conversations.value.activeTermsConsentId();
        assertThat(s.audits.findByPresentationId(presentationId)).hasValueSatisfying(audit ->
                assertThat(audit.status()).isEqualTo(TermsConsentStatus.PRESENTED));

        assertThat(s.reconciliation.reconcile(pending.id())).isEmpty();
        assertThat(s.outboundMessages()).hasSize(1);
        assertThat(s.audits.values).hasSize(1);
        assertThat(s.sessions.chatSessions).containsExactly(LOST_SESSION, REPLACEMENT_SESSION);

        s.clock.advanceSeconds(2);
        ReceptionOrchestrator.TurnReceipt afterReconciliation = s.process(
                "event-uncertain-115", "Aceito os termos");

        assertThat(afterReconciliation.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        assertThat(afterReconciliation.output()).isNotNull();
        assertThat(afterReconciliation.output().message()).isEqualTo(reconciled.orElseThrow());
        assertThat(s.outboundMessages()).hasSize(1);
        assertThat(s.audits.values).hasSize(1);
        assertThat(s.sessions.chatSessions).containsExactly(LOST_SESSION, REPLACEMENT_SESSION);
        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
    }

    @Test
    void reconciledTermsAfterLostSessionCarryOneCanonicalNoticeOfferAndRecordIt() {
        Scenario s = new Scenario();
        s.conversations.value = baseConversation(s.clock);
        s.links.active = AgentSessionLink.active(CONTACT, LOST_SESSION, NOW);
        String termsUrl = s.policy.termsUrl("DECOR_INTERIORES");
        s.sessions.createdSession = REPLACEMENT_SESSION;
        s.sessions.enqueueSnapshots(REPLACEMENT_SESSION,
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-before", List.of()),
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-after", List.of(
                        new HermesSessionsGateway.HermesHistoryMessage("user", "Aceito os termos"),
                        new HermesSessionsGateway.HermesHistoryMessage("assistant",
                                "Leia os termos em " + termsUrl + " e responda Aceito. "
                                        + "Se quiser receber avisos, envie AVISOS SIM ou AVISOS NÃO."))));
        s.sessions.chatActions.put(LOST_SESSION, (sessionId, request) -> {
            throw HermesSessionsException.fromStatus(404, "session missing");
        });
        s.sessions.chatActions.put(REPLACEMENT_SESSION, (sessionId, request) -> {
            s.invokeToolDuringChat(sessionId, "event-reconcile-terms-115", DomainToolName.PREPARE_TERMS,
                    Map.of("serviceType", "DECOR_INTERIORES"));
            throw HermesSessionsException.ambiguous("timeout after dispatch");
        });

        s.clock.advanceSeconds(2);
        ReceptionOrchestrator.TurnReceipt uncertain = s.process(
                "event-reconcile-terms-115", "Aceito os termos");
        assertThat(uncertain.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
        ReceptionTurn pending = s.latestTurn();

        Optional<String> reconciled = s.reconciliation.reconcile(pending.id());
        assertThat(reconciled).isPresent();
        String message = reconciled.orElseThrow();
        ReceptionMessage outbound = s.outboundMessages().getFirst();
        String presentationId = s.conversations.value.activeTermsConsentId();

        assertThat(s.reconciliation.reconcile(pending.id())).isEmpty();
        s.clock.advanceSeconds(2);
        assertThat(s.process("event-reconcile-terms-115", "Aceito os termos").status())
                .isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);

        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(message)
                .contains(termsUrl, "responda Aceito", NoticePreferenceService.OFFER_TEXT)
                .containsOnlyOnce("AVISOS SIM").containsOnlyOnce("AVISOS NÃO")
                .doesNotContain("Se quiser receber avisos");
        softly.assertThat(s.preferences.find(CONTACT, UNIT)).hasValueSatisfying(preference -> {
            softly.assertThat(preference.status()).isEqualTo(NoticePreferenceStatus.OFFERED);
            softly.assertThat(preference.offerMessageId()).isEqualTo(outbound.id());
            softly.assertThat(preference.termsPresentationId()).isEqualTo(presentationId);
        });
        softly.assertThat(s.preferences.offerCalls).isEqualTo(1);
        softly.assertThat(s.preferences.values).hasSize(1);
        softly.assertThat(s.outboundMessages()).hasSize(1);
        softly.assertThat(s.audits.values).hasSize(1);
        softly.assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        softly.assertAll();
    }

    @Test
    void laterNoticeChoiceAfterReconciledOfferIsRecordedOnceWithoutNewOffer() {
        Scenario s = new Scenario();
        s.conversations.value = baseConversation(s.clock);
        s.links.active = AgentSessionLink.active(CONTACT, LOST_SESSION, NOW);
        String termsUrl = s.policy.termsUrl("DECOR_INTERIORES");
        s.sessions.createdSession = REPLACEMENT_SESSION;
        s.sessions.enqueueSnapshots(REPLACEMENT_SESSION,
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-before", List.of()),
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-after", List.of(
                        new HermesSessionsGateway.HermesHistoryMessage("user", "Aceito os termos"),
                        new HermesSessionsGateway.HermesHistoryMessage("assistant",
                                "Leia os termos em " + termsUrl + " e responda Aceito. "
                                        + "Se quiser receber avisos, envie AVISOS SIM ou AVISOS NÃO."))));
        s.sessions.chatActions.put(LOST_SESSION, (sessionId, request) -> {
            throw HermesSessionsException.fromStatus(404, "session missing");
        });
        s.sessions.chatActions.put(REPLACEMENT_SESSION, (sessionId, request) -> {
            s.invokeToolDuringChat(sessionId, "event-reconcile-terms-115", DomainToolName.PREPARE_TERMS,
                    Map.of("serviceType", "DECOR_INTERIORES"));
            throw HermesSessionsException.ambiguous("timeout after dispatch");
        });
        s.clock.advanceSeconds(2);
        assertThat(s.process("event-reconcile-terms-115", "Aceito os termos").status())
                .isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
        ReceptionTurn pending = s.latestTurn();
        s.reconciliation.reconcile(pending.id()).orElseThrow();
        ReceptionMessage offeredOutbound = s.outboundMessages().getFirst();
        String presentationId = s.conversations.value.activeTermsConsentId();

        s.clock.advanceSeconds(2);
        ReceptionOrchestrator.TurnReceipt choice = s.process("event-notice-choice-115", "AVISOS SIM");

        assertThat(choice.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(choice.output().message()).contains("receberá os avisos opcionais");
        assertThat(s.preferences.find(CONTACT, UNIT)).hasValueSatisfying(preference -> {
            assertThat(preference.status()).isEqualTo(NoticePreferenceStatus.GRANTED);
            assertThat(preference.choiceEventId()).isEqualTo("event-notice-choice-115");
            assertThat(preference.offerMessageId()).isEqualTo(offeredOutbound.id());
            assertThat(preference.termsPresentationId()).isEqualTo(presentationId);
        });
        assertThat(s.outboundMessages()).hasSize(2);
        assertThat(s.outboundMessages().get(1).text()).isEqualTo(choice.output().message());
        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        assertThat(s.audits.values.values()).singleElement().satisfies(audit ->
                assertThat(audit.status()).isEqualTo(TermsConsentStatus.PRESENTED));
        assertThat(s.preferences.offerCalls).isEqualTo(1);
        assertThat(s.sessions.chatSessions).containsExactly(LOST_SESSION, REPLACEMENT_SESSION);

        s.clock.advanceSeconds(2);
        ReceptionOrchestrator.TurnReceipt repeated = s.process("event-notice-choice-115", "AVISOS SIM");

        assertThat(repeated.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.DUPLICATE);
        assertThat(s.outboundMessages()).hasSize(2);
        assertThat(s.preferences.offerCalls).isEqualTo(1);
    }

    @Test
    void offerPersistenceFailureDoesNotBecomeNoticeConsent() {
        Scenario s = new Scenario();
        s.conversations.value = baseConversation(s.clock);
        s.links.active = AgentSessionLink.active(CONTACT, LOST_SESSION, NOW);
        String termsUrl = s.policy.termsUrl("DECOR_INTERIORES");
        s.sessions.createdSession = REPLACEMENT_SESSION;
        s.sessions.enqueueSnapshots(REPLACEMENT_SESSION,
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-before", List.of()),
                new HermesSessionsGateway.HermesHistorySnapshot("replacement-after", List.of(
                        new HermesSessionsGateway.HermesHistoryMessage("user", "Aceito os termos"),
                        new HermesSessionsGateway.HermesHistoryMessage("assistant",
                                "Leia os termos em " + termsUrl + " e responda Aceito. "
                                        + "Se quiser receber avisos, envie AVISOS SIM ou AVISOS NÃO."))));
        s.sessions.chatActions.put(LOST_SESSION, (sessionId, request) -> {
            throw HermesSessionsException.fromStatus(404, "session missing");
        });
        s.sessions.chatActions.put(REPLACEMENT_SESSION, (sessionId, request) -> {
            if (s.conversations.value.termsStatus() == TermsStatus.NOT_PRESENTED) {
                s.invokeToolDuringChat(sessionId, "event-offer-fail-115", DomainToolName.PREPARE_TERMS,
                        Map.of("serviceType", "DECOR_INTERIORES"));
                throw HermesSessionsException.ambiguous("timeout after dispatch");
            }
            return s.chatResult(sessionId, "Sua escolha de avisos não foi registrada.");
        });
        s.preferences.failOffers = true;
        s.clock.advanceSeconds(2);
        assertThat(s.process("event-offer-fail-115", "Aceito os termos").status())
                .isEqualTo(ReceptionOrchestrator.TurnStatus.RECONCILING);
        ReceptionTurn pending = s.latestTurn();

        Optional<String> reconciled = s.reconciliation.reconcile(pending.id());

        assertThat(reconciled).isPresent();
        assertThat(reconciled.orElseThrow()).contains(termsUrl, NoticePreferenceService.OFFER_TEXT);
        String presentationId = s.conversations.value.activeTermsConsentId();
        assertThat(presentationId).isNotBlank();
        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        assertThat(s.conversations.value.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
        assertThat(s.audits.findByPresentationId(presentationId)).hasValueSatisfying(audit -> {
            assertThat(audit.status()).isEqualTo(TermsConsentStatus.PRESENTED);
            assertThat(audit.acceptanceEventId()).isNull();
        });
        assertThat(s.preferences.values).isEmpty();
        assertThat(s.preferences.offerCalls).isEqualTo(1);
        assertThat(s.reconciliation.reconcile(pending.id())).isEmpty();

        s.clock.advanceSeconds(2);
        ReceptionOrchestrator.TurnReceipt choice = s.process(
                "event-notice-choice-after-fail-115", "AVISOS SIM");

        assertThat(choice.status()).isEqualTo(ReceptionOrchestrator.TurnStatus.COMPLETED);
        assertThat(choice.output().message())
                .doesNotContain("receberá os avisos opcionais", "AVISOS SIM", termsUrl);
        assertThat(s.preferences.find(CONTACT, UNIT)).isEmpty();
        assertThat(s.preferences.values).isEmpty();
        assertThat(s.preferences.offerCalls).isEqualTo(1);
        assertThat(s.conversations.value.termsStatus()).isEqualTo(TermsStatus.PRESENTED);
        assertThat(s.audits.findByPresentationId(presentationId)).hasValueSatisfying(audit -> {
            assertThat(audit.status()).isEqualTo(TermsConsentStatus.PRESENTED);
            assertThat(audit.acceptanceEventId()).isNull();
        });
    }

    private static ReceptionConversation baseConversation(MutableClock clock) {
        return ReceptionConversation.start(CONVERSATION, CONTACT, clock.instant())
                .bindContractingUnit(UNIT, "sala", "env-event-115", clock.instant())
                .selectService("DECOR_INTERIORES", clock.instant());
    }

    private static final class Scenario {
        final MutableClock clock = new MutableClock(NOW);
        final CommercialPolicyService policy = TestTermsDocuments.service();
        final MemoryLinks links = new MemoryLinks();
        final MemoryConversation conversations = new MemoryConversation();
        final MemoryFacts facts = new MemoryFacts();
        final MemoryTranscript transcript = new MemoryTranscript();
        final MemoryTurns turns = new MemoryTurns();
        final MemoryAudits audits = new MemoryAudits();
        final MemoryInvocations invocations = new MemoryInvocations();
        final MemoryPreferences preferences = new MemoryPreferences();
        final NoticePreferenceService notices = new NoticePreferenceService(preferences, conversations);
        final TermsAcceptanceUseCase termsAcceptance = new TermsAcceptanceUseCase(
                audits, conversations, policy.termsPolicy());
        final StatefulDomainToolService tools;
        final ScriptedSessions sessions = new ScriptedSessions();
        final HermesSessionService hermes;
        final ReceptionOrchestrator orchestrator;
        final ReceptionTurnReconciliationService reconciliation;

        Scenario() {
            tools = new StatefulDomainToolService(policy, conversations, facts, transcript);
            tools.setTermsAcceptanceUseCase(termsAcceptance);
            hermes = new HermesSessionService(sessions, links, clock);
            orchestrator = new ReceptionOrchestrator(hermes, conversations, facts, transcript, turns,
                    policy, new ReceptionTurnCoordinator(), null, invocations, clock);
            orchestrator.setTermsAcceptanceUseCase(termsAcceptance);
            orchestrator.setNoticePreferenceService(notices);
            reconciliation = new ReceptionTurnReconciliationService(hermes, conversations, transcript,
                    turns, clock, new ReceptionTurnReconciliationService.Dependencies(
                            null, policy, termsAcceptance, invocations, notices));
        }

        ReceptionOrchestrator.TurnReceipt process(String eventId, String text) {
            return orchestrator.process(new InboundConversationEvent(eventId, CONTACT,
                    ReceptionMessageType.TEXT, text, clock.instant()));
        }

        ReceptionTurn latestTurn() {
            return turns.findLatestByContactId(CONTACT).orElseThrow();
        }

        List<ReceptionMessage> outboundMessages() {
            return transcript.findByConversationId(CONVERSATION).stream()
                    .filter(message -> message.direction() == ReceptionMessageDirection.OUTBOUND)
                    .toList();
        }

        void invokeToolDuringChat(String sessionId, String eventId, DomainToolName toolName,
                                  Map<String, Object> arguments) {
            ReceptionTurn current = latestTurn();
            ActiveTurnLease lease = new ActiveTurnLease(sessionId, current.id(), CONTACT, eventId,
                    ActiveTurnLeaseStatus.RUNNING, clock.instant(), clock.instant().plusSeconds(60),
                    null, 0, "claim-" + current.id(), List.of(eventId));
            Map<String, Object> result = tools.execute(toolName, CONTACT, arguments,
                    new ToolExecutionContext(lease, clock.instant()));
            int index = invocations.values.size();
            invocations.save(new DomainToolInvocation("invocation-115-" + index,
                    "key-115-" + index + "-" + toolName.wireName(), current.id(), sessionId, CONTACT,
                    toolName, "hash-115-" + index, DomainToolInvocationStatus.SUCCEEDED, "OK", result,
                    clock.instant(), clock.instant()));
        }

        Map<String, Object> executeToolDirect(String eventId, DomainToolName toolName,
                                              Map<String, Object> arguments) {
            ReceptionTurn current = latestTurn();
            String sessionId = links.active == null ? "session-direct-115" : links.active.hermesSessionId();
            ActiveTurnLease lease = new ActiveTurnLease(sessionId, current.id(), CONTACT, eventId,
                    ActiveTurnLeaseStatus.RUNNING, clock.instant(), clock.instant().plusSeconds(60),
                    null, 0, "claim-" + current.id(), List.of(eventId));
            return tools.execute(toolName, CONTACT, arguments, new ToolExecutionContext(lease, clock.instant()));
        }

        HermesSessionsGateway.HermesChatResult chatResult(String sessionId, String message) {
            return new HermesSessionsGateway.HermesChatResult(sessionId, sessionId, message,
                    AgentUsage.empty(), Map.of());
        }

        FiscalDataService fiscalDataWithPendingMinorRequest() {
            FiscalProfileGateway profiles = mock(FiscalProfileGateway.class);
            when(profiles.findByConversationId(CONVERSATION))
                    .thenReturn(Optional.of(mock(FiscalProfile.class)));
            AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
            FiscalDataService fiscalData = new FiscalDataService(profiles, asaas, conversations, clock);
            MinorConsentTerms terms = MinorConsentTerms.of("2026-12-29-regressao",
                    "Termo fictício de consentimento para teste local de regressão.");
            MinorConsentRequest request = MinorConsentRequest.open("minor-request-115", "token-hash-115",
                    CONVERSATION, CONTACT, UNIT, "DECOR_INTERIORES", "sala", 1L, terms,
                    clock.instant(), clock.instant().plusSeconds(86_400));
            MinorConsentAcceptanceGateway acceptances = mock(MinorConsentAcceptanceGateway.class);
            when(acceptances.findByContractingUnitIdAndOrderRevision(UNIT, 1L))
                    .thenReturn(Optional.empty());
            when(acceptances.findLatestByContractingUnitId(UNIT)).thenReturn(Optional.empty());
            BriefingRetentionGateway retentions = mock(BriefingRetentionGateway.class);
            when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty());
            MinorConsentGateService gate = new MinorConsentGateService(acceptances, retentions, () -> terms);
            MinorConsentRequestGateway requests = mock(MinorConsentRequestGateway.class);
            when(requests.findLatestByContractingUnitId(UNIT)).thenReturn(Optional.of(request));
            fiscalData.setMinorConsent(gate, requests);
            return fiscalData;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advanceSeconds(long seconds) {
            now = now.plus(Duration.ofSeconds(seconds));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final class ScriptedSessions implements HermesSessionsGateway {
        interface ChatAction {
            HermesChatResult chat(String sessionId, HermesChatRequest request);
        }

        final List<String> createContacts = new ArrayList<>();
        final List<String> chatSessions = new ArrayList<>();
        final List<String> snapshotSessions = new ArrayList<>();
        final Map<String, ChatAction> chatActions = new HashMap<>();
        private final Map<String, Deque<HermesHistorySnapshot>> snapshots = new HashMap<>();
        String createdSession = REPLACEMENT_SESSION;

        @Override
        public String createSession(String contactId) {
            createContacts.add(contactId);
            return createdSession;
        }

        @Override
        public HermesChatResult chat(String sessionId, HermesChatRequest request) {
            chatSessions.add(sessionId);
            ChatAction action = chatActions.get(sessionId);
            if (action == null) {
                throw new AssertionError("unexpected chat for session " + sessionId);
            }
            return action.chat(sessionId, request);
        }

        @Override
        public List<HermesHistoryMessage> history(String sessionId) {
            return List.of();
        }

        @Override
        public HermesHistorySnapshot historySnapshot(String sessionId) {
            snapshotSessions.add(sessionId);
            Deque<HermesHistorySnapshot> queue = snapshots.get(sessionId);
            if (queue == null || queue.isEmpty()) {
                return new HermesHistorySnapshot(null, List.of());
            }
            return queue.size() > 1 ? queue.removeFirst() : queue.peekFirst();
        }

        void enqueueSnapshots(String sessionId, HermesHistorySnapshot... values) {
            snapshots.put(sessionId, new ArrayDeque<>(List.of(values)));
        }
    }

    private static final class MemoryLinks implements AgentSessionLinkGateway {
        AgentSessionLink active;
        SessionLinkStatus lastPreviousStatus;
        String lastExpectedSessionId;
        private final List<AgentSessionLink> history = new ArrayList<>();

        @Override
        public Optional<AgentSessionLink> findActiveByContactId(String contactId) {
            return active != null && active.contactId().equals(contactId)
                    ? Optional.of(active) : Optional.empty();
        }

        @Override
        public Optional<AgentSessionLink> findBySessionId(String sessionId) {
            if (active != null && active.hermesSessionId().equals(sessionId)) {
                return Optional.of(active);
            }
            return history.stream().filter(link -> link.hermesSessionId().equals(sessionId))
                    .reduce((first, last) -> last);
        }

        @Override
        public AgentSessionLink createIfAbsent(AgentSessionLink link) {
            if (active == null) {
                active = link;
            }
            return active;
        }

        @Override
        public AgentSessionLink touchActive(String contactId, String expectedSessionId, Instant lastUsedAt) {
            if (active == null || !active.hermesSessionId().equals(expectedSessionId)) {
                throw new IllegalStateException("active session changed");
            }
            active = active.touch(lastUsedAt);
            return active;
        }

        @Override
        public AgentSessionLink replaceActive(String contactId, String expectedSessionId,
                                              AgentSessionLink replacement, SessionLinkStatus previousStatus) {
            if (active == null || !active.hermesSessionId().equals(expectedSessionId)) {
                throw new IllegalStateException("active session changed");
            }
            lastPreviousStatus = previousStatus;
            lastExpectedSessionId = expectedSessionId;
            history.add(previousStatus == SessionLinkStatus.LOST
                    ? active.markLost(replacement.lastUsedAt())
                    : active.replaceWith(replacement.hermesSessionId(), replacement.lastUsedAt()));
            active = replacement;
            return active;
        }
    }

    private static final class MemoryConversation implements ReceptionConversationGateway {
        ReceptionConversation value;

        @Override
        public Optional<ReceptionConversation> findByContactId(String contactId) {
            return value != null && value.contactId().equals(contactId)
                    ? Optional.of(value) : Optional.empty();
        }

        @Override
        public ReceptionConversation save(ReceptionConversation conversation) {
            value = conversation;
            return value;
        }
    }

    private static final class MemoryFacts implements CustomerFactGateway {
        final List<CustomerFact> values = new ArrayList<>();

        @Override
        public List<CustomerFact> findCurrentByContactId(String contactId, Instant at) {
            return values.stream()
                    .filter(fact -> fact.contactId().equals(contactId) && fact.isCurrentAt(at))
                    .toList();
        }

        @Override
        public List<CustomerFact> findByContactId(String contactId) {
            return values.stream().filter(fact -> fact.contactId().equals(contactId)).toList();
        }

        @Override
        public CustomerFact save(CustomerFact fact) {
            values.removeIf(existing -> existing.id().equals(fact.id()));
            values.add(fact);
            return fact;
        }
    }

    private static final class MemoryTranscript implements ReceptionTranscriptGateway {
        final List<ReceptionMessage> messages = new ArrayList<>();

        @Override
        public boolean appendIfAbsent(ReceptionMessage message) {
            if (findByEventId(message.eventId()).isPresent()) {
                return false;
            }
            messages.add(message);
            return true;
        }

        @Override
        public Optional<ReceptionMessage> findByEventId(String eventId) {
            return messages.stream().filter(message -> message.eventId().equals(eventId)).findFirst();
        }

        @Override
        public List<ReceptionMessage> findByConversationId(String conversationId) {
            return messages.stream().filter(message -> message.conversationId().equals(conversationId)).toList();
        }
    }

    private static final class MemoryTurns implements ReceptionTurnGateway {
        private final Map<String, ReceptionTurn> values = new LinkedHashMap<>();

        @Override
        public ReceptionTurn save(ReceptionTurn turn) {
            values.put(turn.id(), turn);
            return turn;
        }

        @Override
        public Optional<ReceptionTurn> findById(String turnId) {
            return Optional.ofNullable(values.get(turnId));
        }

        @Override
        public Optional<ReceptionTurn> findByInboundMessageId(String messageId) {
            return values.values().stream()
                    .filter(turn -> turn.inboundMessageIds().contains(messageId))
                    .findFirst();
        }

        @Override
        public Optional<ReceptionTurn> findLatestByContactId(String contactId) {
            return values.values().stream()
                    .filter(turn -> turn.contactId().equals(contactId))
                    .max(Comparator.comparing(ReceptionTurn::acceptedAt)
                            .thenComparing(ReceptionTurn::id));
        }
    }

    private static final class MemoryAudits implements TermsConsentAuditGateway {
        final Map<String, TermsConsentAudit> values = new LinkedHashMap<>();

        @Override
        public Optional<TermsConsentAudit> findByPresentationId(String presentationId) {
            return Optional.ofNullable(values.get(presentationId));
        }

        @Override
        public Optional<TermsConsentAudit> findPresented(String conversationId, String unitId) {
            return values.values().stream()
                    .filter(audit -> audit.conversationId().equals(conversationId)
                            && audit.contractingUnitId().equals(unitId)
                            && audit.status() == TermsConsentStatus.PRESENTED)
                    .findFirst();
        }

        @Override
        public TermsConsentAudit savePresentationIfAbsent(TermsConsentAudit audit) {
            return values.computeIfAbsent(audit.presentationId(), ignored -> audit);
        }

        @Override
        public TermsConsentAudit acceptIfPresented(String presentationId, String acceptanceEventId,
                                                   String acceptanceMessageId, String acceptanceTextExact,
                                                   long conversationVersion, Instant acceptedAt) {
            TermsConsentAudit current = values.get(presentationId);
            if (current == null) {
                throw new IllegalStateException("missing presentation");
            }
            TermsConsentAudit accepted = current.accept(acceptanceMessageId, acceptanceEventId,
                    acceptanceTextExact, acceptedAt, conversationVersion);
            values.put(presentationId, accepted);
            return accepted;
        }
    }

    private static final class MemoryInvocations implements DomainToolInvocationGateway {
        final List<DomainToolInvocation> values = new ArrayList<>();

        @Override
        public Optional<DomainToolInvocation> findByIdempotencyKey(String key) {
            return values.stream()
                    .filter(value -> value.idempotencyKey().equals(key))
                    .findFirst();
        }

        @Override
        public DomainToolInvocation save(DomainToolInvocation invocation) {
            values.removeIf(existing -> existing.id().equals(invocation.id()));
            values.add(invocation);
            return invocation;
        }

        @Override
        public List<DomainToolInvocation> findByTurnId(String turnId) {
            return values.stream().filter(value -> value.turnId().equals(turnId)).toList();
        }

        @Override
        public List<DomainToolInvocation> findByContactId(String contactId) {
            return values.stream().filter(value -> value.contactId().equals(contactId)).toList();
        }
    }

    private static final class MemoryPreferences implements NoticePreferenceGateway {
        final Map<String, NoticePreference> values = new LinkedHashMap<>();
        int offerCalls;
        boolean failOffers;

        @Override
        public Optional<NoticePreference> find(String contactId, String contractingUnitId) {
            return Optional.ofNullable(values.get(NoticePreference.idFor(contactId, contractingUnitId)));
        }

        @Override
        public NoticePreference offerIfAbsent(NoticePreference offer) {
            offerCalls++;
            if (failOffers) {
                throw new IllegalStateException("notice preference storage unavailable");
            }
            return values.computeIfAbsent(offer.id(), ignored -> offer);
        }

        @Override
        public Optional<NoticePreference> applyChoice(String id, long expectedVersion,
                                                      NoticePreference decision, Instant now) {
            NoticePreference current = values.get(id);
            if (current == null || current.version() != expectedVersion) {
                return Optional.empty();
            }
            values.put(id, decision);
            return Optional.of(decision);
        }
    }
}
