package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
