package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryMode;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryOutcome;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt;
import br.com.urbana.connect.domain.notice.model.NoticeKind;
import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticeStatus;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.notice.port.out.NoticeTransport;
import br.com.urbana.connect.domain.notice.port.out.OperationalNoticeGateway;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Durable dispatcher for exactly the three MVP transactional notices. A worker
 * must win a durable claim before the transport is called; a provider call that
 * cannot be proven is recorded as UNKNOWN and is never resent blindly. Human
 * ownership and exhausted inference funds always suppress delivery, regardless
 * of who generated the text.
 */
public final class OperationalNoticeService {
    private static final Logger LOGGER = LoggerFactory.getLogger(OperationalNoticeService.class);

    public static final String DISPATCH_DISABLED = "DISPATCH_DISABLED";
    public static final String WAITING_CONSENT = "WAITING_CONSENT";
    public static final String CONSENT_WITHDRAWN = "CONSENT_WITHDRAWN";
    public static final String WAITING_HUMAN = "WAITING_HUMAN";
    public static final String WAITING_FUNDS = "WAITING_FUNDS";
    public static final String WAITING_WINDOW = "WAITING_WINDOW";
    public static final String WAITING_RECIPIENT = "WAITING_RECIPIENT";
    public static final String LOCATOR_UNAVAILABLE = "LOCATOR_UNAVAILABLE";
    public static final String BUSY = "BUSY";
    public static final String IN_FLIGHT = "IN_FLIGHT";
    public static final String DELIVERY_UNKNOWN = "DELIVERY_UNKNOWN";
    public static final String DELIVERY_REJECTED = "DELIVERY_REJECTED";
    public static final String DELIVERY_UNCERTAIN = "DELIVERY_UNCERTAIN";

    private final OperationalNoticeGateway notices;
    private final NoticePreferenceGateway preferences;
    private final ReceptionConversationGateway conversations;
    private final ReceptionTranscriptGateway transcript;
    private final ChannelAddressGateway addresses;
    private final BriefingLocatorVault locators;
    private final NoticeTransport transport;
    private final NoticeTemplateCatalog templates;
    private final CommercialPolicyService catalog;
    private final NoticeProperties properties;
    private final BooleanSupplier fundsAllowed;
    private final Clock clock;
    private TermsConsentAuditGateway termsAudits;

    public OperationalNoticeService(OperationalNoticeGateway notices,
                                    NoticePreferenceGateway preferences,
                                    ReceptionConversationGateway conversations,
                                    ReceptionTranscriptGateway transcript,
                                    ChannelAddressGateway addresses,
                                    BriefingLocatorVault locators,
                                    NoticeTransport transport,
                                    NoticeTemplateCatalog templates,
                                    CommercialPolicyService catalog,
                                    NoticeProperties properties,
                                    BooleanSupplier fundsAllowed,
                                    Clock clock) {
        this.notices = Objects.requireNonNull(notices, "notices");
        this.preferences = Objects.requireNonNull(preferences, "preferences");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.transcript = Objects.requireNonNull(transcript, "transcript");
        this.addresses = Objects.requireNonNull(addresses, "addresses");
        this.locators = Objects.requireNonNull(locators, "locators");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.templates = Objects.requireNonNull(templates, "templates");
        this.catalog = catalog;
        this.properties = Objects.requireNonNull(properties, "properties");
        this.fundsAllowed = fundsAllowed == null ? () -> true : fundsAllowed;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * Per-unit environment provenance. The charge does not duplicate the
     * environment, so the durable terms snapshot is the authoritative source
     * for the unit that was actually paid.
     */
    public void setTermsConsentAuditGateway(TermsConsentAuditGateway termsAudits) {
        this.termsAudits = termsAudits;
    }

    public Optional<OperationalNotice> paymentApproved(PaymentCharge charge) {
        Objects.requireNonNull(charge, "charge");
        if (!properties.isEnabled()) {
            return Optional.empty();
        }
        String environment = environmentFor(charge);
        return Optional.of(enqueue(OperationalNotice.paymentApproved(charge.id(),
                charge.contractingUnitId(), charge.conversationId(), charge.contactId(),
                charge.serviceType(), serviceName(charge.serviceType()), environment,
                clock.instant())));
    }

    public List<OperationalNotice> paymentApproved(JointCharge charge) {
        Objects.requireNonNull(charge, "charge");
        if (!properties.isEnabled()) {
            return List.of();
        }
        Instant now = clock.instant();
        return charge.items().stream()
                .map(item -> enqueue(OperationalNotice.paymentApproved(charge.id(),
                        item.contractingUnitId(), charge.conversationId(), charge.contactId(),
                        item.serviceType(), item.serviceName(), item.environmentLabel(), now)))
                .toList();
    }

    public Optional<OperationalNotice> correctionRequested(BriefingDraft draft) {
        Objects.requireNonNull(draft, "draft");
        if (!properties.isEnabled() || draft.chargeId() == null
                || draft.contractingUnitId() == null || draft.contactId() == null) {
            return Optional.empty();
        }
        Instant at = draft.reviewedAt() == null ? clock.instant() : draft.reviewedAt();
        return Optional.of(enqueue(OperationalNotice.correctionRequested(draft.id(),
                draft.revision(), draft.chargeId(), draft.contractingUnitId(),
                draft.conversationId(), draft.contactId(), draft.serviceType(),
                serviceName(draft.serviceType()), draft.environmentName(), at)));
    }

    public Optional<OperationalNotice> briefingApproved(UnitSchedulingHandoff handoff) {
        Objects.requireNonNull(handoff, "handoff");
        if (!properties.isEnabled()) {
            return Optional.empty();
        }
        return Optional.of(enqueue(OperationalNotice.briefingApproved(handoff.id(),
                handoff.briefingId(), handoff.briefingRevision(), handoff.chargeId(),
                handoff.contractingUnitId(), handoff.conversationId(), handoff.contactId(),
                handoff.serviceType(), handoff.serviceName(), handoff.environmentName(),
                handoff.bookingUrl(), clock.instant())));
    }

    public Optional<OperationalNotice> find(String noticeId) {
        return notices.findById(noticeId);
    }

    /** Recovers claims whose worker stopped before the provider boundary. */
    public void recover() {
        Instant now = clock.instant();
        for (OperationalNotice expired : notices.findClaimedExpired(now)) {
            notices.releaseExpiredClaim(expired.id(), now);
        }
        Instant cutoff = now.minus(properties.effectiveSendTimeout());
        for (OperationalNotice uncertain : notices.findSendingOlderThan(cutoff)) {
            notices.expireUncertainSending(uncertain.id(), now);
        }
    }

    public int dispatchPending() {
        if (!properties.isEnabled() || !properties.isDispatchEnabled()) {
            return 0;
        }
        recover();
        int sent = 0;
        Instant now = clock.instant();
        for (OperationalNotice notice : notices.findPending()) {
            if (DELIVERY_REJECTED.equals(notice.blockedReason())
                    && notice.lastAttemptAt() != null
                    && now.isBefore(notice.lastAttemptAt().plus(properties.effectiveSendTimeout()))) {
                // A known rejection may be permanent (for example, an invalid
                // recipient). Do not hammer the provider on every tick; keep
                // the retry available for an authorized operator after the
                // same send-timeout window.
                continue;
            }
            try {
                if (dispatch(notice.id()).sent()) {
                    sent++;
                }
            } catch (RuntimeException failure) {
                LOGGER.warn("notice_dispatch_failed notice={} kind={}", notice.id(), notice.kind());
            }
        }
        return sent;
    }

    public NoticeDispatchResult dispatch(String noticeId) {
        if (!properties.isEnabled() || !properties.isDispatchEnabled()) {
            return NoticeDispatchResult.waiting(noticeId, NoticeStatus.PENDING, DISPATCH_DISABLED);
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            OperationalNotice notice = notices.findById(noticeId).orElse(null);
            if (notice == null) {
                return NoticeDispatchResult.waiting(noticeId, NoticeStatus.CANCELLED, "NOT_FOUND");
            }
            if (notice.isTerminal()) {
                return new NoticeDispatchResult(notice.id(), notice.status(),
                        notice.blockedReason(), notice.isSent());
            }
            if (notice.status() == NoticeStatus.CLAIMED) {
                if (notice.claimExpiresAt() != null
                        && !notice.claimExpiresAt().isAfter(clock.instant())) {
                    notices.releaseExpiredClaim(notice.id(), clock.instant());
                    continue;
                }
                return NoticeDispatchResult.waiting(notice.id(), notice.status(), BUSY);
            }
            if (notice.status() == NoticeStatus.SENDING) {
                return NoticeDispatchResult.waiting(notice.id(), notice.status(), IN_FLIGHT);
            }
            if (notice.status() == NoticeStatus.UNKNOWN) {
                return NoticeDispatchResult.waiting(notice.id(), notice.status(), DELIVERY_UNKNOWN);
            }
            if (notice.status() != NoticeStatus.PENDING) {
                return new NoticeDispatchResult(notice.id(), notice.status(),
                        notice.blockedReason(), false);
            }

            Instant now = clock.instant();
            Gate gate = gate(notice, now);
            if (gate.reason() != null) {
                return waitOrCancel(notice, gate.reason(), now);
            }

            String claimId = UUID.randomUUID().toString();
            Optional<OperationalNotice> claimed = notices.claim(notice.id(), notice.version(),
                    claimId, now, now.plus(properties.effectiveClaimLease()));
            if (claimed.isEmpty()) {
                continue;
            }
            OperationalNotice owned = claimed.orElseThrow();
            Gate confirmed = gate(owned, now);
            if (confirmed.reason() != null) {
                return abandonOrCancel(owned, claimId, confirmed.reason(), now);
            }
            Optional<OperationalNotice> sending = notices.markSending(owned.id(), claimId,
                    confirmed.mode().name(), now);
            if (sending.isEmpty()) {
                continue;
            }
            OperationalNotice sendingNotice = sending.orElseThrow();
            String finalBlock = finalGate(sendingNotice);
            if (finalBlock != null) {
                return abandonOrCancel(sendingNotice, claimId, finalBlock, now);
            }
            OutboundNotice outbound;
            try {
                outbound = build(sendingNotice, confirmed.mode(), confirmed.locator());
            } catch (RuntimeException unavailable) {
                return abandonOrCancel(sendingNotice, claimId, LOCATOR_UNAVAILABLE, clock.instant());
            }
            NoticeDeliveryReceipt receipt;
            try {
                receipt = transport.send(outbound);
            } catch (RuntimeException uncertain) {
                receipt = NoticeDeliveryReceipt.unknown("TRANSPORT_EXCEPTION");
            }
            if (receipt == null || receipt.outcome() == null) {
                receipt = NoticeDeliveryReceipt.unknown("TRANSPORT_RESPONSE_MISSING");
            }
            Instant completedAt = clock.instant();
            if (receipt.outcome() == NoticeDeliveryOutcome.ACCEPTED) {
                Optional<OperationalNotice> delivered = notices.markSent(sendingNotice.id(),
                        claimId, receipt.providerMessageId(), completedAt);
                if (delivered.isPresent()) {
                    return NoticeDispatchResult.sent(delivered.orElseThrow().id());
                }
                // The provider may have accepted the message while the local
                // claim was lost. Never resend; surface the uncertainty.
                notices.markUnknown(sendingNotice.id(), claimId, "LOCAL_ACK_UNCONFIRMED", completedAt);
                return NoticeDispatchResult.waiting(sendingNotice.id(), NoticeStatus.UNKNOWN,
                        DELIVERY_UNKNOWN);
            }
            if (receipt.outcome() == NoticeDeliveryOutcome.UNKNOWN) {
                notices.markUnknown(sendingNotice.id(), claimId, receipt.failureCode(), completedAt);
                return NoticeDispatchResult.waiting(sendingNotice.id(), NoticeStatus.UNKNOWN,
                        DELIVERY_UNKNOWN);
            }
            notices.markRejected(sendingNotice.id(), claimId, receipt.failureCode(), completedAt);
            return NoticeDispatchResult.waiting(sendingNotice.id(), NoticeStatus.PENDING,
                    DELIVERY_REJECTED);
        }
        return NoticeDispatchResult.waiting(noticeId, NoticeStatus.PENDING, BUSY);
    }

    /**
     * Operator reconciliation for an uncertain provider acceptance. It never
     * sends; it only records what the operator verified.
     */
    public Optional<OperationalNotice> resolveUnknown(String noticeId, long expectedVersion,
                                                       boolean accepted, String reference) {
        require(reference, "reference");
        return notices.resolveUnknown(noticeId, expectedVersion, accepted, reference, clock.instant());
    }

    private NoticeDispatchResult waitOrCancel(OperationalNotice notice, String reason, Instant now) {
        if (CONSENT_WITHDRAWN.equals(reason)) {
            Optional<OperationalNotice> cancelled = notices.cancel(notice.id(), notice.version(),
                    reason, now);
            OperationalNotice current = cancelled.orElseGet(() -> notices.findById(notice.id())
                    .orElse(notice));
            return new NoticeDispatchResult(current.id(), current.status(), reason, false);
        }
        AuditResult audit = audit(notice, notice.version(), reason, now);
        return NoticeDispatchResult.waiting(audit.noticeId(), audit.status(), audit.reason());
    }

    private NoticeDispatchResult abandonOrCancel(OperationalNotice notice, String claimId,
                                                  String reason, Instant now) {
        if (CONSENT_WITHDRAWN.equals(reason)) {
            Optional<OperationalNotice> cancelled = notices.cancel(notice.id(), notice.version(),
                    reason, now);
            OperationalNotice current = cancelled.orElseGet(() -> notices.findById(notice.id())
                    .orElse(notice));
            return new NoticeDispatchResult(current.id(), current.status(), reason, false);
        }
        Optional<OperationalNotice> abandoned = notices.abandonClaim(notice.id(), claimId, reason, now);
        OperationalNotice current = abandoned.orElseGet(() -> notices.findById(notice.id())
                .orElse(notice));
        return new NoticeDispatchResult(current.id(), current.status(), reason, false);
    }

    private AuditResult audit(OperationalNotice notice, long expectedVersion, String reason, Instant now) {
        Optional<OperationalNotice> suppressed = notices.suppress(notice.id(), expectedVersion,
                reason, now);
        OperationalNotice current = suppressed.orElseGet(() -> notices.findById(notice.id())
                .orElse(notice));
        return new AuditResult(current.id(), current.status(), reason);
    }

    private Gate gate(OperationalNotice notice, Instant now) {
        NoticePreference preference = preferences.find(notice.contactId(),
                notice.contractingUnitId()).orElse(null);
        if (preference == null || preference.status() == br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus.OFFERED) {
            return Gate.wait(WAITING_CONSENT);
        }
        if (preference.isWithdrawn()) {
            return Gate.wait(CONSENT_WITHDRAWN);
        }
        ReceptionConversation conversation = conversations.findByContactId(notice.contactId())
                .orElse(null);
        if (conversation == null) {
            return Gate.wait("CONVERSATION_UNAVAILABLE");
        }
        if (conversation.isHuman()) {
            return Gate.wait(WAITING_HUMAN);
        }
        if (!fundsAllowed.getAsBoolean()) {
            return Gate.wait(WAITING_FUNDS);
        }
        String phone = addresses.findAddress(notice.contactId())
                .filter(value -> !value.isBlank())
                .orElse(null);
        if (phone == null) {
            return Gate.wait(WAITING_RECIPIENT);
        }
        String locator;
        try {
            locator = resolveLocator(notice);
        } catch (RuntimeException unavailable) {
            return Gate.wait(LOCATOR_UNAVAILABLE);
        }
        if (locator == null || locator.isBlank()) {
            return Gate.wait(LOCATOR_UNAVAILABLE);
        }
        if (customerWindowOpen(conversation.id(), now)) {
            return Gate.send(NoticeDeliveryMode.FREE_TEXT, locator);
        }
        if (templates.approved(notice.kind()).isPresent()) {
            return Gate.send(NoticeDeliveryMode.TEMPLATE, locator);
        }
        return Gate.wait(WAITING_WINDOW);
    }

    private String finalGate(OperationalNotice notice) {
        NoticePreference preference = preferences.find(notice.contactId(),
                notice.contractingUnitId()).orElse(null);
        if (preference == null
                || preference.status() == br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus.OFFERED) {
            return WAITING_CONSENT;
        }
        if (preference.isWithdrawn()) {
            return CONSENT_WITHDRAWN;
        }
        ReceptionConversation conversation = conversations.findByContactId(notice.contactId())
                .orElse(null);
        if (conversation == null) {
            return "CONVERSATION_UNAVAILABLE";
        }
        if (conversation.isHuman()) {
            return WAITING_HUMAN;
        }
        if (!fundsAllowed.getAsBoolean()) {
            return WAITING_FUNDS;
        }
        return null;
    }

    private String resolveLocator(OperationalNotice notice) {
        if (notice.kind() == NoticeKind.BRIEFING_APPROVED) {
            return notice.bookingUrl();
        }
        return locators.resolve(notice.chargeId(), notice.contractingUnitId()).orElse(null);
    }

    private OutboundNotice build(OperationalNotice notice, NoticeDeliveryMode mode, String locator) {
        String unit = unitLabel(notice);
        String body = switch (notice.kind()) {
            case PAYMENT_APPROVED -> "Pagamento aprovado. O briefing de " + unit
                    + " está disponível: " + locator;
            case CORRECTION_REQUESTED -> "A revisão do briefing de " + unit
                    + " pediu correções. Continue pelo mesmo link: " + locator;
            case BRIEFING_APPROVED -> "O briefing de " + unit
                    + " foi aprovado. Escolha um horário para o bate-papo: " + locator;
        };
        String phone = addresses.findAddress(notice.contactId())
                .filter(value -> !value.isBlank())
                .orElseThrow(() -> new IllegalStateException("recipient disappeared"));
        if (mode == NoticeDeliveryMode.FREE_TEXT) {
            return new OutboundNotice(notice.kind(), phone, mode, body, null, null, List.of());
        }
        NoticeTemplateCatalog.ApprovedTemplate template = templates.approved(notice.kind())
                .orElseThrow(() -> new IllegalStateException("approved template disappeared"));
        List<String> parameters = List.of(notice.serviceName(),
                notice.environmentName() == null ? "" : notice.environmentName(), locator);
        return new OutboundNotice(notice.kind(), phone, mode, "", template.name(),
                template.language(), parameters);
    }

    private String unitLabel(OperationalNotice notice) {
        if (notice.environmentName() == null || notice.environmentName().isBlank()) {
            return notice.serviceName();
        }
        return notice.serviceName() + " (" + notice.environmentName() + ")";
    }

    private boolean customerWindowOpen(String conversationId, Instant now) {
        Duration window = properties.effectiveCustomerServiceWindow();
        return transcript.findByConversationId(conversationId).stream()
                .filter(message -> message.direction() == ReceptionMessageDirection.INBOUND
                        && message.senderType() == ReceptionMessageSender.CONTACT)
                .map(ReceptionMessage::createdAt)
                .max(Comparator.naturalOrder())
                .map(lastInbound -> now.isBefore(lastInbound.plus(window)))
                .orElse(false);
    }

    private String environmentFor(PaymentCharge charge) {
        if (termsAudits != null && charge.termsPresentationId() != null) {
            Optional<TermsConsentAudit> audit = termsAudits.findByPresentationId(
                    charge.termsPresentationId());
            if (audit.isPresent()) {
                return audit.orElseThrow().environmentLabelSnapshot();
            }
        }
        return conversations.findByContactId(charge.contactId())
                .map(ReceptionConversation::environmentLabel)
                .orElse(null);
    }

    private OperationalNotice enqueue(OperationalNotice notice) {
        return notices.insertIfAbsent(notice).notice();
    }

    private String serviceName(String serviceType) {
        if (catalog != null) {
            try {
                return catalog.service(serviceType).name();
            } catch (RuntimeException unavailable) {
                // fall through to the catalog code, never to private content
            }
        }
        return serviceType;
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private record Gate(String reason, NoticeDeliveryMode mode, String locator) {
        static Gate wait(String reason) {
            return new Gate(reason, null, null);
        }

        static Gate send(NoticeDeliveryMode mode, String locator) {
            return new Gate(null, mode, locator);
        }
    }

    private record AuditResult(String noticeId, NoticeStatus status, String reason) {
    }
}
