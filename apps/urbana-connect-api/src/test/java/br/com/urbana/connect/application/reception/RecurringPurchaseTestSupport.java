package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.reception.model.AgentSessionLink;
import br.com.urbana.connect.domain.reception.model.CustomerFact;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionTurn;
import br.com.urbana.connect.domain.reception.port.out.AgentSessionLinkGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTurnGateway;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Package-local in-memory adapters and clock used by the recurring-purchase regression suite. */
final class RecurringPurchaseTestSupport {
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");

    private RecurringPurchaseTestSupport() {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(NOW);
        }

        @Bean
        @Primary
        FakeAsaas fakeAsaas() {
            return new FakeAsaas();
        }
    }

    static final class MemoryTurns implements ReceptionTurnGateway {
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
    }

    static final class FakeHermesSessions implements HermesSessionsGateway {
        int chatCalls;

        @Override
        public String createSession(String contactId) {
            return "session-briefing-103";
        }

        @Override
        public HermesChatResult chat(String sessionId, HermesChatRequest request) {
            chatCalls++;
            throw new AssertionError("briefing reissue must not call the model");
        }

        @Override
        public List<HermesHistoryMessage> history(String sessionId) {
            return List.of();
        }
    }

    static final class MemoryLinks implements AgentSessionLinkGateway {
        private AgentSessionLink value;

        @Override
        public Optional<AgentSessionLink> findActiveByContactId(String contactId) {
            return Optional.ofNullable(value);
        }

        @Override
        public Optional<AgentSessionLink> findBySessionId(String sessionId) {
            return Optional.ofNullable(value);
        }

        @Override
        public AgentSessionLink createIfAbsent(AgentSessionLink link) {
            if (value == null) {
                value = link;
            }
            return value;
        }

        @Override
        public AgentSessionLink touchActive(String contactId, String expectedSessionId, Instant lastUsedAt) {
            value = value.touch(lastUsedAt);
            return value;
        }

        @Override
        public AgentSessionLink replaceActive(String contactId, String expectedSessionId,
                                              AgentSessionLink replacement,
                                              br.com.urbana.connect.domain.reception.model.SessionLinkStatus previousStatus) {
            value = replacement;
            return value;
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant instant) {
            this.instant = instant;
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
            return instant;
        }
    }

    static final class FakeAsaas implements AsaasPaymentGateway {
        final List<PixChargeRequest> requests = new ArrayList<>();
        final List<String> canceledProviderIds = new ArrayList<>();
        final List<AsaasCustomerRequest> customerRequests = new ArrayList<>();
        final List<String> phoneUpdates = new ArrayList<>();
        boolean ambiguous;
        private int sequence;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public AsaasCustomer ensureCustomer(AsaasCustomerRequest request) {
            if (ambiguous) {
                throw new FiscalReviewRequiredException("duplicate");
            }
            customerRequests.add(request);
            return new AsaasCustomer("cus_fiscal_1", request.name(), request.taxId());
        }

        @Override
        public AsaasCustomer reconcileBoundCustomer(String customerId, AsaasCustomerRequest request) {
            throw new AssertionError("auto-bound lookup must not repeat after finance review");
        }

        @Override
        public void reconcileCustomerPhone(String customerId, String phone) {
            if (phone != null) {
                phoneUpdates.add(customerId + ":" + phone);
            }
        }

        @Override
        public boolean supportsCancellation() {
            return true;
        }

        @Override
        public AsaasPixCharge createPixCharge(PixChargeRequest request) {
            requests.add(request);
            sequence++;
            String providerId = "pay_rec_" + sequence;
            return new AsaasPixCharge(providerId, "PENDING",
                    "https://sandbox.asaas.com/i/" + providerId, "000201010212PIX-COPY-PASTE",
                    "encoded-image", Instant.parse("2026-12-30T23:59:59Z"));
        }

        @Override
        public void cancelCharge(String providerChargeId) {
            if (!canceledProviderIds.contains(providerChargeId)) {
                canceledProviderIds.add(providerChargeId);
            }
        }

        void reset() {
            requests.clear();
            canceledProviderIds.clear();
            customerRequests.clear();
            phoneUpdates.clear();
            ambiguous = false;
            sequence = 0;
        }
    }

    static final class MemoryTranscript implements ReceptionTranscriptGateway {
        private final Map<String, ReceptionMessage> messages = new LinkedHashMap<>();

        @Override
        public boolean appendIfAbsent(ReceptionMessage message) {
            return messages.putIfAbsent(message.eventId(), message) == null;
        }

        @Override
        public Optional<ReceptionMessage> findByEventId(String eventId) {
            return Optional.ofNullable(messages.get(eventId));
        }

        @Override
        public List<ReceptionMessage> findByConversationId(String conversationId) {
            return messages.values().stream()
                    .filter(message -> message.conversationId().equals(conversationId)).toList();
        }
    }

    static final class MemoryFacts implements CustomerFactGateway {
        private final List<CustomerFact> values = new ArrayList<>();

        @Override
        public List<CustomerFact> findCurrentByContactId(String contactId, Instant at) {
            return values.stream().filter(fact -> fact.contactId().equals(contactId)
                    && fact.supersededBy() == null).toList();
        }

        @Override
        public List<CustomerFact> findByContactId(String contactId) {
            return values.stream().filter(fact -> fact.contactId().equals(contactId)).toList();
        }

        @Override
        public CustomerFact save(CustomerFact fact) {
            values.add(fact);
            return fact;
        }
    }

    static final class MemoryNoticePreferences implements NoticePreferenceGateway {
        private final Map<String, NoticePreference> values = new LinkedHashMap<>();

        @Override
        public Optional<NoticePreference> find(String contactId, String contractingUnitId) {
            return Optional.ofNullable(values.get(NoticePreference.idFor(contactId, contractingUnitId)));
        }

        @Override
        public NoticePreference offerIfAbsent(NoticePreference offer) {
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

    static final class MemoryLocatorVault implements BriefingLocatorVault {
        private final Map<String, String> values = new LinkedHashMap<>();

        @Override
        public void record(String chargeId, String contractingUnitId, String briefingUrl, Instant now) {
            values.put(chargeId + ":" + contractingUnitId, briefingUrl);
        }

        @Override
        public Optional<String> resolve(String chargeId, String contractingUnitId) {
            return Optional.ofNullable(values.get(chargeId + ":" + contractingUnitId));
        }
    }
}
