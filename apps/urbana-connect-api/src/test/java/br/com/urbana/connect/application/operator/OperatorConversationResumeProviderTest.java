package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.reception.HermesSessionService;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.AgentSessionLink;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OperatorConversationResumeProviderTest {
    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");

    @Test
    void reportsUnavailableGatewayAndExhaustedFunds() {
        HermesResumeGateway gateway = mock(HermesResumeGateway.class);
        AiFundsGate funds = mock(AiFundsGate.class);

        assertThat(new OperatorConversationResumeProvider(null, null, null, null, null, null)
                .resumeBlockReason()).contains("RESUME_UNAVAILABLE");
        when(funds.paidInferenceAllowed()).thenReturn(false);
        assertThat(new OperatorConversationResumeProvider(gateway, null, null, null, null, funds)
                .resumeBlockReason()).contains("AI_FUNDS_EXHAUSTED");
        when(funds.paidInferenceAllowed()).thenReturn(true);
        assertThat(new OperatorConversationResumeProvider(gateway, null, null, null, null, funds)
                .resumeBlockReason()).isEmpty();
    }

    @Test
    void resolvesThePersistentSessionAndKeepsOnlyCurrentFacts() {
        HermesSessionService sessions = mock(HermesSessionService.class);
        AgentSessionLink link = mock(AgentSessionLink.class);
        when(sessions.resolve("contact-1")).thenReturn(
                new HermesSessionService.SessionResolution("session-1", false, false, link));
        when(sessions.resolve("contact-2")).thenReturn(
                new HermesSessionService.SessionResolution("session-2", false, false, link));
        CustomerFactGateway facts = mock(CustomerFactGateway.class);
        CustomerFact current = CustomerFact.confirmed("contact-1", "nome", "Ana", "msg-1", NOW.minusSeconds(60));
        CustomerFact expired = new CustomerFact("fact-old", "contact-1", "nome", "Antigo",
                br.com.urbana.connect.domain.reception.model.FactConfidence.CONFIRMED, "msg-0",
                NOW.minusSeconds(7200), NOW.minusSeconds(60), null);
        when(facts.findCurrentByContactId("contact-1", NOW)).thenReturn(List.of(current, expired));
        OperatorConversationResumeProvider provider = new OperatorConversationResumeProvider(
                mock(HermesResumeGateway.class), sessions, facts, null, null, null);

        assertThat(provider.sessionId("contact-1")).isEqualTo("session-1");
        assertThat(provider.currentFacts("contact-1", NOW)).containsExactly(current);
        assertThat(provider.sessionId("contact-2")).isEqualTo("session-2");
        assertThat(new OperatorConversationResumeProvider(null, null, null, null, null, null)
                .currentFacts("contact-1", NOW)).isEmpty();
    }

    @Test
    void detectsSyntheticContactsFromTheAddressOrTheOpaqueIdentifier() {
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        when(addresses.findAddress("contact-synthetic")).thenReturn(Optional.of("poc:synthetic"));
        when(addresses.findAddress("contact-phone")).thenReturn(Optional.of("5500000000101"));
        when(addresses.findAddress("contact-missing")).thenReturn(Optional.empty());
        OperatorConversationResumeProvider provider = new OperatorConversationResumeProvider(
                mock(HermesResumeGateway.class), null, null, addresses, null, null);

        assertThat(provider.isSyntheticContact("contact-synthetic")).isTrue();
        assertThat(provider.isSyntheticContact("contact-phone")).isFalse();
        assertThat(provider.isSyntheticContact("poc:direct")).isTrue();
        assertThat(provider.isSyntheticContact("contact-missing")).isFalse();
        assertThat(new OperatorConversationResumeProvider(null, null, null, null, null, null)
                .isSyntheticContact("poc:direct")).isTrue();
    }

    @Test
    void skipsBlankSyntheticUnavailableClosedAndMissingChannelDeliveries() {
        WhatsAppMessageGateway whatsapp = mock(WhatsAppMessageGateway.class);
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        when(addresses.findAddress("contact-phone")).thenReturn(Optional.of("5500000000101"));
        when(addresses.findAddress("contact-poc")).thenReturn(Optional.of("poc:contact"));
        AtomicInteger confirmations = new AtomicInteger();
        OperatorConversationResumeProvider provider = new OperatorConversationResumeProvider(
                mock(HermesResumeGateway.class), null, null, addresses, whatsapp, null);

        assertThat(provider.deliverProactive("contact-phone", "conv-1", " ", false,
                () -> true, confirmations::incrementAndGet).status()).isEqualTo("NOT_APPLICABLE");
        assertThat(provider.deliverProactive("contact-phone", "conv-1", "Oi", true,
                () -> true, confirmations::incrementAndGet).status()).isEqualTo("SIMULATED");
        assertThat(provider.deliverProactive("contact-missing", "conv-1", "Oi", false,
                () -> true, confirmations::incrementAndGet).status()).isEqualTo("SKIPPED_RECIPIENT_UNAVAILABLE");
        assertThat(provider.deliverProactive("contact-poc", "conv-1", "Oi", false,
                () -> true, confirmations::incrementAndGet).status()).isEqualTo("SIMULATED");
        assertThat(provider.deliverProactive("contact-phone", "conv-1", "Oi", false,
                () -> false, confirmations::incrementAndGet).status()).isEqualTo("SKIPPED_WINDOW_CLOSED");
        assertThat(new OperatorConversationResumeProvider(mock(HermesResumeGateway.class), null,
                null, addresses, null, null)
                .deliverProactive("contact-phone", "conv-1", "Oi", false, () -> true,
                        confirmations::incrementAndGet).status()).isEqualTo("DELIVERY_FAILED");
        verifyNoInteractions(whatsapp);
        assertThat(confirmations).hasValue(0);
    }

    @Test
    void deliversProactiveMessageOnlyAfterConfirmingLockOwnership() {
        WhatsAppMessageGateway whatsapp = mock(WhatsAppMessageGateway.class);
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        when(addresses.findAddress("contact-phone")).thenReturn(Optional.of("5500000000101"));
        AtomicInteger confirmations = new AtomicInteger();
        OperatorConversationResumeProvider provider = new OperatorConversationResumeProvider(
                mock(HermesResumeGateway.class), null, null, addresses, whatsapp, null);

        var sent = provider.deliverProactive("contact-phone", "conv-1", "Oi", false,
                () -> true, confirmations::incrementAndGet);

        assertThat(sent.status()).isEqualTo("SENT");
        assertThat(sent.delivered()).isTrue();
        assertThat(confirmations).hasValue(1);
        verify(whatsapp).sendTextMessage("5500000000101", "Oi");
    }

    @Test
    void reportsDeliveryFailureWhenTheChannelRejectsTheMessage() {
        WhatsAppMessageGateway whatsapp = mock(WhatsAppMessageGateway.class);
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        when(addresses.findAddress("contact-phone")).thenReturn(Optional.of("5500000000101"));
        org.mockito.Mockito.doThrow(new IllegalStateException("channel unavailable"))
                .when(whatsapp).sendTextMessage("5500000000101", "Oi");
        OperatorConversationResumeProvider provider = new OperatorConversationResumeProvider(
                mock(HermesResumeGateway.class), null, null, addresses, whatsapp, null);

        var failed = provider.deliverProactive("contact-phone", "conv-1", "Oi", false,
                () -> true, () -> { });

        assertThat(failed.status()).isEqualTo("DELIVERY_FAILED");
        assertThat(failed.delivered()).isFalse();
    }
}
