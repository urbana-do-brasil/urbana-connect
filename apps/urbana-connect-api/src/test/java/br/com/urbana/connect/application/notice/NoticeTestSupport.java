package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryOutcome;
import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.model.NoticeStatus;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.notice.port.out.NoticeTransport;
import br.com.urbana.connect.domain.notice.port.out.OperationalNoticeGateway;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Deterministic in-memory doubles for the approved T09 seams. */
final class NoticeTestSupport {

    static final class InMemoryPreferenceGateway implements NoticePreferenceGateway {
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

    static final class InMemoryNoticeGateway implements OperationalNoticeGateway {
        private final Map<String, OperationalNotice> values = new LinkedHashMap<>();

        @Override
        public InsertResult insertIfAbsent(OperationalNotice notice) {
            OperationalNotice existing = values.get(notice.id());
            if (existing != null) {
                return new InsertResult(existing, false);
            }
            values.put(notice.id(), notice);
            return new InsertResult(notice, true);
        }

        @Override
        public Optional<OperationalNotice> findById(String id) {
            return Optional.ofNullable(values.get(id));
        }

        @Override
        public List<OperationalNotice> findPending() {
            return values.values().stream()
                    .filter(value -> value.status() == NoticeStatus.PENDING)
                    .sorted(Comparator.comparing(OperationalNotice::createdAt)
                            .thenComparing(OperationalNotice::id))
                    .toList();
        }

        @Override
        public List<OperationalNotice> findOpenByChargeAndUnit(String chargeId,
                                                               String contractingUnitId) {
            return values.values().stream()
                    .filter(value -> value.chargeId() != null
                            && value.chargeId().equals(chargeId))
                    .filter(value -> value.contractingUnitId().equals(contractingUnitId))
                    .filter(value -> value.status() == NoticeStatus.PENDING
                            || value.status() == NoticeStatus.CLAIMED)
                    .toList();
        }

        @Override
        public List<OperationalNotice> findClaimedExpired(Instant now) {
            return values.values().stream()
                    .filter(value -> value.status() == NoticeStatus.CLAIMED)
                    .filter(value -> value.claimExpiresAt() != null
                            && !value.claimExpiresAt().isAfter(now))
                    .toList();
        }

        @Override
        public List<OperationalNotice> findSendingOlderThan(Instant cutoff) {
            return values.values().stream()
                    .filter(value -> value.status() == NoticeStatus.SENDING)
                    .filter(value -> value.lastAttemptAt() != null
                            && !value.lastAttemptAt().isAfter(cutoff))
                    .toList();
        }

        @Override
        public Optional<OperationalNotice> claim(String id, long expectedVersion, String claimId,
                                                 Instant now, Instant leaseUntil) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.PENDING
                    || current.version() != expectedVersion) {
                return Optional.empty();
            }
            OperationalNotice claimed = copy(current, NoticeStatus.CLAIMED, current.blockedReason(),
                    claimId, now, leaseUntil, current.deliveryMode(), current.failureCode(),
                    current.providerMessageId(), current.attemptCount(), now, current.sentAt(),
                    now, current.version() + 1);
            values.put(id, claimed);
            return Optional.of(claimed);
        }

        @Override
        public Optional<OperationalNotice> markSending(String id, String claimId,
                                                       String deliveryMode, Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.CLAIMED
                    || !claimId.equals(current.claimId())) {
                return Optional.empty();
            }
            OperationalNotice sending = copy(current, NoticeStatus.SENDING, null, claimId,
                    current.claimedAt(), null, deliveryMode, null, current.providerMessageId(),
                    current.attemptCount() + 1, now, current.sentAt(), now, current.version() + 1);
            values.put(id, sending);
            return Optional.of(sending);
        }

        @Override
        public Optional<OperationalNotice> markSent(String id, String claimId,
                                                    String providerMessageId, Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.SENDING
                    || !claimId.equals(current.claimId())) {
                return Optional.empty();
            }
            OperationalNotice sent = copy(current, NoticeStatus.SENT, null, null, null, null,
                    current.deliveryMode(), null, providerMessageId, current.attemptCount(),
                    current.lastAttemptAt(), now, now, current.version() + 1);
            values.put(id, sent);
            return Optional.of(sent);
        }

        @Override
        public Optional<OperationalNotice> markRejected(String id, String claimId,
                                                        String failureCode, Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.SENDING
                    || !claimId.equals(current.claimId())) {
                return Optional.empty();
            }
            OperationalNotice rejected = copy(current, NoticeStatus.PENDING, "DELIVERY_REJECTED",
                    null, null, null, current.deliveryMode(), failureCode,
                    current.providerMessageId(), current.attemptCount(), now, null,
                    now, current.version() + 1);
            values.put(id, rejected);
            return Optional.of(rejected);
        }

        @Override
        public Optional<OperationalNotice> markUnknown(String id, String claimId,
                                                       String failureCode, Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.SENDING
                    || !claimId.equals(current.claimId())) {
                return Optional.empty();
            }
            OperationalNotice unknown = copy(current, NoticeStatus.UNKNOWN, "DELIVERY_UNKNOWN",
                    null, null, null, current.deliveryMode(), failureCode,
                    current.providerMessageId(), current.attemptCount(), now, null,
                    now, current.version() + 1);
            values.put(id, unknown);
            return Optional.of(unknown);
        }

        @Override
        public Optional<OperationalNotice> suppress(String id, long expectedVersion, String reason,
                                                    Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.PENDING
                    || current.version() != expectedVersion) {
                return Optional.empty();
            }
            OperationalNotice suppressed = copy(current, NoticeStatus.PENDING, reason,
                    current.claimId(), current.claimedAt(), current.claimExpiresAt(),
                    current.deliveryMode(), current.failureCode(), current.providerMessageId(),
                    current.attemptCount(), current.lastAttemptAt(), current.sentAt(),
                    now, current.version() + 1);
            values.put(id, suppressed);
            return Optional.of(suppressed);
        }

        @Override
        public Optional<OperationalNotice> abandonClaim(String id, String claimId, String reason,
                                                        Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || !claimId.equals(current.claimId())
                    || (current.status() != NoticeStatus.CLAIMED
                    && current.status() != NoticeStatus.SENDING)) {
                return Optional.empty();
            }
            OperationalNotice abandoned = copy(current, NoticeStatus.PENDING, reason,
                    null, null, null, current.deliveryMode(), current.failureCode(),
                    current.providerMessageId(), current.attemptCount(), current.lastAttemptAt(),
                    current.sentAt(), now, current.version() + 1);
            values.put(id, abandoned);
            return Optional.of(abandoned);
        }

        @Override
        public Optional<OperationalNotice> cancel(String id, long expectedVersion, String reason,
                                                  Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.version() != expectedVersion
                    || current.status() == NoticeStatus.SENT
                    || current.status() == NoticeStatus.CANCELLED
                    || current.status() == NoticeStatus.UNKNOWN) {
                return Optional.empty();
            }
            OperationalNotice cancelled = copy(current, NoticeStatus.CANCELLED, reason,
                    null, null, null, current.deliveryMode(), current.failureCode(),
                    current.providerMessageId(), current.attemptCount(), current.lastAttemptAt(),
                    current.sentAt(), now, current.version() + 1);
            values.put(id, cancelled);
            return Optional.of(cancelled);
        }

        @Override
        public Optional<OperationalNotice> releaseExpiredClaim(String id, Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.CLAIMED
                    || current.claimExpiresAt() == null
                    || current.claimExpiresAt().isAfter(now)) {
                return Optional.empty();
            }
            OperationalNotice released = copy(current, NoticeStatus.PENDING, "CLAIM_EXPIRED",
                    null, null, null, current.deliveryMode(), current.failureCode(),
                    current.providerMessageId(), current.attemptCount(), current.lastAttemptAt(),
                    current.sentAt(), now, current.version() + 1);
            values.put(id, released);
            return Optional.of(released);
        }

        @Override
        public Optional<OperationalNotice> expireUncertainSending(String id, Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.SENDING) {
                return Optional.empty();
            }
            OperationalNotice unknown = copy(current, NoticeStatus.UNKNOWN, "DELIVERY_UNKNOWN",
                    null, null, null, current.deliveryMode(), "DELIVERY_UNCERTAIN",
                    current.providerMessageId(), current.attemptCount(), current.lastAttemptAt(),
                    null, now, current.version() + 1);
            values.put(id, unknown);
            return Optional.of(unknown);
        }

        @Override
        public Optional<OperationalNotice> rearmCancelledBriefingApproval(String id, long expectedVersion,
                                                                          Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.CANCELLED
                    || current.kind() != br.com.urbana.connect.domain.notice.model.NoticeKind.BRIEFING_APPROVED
                    || !"CONSENT_WITHDRAWN".equals(current.blockedReason())
                    || current.version() != expectedVersion) {
                return Optional.empty();
            }
            OperationalNotice rearmed = copy(current, NoticeStatus.PENDING, null, null, null, null,
                    current.deliveryMode(), null, null, current.attemptCount(),
                    current.lastAttemptAt(), null, now, current.version() + 1);
            values.put(id, rearmed);
            return Optional.of(rearmed);
        }

        @Override
        public Optional<OperationalNotice> resolveUnknown(String id, long expectedVersion,
                                                          boolean accepted, String reference,
                                                          Instant now) {
            OperationalNotice current = values.get(id);
            if (current == null || current.status() != NoticeStatus.UNKNOWN
                    || current.version() != expectedVersion) {
                return Optional.empty();
            }
            OperationalNotice resolved = copy(current,
                    accepted ? NoticeStatus.SENT : NoticeStatus.CANCELLED,
                    accepted ? null : "OPERATOR_CANCELLED", null, null, null,
                    current.deliveryMode(), null, accepted ? reference : null,
                    current.attemptCount(), current.lastAttemptAt(), accepted ? now : null,
                    now, current.version() + 1);
            values.put(id, resolved);
            return Optional.of(resolved);
        }

        private static OperationalNotice copy(OperationalNotice source, NoticeStatus status,
                                              String blockedReason, String claimId, Instant claimedAt,
                                              Instant claimExpiresAt, String deliveryMode,
                                              String failureCode, String providerMessageId,
                                              int attemptCount, Instant lastAttemptAt, Instant sentAt,
                                              Instant updatedAt, long version) {
            return new OperationalNotice(source.id(), source.kind(), source.contactId(),
                    source.conversationId(), source.contractingUnitId(), source.chargeId(),
                    source.briefingId(), source.briefingRevision(), source.handoffId(),
                    source.serviceType(), source.serviceName(), source.environmentName(),
                    source.bookingUrl(), status, blockedReason, claimId, claimedAt, claimExpiresAt,
                    deliveryMode, failureCode, providerMessageId, attemptCount, lastAttemptAt,
                    sentAt, source.createdAt(), updatedAt, version);
        }
    }

    static final class InMemoryLocatorVault implements BriefingLocatorVault {
        private final Map<String, String> values = new HashMap<>();
        int resolves;

        @Override
        public void record(String chargeId, String contractingUnitId, String briefingUrl, Instant now) {
            values.put(chargeId + ":" + contractingUnitId, briefingUrl);
        }

        @Override
        public Optional<String> resolve(String chargeId, String contractingUnitId) {
            resolves++;
            return Optional.ofNullable(values.get(chargeId + ":" + contractingUnitId));
        }

        @Override
        public void erase(String chargeId, String contractingUnitId) {
            values.remove(chargeId + ":" + contractingUnitId);
        }
    }

    static final class RecordingTransport implements NoticeTransport {
        final List<OutboundNotice> sent = new ArrayList<>();
        private final List<NoticeDeliveryReceipt> receipts = new ArrayList<>();
        private int nextOutcome;
        private Runnable beforeReturn;

        void queue(NoticeDeliveryReceipt receipt) {
            receipts.add(receipt);
        }

        void beforeReturn(Runnable action) {
            this.beforeReturn = action;
        }

        @Override
        public NoticeDeliveryReceipt send(OutboundNotice notice) {
            sent.add(notice);
            NoticeDeliveryReceipt receipt = nextOutcome < receipts.size()
                    ? receipts.get(nextOutcome++)
                    : NoticeDeliveryReceipt.accepted("provider-" + sent.size());
            if (beforeReturn != null) {
                beforeReturn.run();
            }
            return receipt;
        }
    }

    static final class InMemoryConversations implements ReceptionConversationGateway {
        private final Map<String, ReceptionConversation> values = new LinkedHashMap<>();

        @Override
        public Optional<ReceptionConversation> findByContactId(String contactId) {
            return values.values().stream()
                    .filter(value -> value.contactId().equals(contactId))
                    .findFirst();
        }

        @Override
        public ReceptionConversation save(ReceptionConversation conversation) {
            values.put(conversation.id(), conversation);
            return conversation;
        }

        void put(ReceptionConversation conversation) {
            values.put(conversation.id(), conversation);
        }
    }

    static final class InMemoryOrders implements ContractingOrderGateway {
        private final Map<String, ContractingOrder> values = new LinkedHashMap<>();

        @Override
        public Optional<ContractingOrder> findById(String id) {
            return Optional.ofNullable(values.get(id));
        }

        @Override
        public Optional<ContractingOrder> findByConversationId(String conversationId) {
            return values.values().stream()
                    .filter(value -> value.conversationId().equals(conversationId))
                    .reduce((first, last) -> last);
        }

        @Override
        public Optional<ContractingOrder> findByContactId(String contactId) {
            return values.values().stream()
                    .filter(value -> value.contactId().equals(contactId))
                    .reduce((first, last) -> last);
        }

        @Override
        public List<ContractingOrder> findAllByConversationId(String conversationId) {
            return values.values().stream()
                    .filter(value -> value.conversationId().equals(conversationId)).toList();
        }

        @Override
        public Optional<ContractingOrder> findByContractingUnitId(String contractingUnitId) {
            return values.values().stream()
                    .filter(value -> value.items().stream()
                            .anyMatch(item -> item.contractingUnitId().equals(contractingUnitId)))
                    .findFirst();
        }

        @Override
        public ContractingOrder save(ContractingOrder order) {
            values.put(order.id(), order);
            return order;
        }

        void put(ContractingOrder order) {
            values.put(order.id(), order);
        }
    }

    static final class InMemoryTranscript implements ReceptionTranscriptGateway {
        private final Map<String, ReceptionMessage> byEventId = new LinkedHashMap<>();

        @Override
        public boolean appendIfAbsent(ReceptionMessage message) {
            if (byEventId.containsKey(message.eventId())) {
                return false;
            }
            byEventId.put(message.eventId(), message);
            return true;
        }

        @Override
        public Optional<ReceptionMessage> findByEventId(String eventId) {
            return Optional.ofNullable(byEventId.get(eventId));
        }

        @Override
        public List<ReceptionMessage> findByConversationId(String conversationId) {
            return byEventId.values().stream()
                    .filter(value -> value.conversationId().equals(conversationId))
                    .toList();
        }
    }

    static final class InMemoryAddresses implements ChannelAddressGateway {
        private final Map<String, String> values = new HashMap<>();

        @Override
        public void remember(String contactId, String normalizedAddress) {
            values.put(contactId, normalizedAddress);
        }

        @Override
        public Optional<String> findAddress(String contactId) {
            return Optional.ofNullable(values.get(contactId));
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant value) {
            this.instant = value;
        }

        void advance(java.time.Duration duration) {
            this.instant = this.instant.plus(duration);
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

    static final class MutableFunds {
        boolean exhausted;
    }

    private NoticeTestSupport() {
    }
}
