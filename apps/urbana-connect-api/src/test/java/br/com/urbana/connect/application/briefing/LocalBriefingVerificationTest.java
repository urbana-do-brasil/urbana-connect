package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.domain.briefing.model.BriefingAccessChallenge;
import br.com.urbana.connect.domain.briefing.model.BriefingAccessSession;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAccessGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LocalBriefingVerificationTest {
    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final String CONTACT = "poc:manual-customer";
    private final BriefingPageService locator = mock(BriefingPageService.class);
    private final BriefingAccessGateway sessions = mock(BriefingAccessGateway.class);
    private final BriefingAccessService access = new BriefingAccessService(locator, sessions,
            mock(BriefingRetentionGateway.class), Optional.empty(), new BriefingProperties(),
            Clock.fixed(NOW, ZoneOffset.UTC), true);

    @Test
    void pendingPaymentCannotIssueAChallenge() {
        givenCharge(false);

        assertThatThrownBy(() -> access.issueChallenge("locator", "browser"))
                .isInstanceOf(BriefingException.class)
                .extracting(error -> ((BriefingException) error).code())
                .isEqualTo(BriefingException.Code.PAYMENT_NOT_RELEASED);
        verify(sessions, never()).createChallenge(any());
    }

    @Test
    void onlyTheSameSimulatorConversationCanVerifyTheBrowser() {
        givenCharge(true);
        assertThat(access.hasSession("locator", "browser")).isFalse();

        BriefingAccessService.VerificationTicket ticket = access.issueChallenge("locator", "browser");
        assertThat(ticket.simulator()).isTrue();
        var challenge = ArgumentCaptor.forClass(BriefingAccessChallenge.class);
        verify(sessions).createChallenge(challenge.capture());
        when(sessions.findChallengeByPublicRef(challenge.getValue().publicRef()))
                .thenReturn(Optional.of(challenge.getValue()));

        assertThat(access.verifySimulatorMessage("poc:manual-other", ticket.code())).isTrue();
        assertThat(access.verifyWhatsAppMessage("5511999999999", ticket.code())).isTrue();
        verify(sessions, never()).saveSession(any());

        assertThat(access.verifySimulatorMessage(CONTACT, ticket.code())).isTrue();
        var session = ArgumentCaptor.forClass(BriefingAccessSession.class);
        verify(sessions).saveSession(session.capture());
        assertThat(session.getValue().contactId()).isEqualTo(CONTACT);
        assertThat(session.getValue().browserHash()).isEqualTo(access.browserHash("browser"));
    }

    private void givenCharge(boolean released) {
        when(locator.access("locator")).thenReturn(new BriefingPageService.BriefingAccess(
                true, released, false, "UNIT", "charge", null, "unit", "DECOR_INTERIORES",
                "Sala", "conversation", CONTACT, "terms", released ? NOW : null));
    }
}
