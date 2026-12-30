package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PrivateLinkDeliveryTest {
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final String URL = "https://example.test/private-link";
    private final ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
    private final ReceptionTranscriptGateway transcript = mock(ReceptionTranscriptGateway.class);
    private final WhatsAppMessageGateway whatsapp = mock(WhatsAppMessageGateway.class);
    private final PrivateLinkDelivery delivery = new PrivateLinkDelivery(addresses, transcript, whatsapp,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void sendsLinkAndCodeSeparatelyThroughThePrivateTransport() {
        var conversation = ReceptionConversation.start("conversation", "opaque-contact", NOW);
        when(transcript.findByConversationId(conversation.id())).thenReturn(List.of(new ReceptionMessage(
                "message", "event", "turn", conversation.id(), conversation.contactId(),
                ReceptionMessageDirection.INBOUND, ReceptionMessageSender.CONTACT, ReceptionMessageType.TEXT,
                "Pode enviar", null, null, NOW.minusSeconds(1))));
        when(addresses.findAddress(conversation.contactId())).thenReturn(Optional.of("5511999990000"));

        delivery.send(conversation, PrivateLinkDelivery.Kind.FISCAL, URL, "123456", NOW.plusSeconds(300));

        var sent = inOrder(whatsapp);
        sent.verify(whatsapp).sendPrivateTextMessage("5511999990000", "Dados fiscais: " + URL);
        sent.verify(whatsapp).sendPrivateTextMessage("5511999990000", "Código de confirmação (Dados fiscais): 123456");
        sent.verifyNoMoreInteractions();
    }

    @Test
    void refusesToSendWithoutAnOpenCustomerWindow() {
        var conversation = ReceptionConversation.start("conversation", "opaque-contact", NOW);

        assertThatThrownBy(() -> delivery.send(conversation, PrivateLinkDelivery.Kind.FISCAL,
                URL, "123456", NOW.plusSeconds(300))).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(addresses, whatsapp);
    }

    @Test
    void simulatorKeepsTheCredentialsOutsideTheTranscriptAndScopedToTheContact() {
        var conversation = ReceptionConversation.start("conversation", "poc:ana", NOW);
        delivery.send(conversation, PrivateLinkDelivery.Kind.FISCAL, URL, "123456", NOW.plusSeconds(300));

        assertThat(delivery.simulatorMessages("poc:ana")).extracting(ReceptionMessage::text)
                .containsExactly("Dados fiscais: " + URL, "Código de confirmação (Dados fiscais): 123456");
        assertThat(delivery.simulatorMessages("poc:bia")).isEmpty();
        verifyNoInteractions(addresses, transcript, whatsapp);
    }

    @Test
    void briefingLinkAppearsInTheSameSimulatorConversationWithoutReplacingFiscalMessages() {
        var conversation = ReceptionConversation.start("conversation", "poc:ana", NOW);
        delivery.send(conversation, PrivateLinkDelivery.Kind.FISCAL, URL, "123456", NOW.plusSeconds(300));

        delivery.showBriefingInSimulator(conversation, "https://example.test/briefing/test");

        assertThat(delivery.simulatorMessages("poc:ana")).extracting(ReceptionMessage::text)
                .containsExactlyInAnyOrder("Dados fiscais: " + URL,
                        "Código de confirmação (Dados fiscais): 123456",
                        "Aqui está o link da sua ficha do ambiente (briefing): https://example.test/briefing/test");
        assertThat(delivery.simulatorMessages("poc:bia")).isEmpty();
        verifyNoInteractions(addresses, transcript, whatsapp);
    }
}
