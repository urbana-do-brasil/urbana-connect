package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageType;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FiscalReleaseNoticeTest {
    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private final ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
    private final ReceptionTranscriptGateway transcript = mock(ReceptionTranscriptGateway.class);
    private final WhatsAppMessageGateway whatsapp = mock(WhatsAppMessageGateway.class);
    private final FiscalReleaseNotice notice = new FiscalReleaseNotice(addresses, transcript, whatsapp,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final FiscalProfile profile = mock(FiscalProfile.class);

    private void inbound(long secondsAgo) {
        when(profile.contactId()).thenReturn("contact");
        when(profile.id()).thenReturn("profile");
        when(profile.conversationId()).thenReturn("conversation");
        when(transcript.findByConversationId("conversation")).thenReturn(List.of(new ReceptionMessage(
                "id", "event", "correlation", "conversation", "contact", ReceptionMessageDirection.INBOUND,
                ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT, "oi", null, null, NOW.minusSeconds(secondsAgo))));
    }

    @Test
    void sendsOnlyTheGenericNoticeToTheRecordedAddress() {
        inbound(1);
        when(addresses.findAddress("contact")).thenReturn(Optional.of("recipient"));
        assertThat(notice.send(profile)).isEqualTo(FiscalReleaseNotice.Status.SENT);
        verify(whatsapp).sendTextMessage("recipient", FiscalReleaseNotice.TEXT);
        verify(transcript).appendIfAbsent(any());
    }

    @Test
    void refusesClosedWindowsAndMissingAddresses() {
        inbound(86400);
        assertThat(notice.send(profile)).isEqualTo(FiscalReleaseNotice.Status.WINDOW_CLOSED);
        inbound(30);
        assertThat(notice.send(profile)).isEqualTo(FiscalReleaseNotice.Status.NO_ADDRESS);
        verifyNoInteractions(whatsapp);
    }

    @Test
    void doesNotRetryAnUncertainDelivery() {
        inbound(30);
        when(addresses.findAddress("contact")).thenReturn(Optional.of("recipient"));
        doThrow(new IllegalStateException()).when(whatsapp).sendTextMessage(any(), any());
        assertThat(notice.send(profile)).isEqualTo(FiscalReleaseNotice.Status.DELIVERY_UNCERTAIN);
        verify(whatsapp).sendTextMessage("recipient", FiscalReleaseNotice.TEXT);
    }
}
