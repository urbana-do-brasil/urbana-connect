package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.application.funds.AiFundsGate;
import br.com.urbana.connect.application.reception.HermesSessionService;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

final class OperatorConversationResumeProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(OperatorConversationResumeProvider.class);
    private static final String NOT_APPLICABLE = "NOT_APPLICABLE";
    private static final String SIMULATED = "SIMULATED";

    private final HermesResumeGateway gateway;
    private final HermesSessionService sessions;
    private final CustomerFactGateway facts;
    private final ChannelAddressGateway addresses;
    private final WhatsAppMessageGateway whatsapp;
    private final AiFundsGate aiFundsGate;

    OperatorConversationResumeProvider(HermesResumeGateway gateway, HermesSessionService sessions,
                                       CustomerFactGateway facts, ChannelAddressGateway addresses,
                                       WhatsAppMessageGateway whatsapp, AiFundsGate aiFundsGate) {
        this.gateway = gateway;
        this.sessions = sessions;
        this.facts = facts;
        this.addresses = addresses;
        this.whatsapp = whatsapp;
        this.aiFundsGate = aiFundsGate;
    }

    Optional<String> resumeBlockReason() {
        if (gateway == null) {
            return Optional.of("RESUME_UNAVAILABLE");
        }
        if (aiFundsGate != null && !aiFundsGate.paidInferenceAllowed()) {
            return Optional.of("AI_FUNDS_EXHAUSTED");
        }
        return Optional.empty();
    }

    HermesResumeGateway gateway() {
        return gateway;
    }

    String sessionId(String contactId) {
        return sessions == null ? contactId : sessions.resolve(contactId).sessionId();
    }

    List<CustomerFact> currentFacts(String contactId, Instant snapshotAt) {
        if (facts == null) {
            return List.of();
        }
        return facts.findCurrentByContactId(contactId, snapshotAt).stream()
                .filter(fact -> fact.isCurrentAt(snapshotAt))
                .toList();
    }

    boolean isSyntheticContact(String contactId) {
        return recipient(contactId).map(OperatorConversationResumeProvider::isSynthetic)
                .orElseGet(() -> isSynthetic(contactId));
    }

    ProactiveDelivery deliverProactive(String contactId, String conversationId, String message,
                                       boolean synthetic, BooleanSupplier windowOpen,
                                       Runnable confirmOwnership) {
        if (message == null || message.isBlank()) {
            return new ProactiveDelivery(NOT_APPLICABLE, false);
        }
        if (synthetic) {
            return new ProactiveDelivery(SIMULATED, false);
        }
        Optional<String> address = recipient(contactId);
        if (address.isEmpty()) {
            return new ProactiveDelivery("SKIPPED_RECIPIENT_UNAVAILABLE", false);
        }
        if (isSynthetic(address.get())) {
            return new ProactiveDelivery(SIMULATED, false);
        }
        if (!windowOpen.getAsBoolean()) {
            return new ProactiveDelivery("SKIPPED_WINDOW_CLOSED", false);
        }
        if (whatsapp == null) {
            return new ProactiveDelivery("DELIVERY_FAILED", false);
        }
        confirmOwnership.run();
        try {
            whatsapp.sendTextMessage(address.get(), message);
            return new ProactiveDelivery("SENT", true);
        } catch (RuntimeException failure) {
            LOGGER.warn("proactive resume message delivery failed conversationRef={} reason={}",
                    conversationId, failure.getClass().getSimpleName());
            return new ProactiveDelivery("DELIVERY_FAILED", false);
        }
    }

    private Optional<String> recipient(String contactId) {
        Optional<String> address = addresses == null ? Optional.empty()
                : addresses.findAddress(contactId).filter(value -> !value.isBlank());
        return address.or(() -> isSynthetic(contactId) ? Optional.of(contactId) : Optional.empty());
    }

    private static boolean isSynthetic(String address) {
        return address.startsWith("poc:");
    }

    record ProactiveDelivery(String status, boolean delivered) { }
}
