package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NoticePreferenceServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final String CONTACT = "poc:ana";
    private static final String UNIT = "unit-sala";

    private NoticeTestSupport.InMemoryPreferenceGateway preferences;
    private NoticeTestSupport.InMemoryConversations conversations;
    private NoticeTestSupport.MutableClock clock;
    private NoticePreferenceService service;

    @BeforeEach
    void setUp() {
        preferences = new NoticeTestSupport.InMemoryPreferenceGateway();
        conversations = new NoticeTestSupport.InMemoryConversations();
        clock = new NoticeTestSupport.MutableClock(NOW);
        service = new NoticePreferenceService(preferences, conversations);
        conversations.put(conversation());
    }

    @Test
    void acceptingTermsDoesNotGrantNoticePermission() {
        ReceptionConversation accepted = conversation().presentTerms(NOW.plusSeconds(1))
                .activateTermsConsent("terms-1", NOW.plusSeconds(1))
                .acceptTerms(NOW.plusSeconds(2));
        conversations.put(accepted);

        assertThat(service.isGranted(CONTACT, UNIT)).isFalse();

        service.offer(CONTACT, UNIT, accepted.id(), "terms-1", "outbound-terms", NOW.plusSeconds(3));
        assertThat(service.isGranted(CONTACT, UNIT)).isFalse();

        service.recordChoice(CONTACT, UNIT, NoticePreferenceStatus.GRANTED, "message-yes",
                "event-yes", "AVISOS SIM", NOW.plusSeconds(4));
        assertThat(service.isGranted(CONTACT, UNIT)).isTrue();
    }

    @Test
    void withdrawalSupersedesGrantAndRequiresExplicitEvidence() {
        service.offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);
        service.recordChoice(CONTACT, UNIT, NoticePreferenceStatus.GRANTED, "message-yes",
                "event-yes", "AVISOS SIM", NOW.plusSeconds(1));

        service.recordChoice(CONTACT, UNIT, NoticePreferenceStatus.WITHDRAWN, "message-no",
                "event-no", "AVISOS NÃO", NOW.plusSeconds(2));

        assertThat(service.isGranted(CONTACT, UNIT)).isFalse();
        assertThat(service.find(CONTACT, UNIT).orElseThrow().isWithdrawn()).isTrue();

        assertThatThrownBy(() -> service.recordChoice(CONTACT, UNIT,
                NoticePreferenceStatus.GRANTED, " ", "event", "AVISOS SIM", NOW.plusSeconds(3)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRepeatedOfferNeverOverwritesADecision() {
        service.offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);
        service.recordChoice(CONTACT, UNIT, NoticePreferenceStatus.GRANTED, "message-yes",
                "event-yes", "AVISOS SIM", NOW.plusSeconds(1));

        NoticePreference current = service.offer(CONTACT, UNIT, "conv", "terms-2",
                "outbound-terms-2", NOW.plusSeconds(2));

        assertThat(current.status()).isEqualTo(NoticePreferenceStatus.GRANTED);
        assertThat(current.offerMessageId()).isEqualTo("outbound-terms");
        assertThat(current.version()).isEqualTo(1);
    }

    @Test
    void onlyTheDedicatedReplyVocabularyChangesTheDecision() {
        service.offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);

        assertThat(NoticePreferenceService.isNoticeReply(null, "sim")).isFalse();
        assertThat(NoticePreferenceService.isNoticeReply(null, "não aceito os termos")).isFalse();

        assertThat(service.handleReply(CONTACT, null, "AVISOS SIM", "message-yes",
                "event-yes", NOW.plusSeconds(1))).isTrue();
        assertThat(service.isGranted(CONTACT, UNIT)).isTrue();

        assertThat(service.handleReply(CONTACT, NoticePreferenceService.OPT_OUT_REPLY_ID,
                "Não", "message-no", "event-no", NOW.plusSeconds(2))).isTrue();
        assertThat(service.isGranted(CONTACT, UNIT)).isFalse();
    }

    @Test
    void permissionIsScopedToTheUnitThatWasOffered() {
        service.offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);
        service.recordChoice(CONTACT, UNIT, NoticePreferenceStatus.GRANTED, "message-yes",
                "event-yes", "AVISOS SIM", NOW.plusSeconds(1));

        assertThat(service.isGranted(CONTACT, UNIT)).isTrue();
        assertThat(service.isGranted(CONTACT, "unit-quarto")).isFalse();
    }

    @Test
    void oneAnswerCoversEveryUnitThatExistedWhenTheJointOfferWasPresented() {
        NoticeTestSupport.InMemoryOrders orders = new NoticeTestSupport.InMemoryOrders();
        service = new NoticePreferenceService(preferences, conversations, orders);
        orders.put(ContractingOrder.open("order-conv", "conv", CONTACT, NOW.minusSeconds(120))
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "Sala", "msg-1", UNIT,
                        new BigDecimal("400.00"), NOW.minusSeconds(100))
                .addItem("item-2", "DECOR_INTERIORES", "Decor Interiores", "Quarto", "msg-2",
                        "unit-quarto", new BigDecimal("400.00"), NOW.minusSeconds(90)));
        service.offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);

        assertThat(service.find(CONTACT, "unit-quarto")).hasValueSatisfying(offer ->
                assertThat(offer.status()).isEqualTo(NoticePreferenceStatus.OFFERED));

        assertThat(service.handleReply(CONTACT, null, "AVISOS SIM", "message-yes",
                "event-yes", NOW.plusSeconds(1))).isTrue();

        assertThat(service.isGranted(CONTACT, UNIT)).isTrue();
        assertThat(service.isGranted(CONTACT, "unit-quarto")).isTrue();
        NoticePreference inherited = service.find(CONTACT, "unit-quarto").orElseThrow();
        assertThat(inherited.choiceEventId()).isEqualTo("event-yes");
        assertThat(inherited.offerMessageId()).isEqualTo("outbound-terms");
        assertThat(inherited.termsPresentationId()).isNull();
        assertThat(inherited.status()).isEqualTo(NoticePreferenceStatus.GRANTED);
    }

    @Test
    void aUnitAddedAfterTheOfferDoesNotInheritTheAnswer() {
        NoticeTestSupport.InMemoryOrders orders = new NoticeTestSupport.InMemoryOrders();
        service = new NoticePreferenceService(preferences, conversations, orders);
        orders.put(ContractingOrder.open("order-conv", "conv", CONTACT, NOW.minusSeconds(120))
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "Sala", "msg-1", UNIT,
                        new BigDecimal("400.00"), NOW.minusSeconds(100)));
        service.offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);
        orders.put(orders.findByConversationId("conv").orElseThrow()
                .addItem("item-2", "DECOR_INTERIORES", "Decor Interiores", "Quarto", "msg-2",
                        "unit-quarto", new BigDecimal("400.00"), NOW.plusSeconds(1)));

        service.handleReply(CONTACT, null, "AVISOS SIM", "message-yes",
                "event-yes", NOW.plusSeconds(2));

        assertThat(service.isGranted(CONTACT, UNIT)).isTrue();
        assertThat(service.isGranted(CONTACT, "unit-quarto")).isFalse();
    }

    @Test
    void withdrawalAlsoCoversTheWholeJointOrder() {
        NoticeTestSupport.InMemoryOrders orders = new NoticeTestSupport.InMemoryOrders();
        service = new NoticePreferenceService(preferences, conversations, orders);
        orders.put(ContractingOrder.open("order-conv", "conv", CONTACT, NOW.minusSeconds(120))
                .addItem("item-1", "DECOR_INTERIORES", "Decor Interiores", "Sala", "msg-1", UNIT,
                        new BigDecimal("400.00"), NOW.minusSeconds(100))
                .addItem("item-2", "DECOR_INTERIORES", "Decor Interiores", "Quarto", "msg-2",
                        "unit-quarto", new BigDecimal("400.00"), NOW.minusSeconds(90)));
        service.offer(CONTACT, UNIT, "conv", "terms-1", "outbound-terms", NOW);
        service.handleReply(CONTACT, null, "AVISOS SIM", "message-yes", "event-yes",
                NOW.plusSeconds(1));

        service.handleReply(CONTACT, null, "AVISOS NÃO", "message-no", "event-no",
                NOW.plusSeconds(2));

        assertThat(service.isGranted(CONTACT, UNIT)).isFalse();
        assertThat(service.isGranted(CONTACT, "unit-quarto")).isFalse();
        assertThat(service.find(CONTACT, "unit-quarto").orElseThrow().isWithdrawn()).isTrue();
    }

    @Test
    void canonicalOfferExplainsOptionalChoiceAndResponseOrderOnce() {
        String offered = NoticePreferenceService.withOffer(
                "Leia os termos em https://fixtures.urbana.local/terms/decor-pintura. "
                        + "Responda Aceito. Quer avisos? Responda AVISOS SIM ou AVISOS NÃO.");

        assertThat(offered)
                .contains("https://fixtures.urbana.local/terms/decor-pintura")
                .contains("Responda Aceito")
                .contains("avisos opcionais", "não impede a contratação", "outra mensagem",
                        "antes ou depois de Aceito", "link de agendamento faz parte da contratação")
                .containsOnlyOnce("AVISOS SIM")
                .containsOnlyOnce("AVISOS NÃO")
                .doesNotContain("Quer avisos?");
        assertThat(NoticePreferenceService.containsOffer(offered)).isTrue();
    }

    @Test
    void offerCleanupPreservesTheTermsLinkWhenModelMixesItWithTheQuestion() {
        String mixed = "Leia os termos em https://fixtures.urbana.local/terms/decor-reforma "
                + "e responda AVISOS SIM ou AVISOS NÃO.";
        String cleaned = NoticePreferenceService.withoutOffer(mixed);

        assertThat(cleaned)
                .contains("https://fixtures.urbana.local/terms/decor-reforma")
                .doesNotContain("AVISOS SIM", "AVISOS NÃO");
        String offered = NoticePreferenceService.withOffer(mixed);
        assertThat(offered)
                .contains("https://fixtures.urbana.local/terms/decor-reforma")
                .containsOnlyOnce("AVISOS SIM")
                .containsOnlyOnce("AVISOS NÃO")
                .contains("Se quiser, envie AVISOS SIM ou AVISOS NÃO em outra mensagem, antes ou depois de Aceito.");
    }

    @Test
    void offerCleanupPreservesAcceptanceBeforeAMixedNoticeOffer() {
        String mixed = "Responda Aceito e, se quiser, envie AVISOS SIM ou AVISOS NÃO.";
        String cleaned = NoticePreferenceService.withoutOffer(mixed);

        assertThat(cleaned)
                .isEqualTo("Responda Aceito.")
                .doesNotContain("AVISOS SIM", "AVISOS NÃO", "se quiser");
        String offered = NoticePreferenceService.withOffer(mixed);
        assertThat(offered)
                .startsWith("Responda Aceito.")
                .contains(NoticePreferenceService.OFFER_TEXT)
                .containsOnlyOnce("AVISOS SIM")
                .containsOnlyOnce("AVISOS NÃO");
    }

    @Test
    void offerCleanupPreservesTheTermsLinkAfterAMixedNoticeOffer() {
        String mixed = "Se quiser receber avisos, envie AVISOS SIM ou AVISOS NÃO "
                + "e confira os termos em https://example.org/termos.pdf";
        String cleaned = NoticePreferenceService.withoutOffer(mixed);

        assertThat(cleaned)
                .contains("Confira os termos em https://example.org/termos.pdf")
                .doesNotContain("AVISOS SIM", "AVISOS NÃO", "Se quiser receber avisos");
        String offered = NoticePreferenceService.withOffer(mixed);
        assertThat(offered)
                .contains("Confira os termos em https://example.org/termos.pdf")
                .contains(NoticePreferenceService.OFFER_TEXT)
                .containsOnlyOnce("AVISOS SIM")
                .containsOnlyOnce("AVISOS NÃO");
    }

    @Test
    void offerCleanupPreservesValueAndInstructionsAroundAMixedNoticeOffer() {
        String mixed = "O valor é R$ 350 e, se quiser, envie AVISOS SIM ou AVISOS NÃO. "
                + "Leia os termos em https://fixtures.urbana.local/terms/decor e responda Aceito. "
                + "Envie AVISOS SIM ou AVISOS NÃO e depois envie o comprovante.";
        String cleaned = NoticePreferenceService.withoutOffer(mixed);

        assertThat(cleaned)
                .contains("O valor é R$ 350.")
                .contains("Leia os termos em https://fixtures.urbana.local/terms/decor e responda Aceito.")
                .contains("Depois envie o comprovante")
                .doesNotContain("AVISOS SIM", "AVISOS NÃO");
        String offered = NoticePreferenceService.withOffer(mixed);
        assertThat(offered)
                .contains("O valor é R$ 350.")
                .contains("https://fixtures.urbana.local/terms/decor")
                .contains("responda Aceito")
                .contains("Depois envie o comprovante")
                .contains(NoticePreferenceService.OFFER_TEXT)
                .containsOnlyOnce("AVISOS SIM")
                .containsOnlyOnce("AVISOS NÃO");
    }

    @Test
    void offerCleanupIsIdempotentAndNeverLeavesAnEmptyReply() {
        String onlyOffer = "Quer avisos? Responda AVISOS SIM ou AVISOS NÃO.";
        assertThat(NoticePreferenceService.withoutOffer(onlyOffer)).isEmpty();
        assertThat(NoticePreferenceService.withOffer(onlyOffer))
                .isEqualTo(NoticePreferenceService.OFFER_TEXT);

        String offered = NoticePreferenceService.withOffer(
                "Responda Aceito e, se quiser, envie AVISOS SIM ou AVISOS NÃO.");
        assertThat(NoticePreferenceService.withOffer(offered)).isEqualTo(offered);
    }

    @Test
    void aChoiceCannotBeRecordedBeforeTheOfferWasPresented() {
        assertThatThrownBy(() -> service.recordChoice(CONTACT, UNIT,
                NoticePreferenceStatus.GRANTED, "message-yes", "event-yes", "AVISOS SIM", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("offered");
    }

    private ReceptionConversation conversation() {
        return ReceptionConversation.start("conv", CONTACT, NOW.minusSeconds(60))
                .bindContractingUnit(UNIT, "Sala", "environment-message", NOW.minusSeconds(50))
                .selectService("DECOR_INTERIORES", NOW.minusSeconds(40));
    }
}
