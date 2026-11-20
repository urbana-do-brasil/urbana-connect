package br.com.urbana.connect.application.scheduling;

import br.com.urbana.connect.application.briefing.BriefingException;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageDirection;
import br.com.urbana.connect.domain.reception.model.ReceptionMessageSender;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import br.com.urbana.connect.domain.scheduling.model.ApprovedBriefingCandidate;
import br.com.urbana.connect.domain.scheduling.model.SchedulingDeliveryReceipt;
import br.com.urbana.connect.domain.scheduling.model.SchedulingLinkMessage;
import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import br.com.urbana.connect.domain.scheduling.port.out.ApprovedBriefingReader;
import br.com.urbana.connect.domain.scheduling.port.out.SchedulingLinkSender;
import br.com.urbana.connect.domain.scheduling.port.out.UnitSchedulingHandoffGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * T08 application boundary. Approved briefing revisions are reconciled into
 * durable, unit-scoped handoffs with the authoritative booking link. Automatic
 * delivery stays queued whenever the conversation is paused, the paid-inference
 * funds are exhausted, the WhatsApp customer-service window is closed, or the
 * unit is no longer approved at the same revision.
 *
 * <p>The port records transport acceptance as {@code SENT}; only then the
 * context becomes {@code HANDOFF_READY}. Neither state means the customer
 * booked a slot. Google Agenda remains the booking source of truth.</p>
 */
public final class SchedulingHandoffService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SchedulingHandoffService.class);

    public static final String BRIEFING_NOT_READY = "BRIEFING_NOT_READY";
    public static final String CONVERSATION_UNAVAILABLE = "CONVERSATION_UNAVAILABLE";
    public static final String HUMAN_PAUSE = "HUMAN_PAUSE";
    public static final String FUNDS_PAUSE = "FUNDS_PAUSE";
    public static final String WINDOW_CLOSED = "WINDOW_CLOSED";
    public static final String RECIPIENT_UNAVAILABLE = "RECIPIENT_UNAVAILABLE";
    public static final String DELIVERY_REJECTED = "DELIVERY_REJECTED";

    private final UnitSchedulingHandoffGateway handoffs;
    private final ApprovedBriefingReader approvedBriefings;
    private final ReceptionConversationGateway conversations;
    private final ReceptionTranscriptGateway transcript;
    private final ChannelAddressGateway addresses;
    private final CommercialPolicyService catalog;
    private final SchedulingLinkSender sender;
    private final SchedulingMessageRenderer renderer;
    private final SchedulingProperties properties;
    private final BooleanSupplier fundsAllowed;
    private final Clock clock;
    private final String bookingUrl;

    public SchedulingHandoffService(UnitSchedulingHandoffGateway handoffs,
                                    ApprovedBriefingReader approvedBriefings,
                                    ReceptionConversationGateway conversations,
                                    ReceptionTranscriptGateway transcript,
                                    ChannelAddressGateway addresses,
                                    CommercialPolicyService catalog,
                                    SchedulingLinkSender sender,
                                    SchedulingMessageRenderer renderer,
                                    SchedulingProperties properties,
                                    BooleanSupplier fundsAllowed,
                                    Clock clock) {
        this.handoffs = Objects.requireNonNull(handoffs, "handoffs");
        this.approvedBriefings = Objects.requireNonNull(approvedBriefings, "approvedBriefings");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.transcript = transcript;
        this.addresses = Objects.requireNonNull(addresses, "addresses");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.fundsAllowed = fundsAllowed == null ? () -> true : fundsAllowed;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.bookingUrl = properties.isEnabled() ? properties.validatedBookingUri().toString() : null;
    }

    /**
     * Materializes one handoff per approved briefing revision and retries any
     * queued handoff through the gates. Repeated ticks are idempotent: the
     * durable key is {@code briefingId + revision}.
     */
    public int reconcileApproved() {
        if (!properties.isEnabled()) {
            return 0;
        }
        int created = 0;
        for (ApprovedBriefingCandidate candidate : approvedBriefings.findApproved()) {
            try {
                if (materialize(candidate).created()) {
                    created++;
                }
            } catch (RuntimeException failure) {
                // One malformed historical approval must not block the rest of
                // the queue; the human review state stays untouched.
                LOGGER.warn("scheduling_candidate_skipped briefing={}", candidate.briefingId(), failure);
            }
        }
        if (properties.isDispatchEnabled()) {
            dispatchPending();
        }
        return created;
    }

    public List<SchedulingHandoffView> queueFor(BriefingArchitectPrincipal principal) {
        Objects.requireNonNull(principal, "principal");
        if (!properties.isEnabled()) {
            return List.of();
        }
        return handoffs.findByArchitectId(principal.id()).stream()
                .sorted(Comparator.comparing(UnitSchedulingHandoff::queuedAt)
                        .thenComparing(UnitSchedulingHandoff::id))
                .map(this::view)
                .toList();
    }

    public SchedulingHandoffView viewFor(BriefingArchitectPrincipal principal, String handoffId) {
        Objects.requireNonNull(principal, "principal");
        UnitSchedulingHandoff handoff = handoffs.findById(handoffId)
                .filter(found -> found.architectId().equals(principal.id()))
                .orElseThrow(BriefingException::notFound);
        return view(handoff);
    }

    /**
     * Retries every queued handoff through the same gates. The automatic
     * scheduler calls this after reconciling approvals; #78 may also invoke it
     * when a notification window opens.
     */
    public int dispatchPending() {
        if (!properties.isEnabled() || !properties.isDispatchEnabled()) {
            return 0;
        }
        int ready = 0;
        for (UnitSchedulingHandoff handoff : handoffs.findQueued()) {
            SchedulingHandoffView dispatched = deliver(handoff.id());
            if (dispatched.handoffReady()) {
                ready++;
            }
        }
        return ready;
    }

    /**
     * One delivery attempt for an authorized caller. Suppressed handoffs stay
     * QUEUED with a machine-readable reason and no sent timestamp.
     */
    public SchedulingHandoffView deliver(String handoffId) {
        UnitSchedulingHandoff handoff = handoffs.findById(handoffId)
                .orElseThrow(BriefingException::notFound);
        if (!properties.isEnabled() || !properties.isDispatchEnabled() || !handoff.isQueued()) {
            return view(handoff);
        }
        Instant now = clock.instant();
        String blocked = blockReason(handoff, now);
        if (blocked != null) {
            UnitSchedulingHandoff current = handoffs.recordBlocked(handoff.id(), handoff.version(), blocked, now)
                    .orElseGet(() -> reload(handoff.id()));
            return view(current);
        }
        String address = addresses.findAddress(handoff.contactId())
                .filter(value -> !value.isBlank())
                .orElseThrow(() -> new IllegalStateException("validated recipient disappeared"));
        SchedulingLinkMessage message = new SchedulingLinkMessage(address, handoff.bookingUrl(),
                handoff.briefingId(), handoff.briefingRevision(), handoff.contractingUnitId(),
                handoff.serviceName(), handoff.environmentName());
        SchedulingDeliveryReceipt receipt;
        try {
            receipt = sender.send(message, renderer.render(message));
        } catch (RuntimeException failure) {
            LOGGER.warn("scheduling_handoff_transport_failed handoff={} unit={}", handoff.id(),
                    handoff.contractingUnitId(), failure);
            receipt = SchedulingDeliveryReceipt.rejected(DELIVERY_REJECTED);
        }
        if (receipt == null || !receipt.accepted()) {
            Instant failedAt = clock.instant();
            UnitSchedulingHandoff current = handoffs.recordBlocked(handoff.id(), handoff.version(),
                            DELIVERY_REJECTED, failedAt)
                    .orElseGet(() -> reload(handoff.id()));
            return view(current);
        }
        Instant sentAt = clock.instant();
        UnitSchedulingHandoff sent = handoffs.markSent(handoff.id(), handoff.version(), sentAt)
                .orElseGet(() -> reload(handoff.id()));
        if (sent.isSent()) {
            String sentId = sent.id();
            sent = handoffs.markHandoffReady(sent.id(), sent.version(), clock.instant())
                    .orElseGet(() -> reload(sentId));
        }
        if (sent.isHandoffReady()) {
            LOGGER.info("scheduling_handoff_ready handoff={} unit={}", sent.id(),
                    sent.contractingUnitId());
        } else {
            LOGGER.warn("scheduling_handoff_sent_without_context handoff={} unit={}", sent.id(),
                    sent.contractingUnitId());
        }
        return view(sent);
    }

    private UnitSchedulingHandoffGateway.InsertResult materialize(ApprovedBriefingCandidate candidate) {
        String key = candidate.briefingId() + ":" + candidate.briefingRevision();
        String id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        UnitSchedulingHandoff handoff = UnitSchedulingHandoff.queued(id, candidate.briefingId(),
                candidate.briefingRevision(), candidate.chargeId(), candidate.contractingUnitId(),
                candidate.conversationId(), candidate.contactId(), candidate.architectId(),
                candidate.serviceType(), serviceName(candidate.serviceType()),
                candidate.environmentName(), bookingUrl, clock.instant());
        return handoffs.insertIfAbsent(handoff);
    }

    private String blockReason(UnitSchedulingHandoff handoff, Instant now) {
        if (!approvedBriefings.isApprovedAtRevision(handoff.briefingId(), handoff.briefingRevision())) {
            return BRIEFING_NOT_READY;
        }
        var conversation = conversations.findByContactId(handoff.contactId());
        if (conversation.isEmpty()) {
            return CONVERSATION_UNAVAILABLE;
        }
        if (conversation.orElseThrow().isHuman()) {
            return HUMAN_PAUSE;
        }
        if (!fundsAllowed.getAsBoolean()) {
            return FUNDS_PAUSE;
        }
        if (!customerWindowOpen(conversation.orElseThrow().id(), now)) {
            return WINDOW_CLOSED;
        }
        if (addresses.findAddress(handoff.contactId()).filter(value -> !value.isBlank()).isEmpty()) {
            return RECIPIENT_UNAVAILABLE;
        }
        return null;
    }

    private boolean customerWindowOpen(String conversationId, Instant now) {
        if (transcript == null) {
            return false;
        }
        Duration window = properties.effectiveCustomerServiceWindow();
        return transcript.findByConversationId(conversationId).stream()
                .filter(message -> message.direction() == ReceptionMessageDirection.INBOUND
                        && message.senderType() == ReceptionMessageSender.CONTACT)
                .map(ReceptionMessage::createdAt)
                .max(Comparator.naturalOrder())
                .map(lastInbound -> now.isBefore(lastInbound.plus(window)))
                .orElse(false);
    }

    private UnitSchedulingHandoff reload(String handoffId) {
        return handoffs.findById(handoffId).orElseThrow(BriefingException::notFound);
    }

    private String serviceName(String serviceType) {
        try {
            return catalog.service(serviceType).name();
        } catch (RuntimeException unavailable) {
            return serviceType;
        }
    }

    private SchedulingHandoffView view(UnitSchedulingHandoff handoff) {
        return new SchedulingHandoffView(handoff.id(), handoff.briefingId(), handoff.briefingRevision(),
                handoff.chargeId(), handoff.contractingUnitId(), handoff.serviceType(),
                handoff.serviceName(), handoff.environmentName(), handoff.bookingUrl(),
                handoff.status(), handoff.queuedAt(), handoff.sentAt(), handoff.handoffReadyAt(),
                handoff.deliveryBlockedReason(), handoff.lastAttemptAt(), handoff.deliveryAttempts(),
                handoff.isHandoffReady());
    }

    /** Public read model without customer identity or briefing content. */
    public record SchedulingHandoffView(String id, String briefingId, long briefingRevision,
                                        String chargeId, String contractingUnitId, String serviceType,
                                        String serviceName, String environmentName, String bookingUrl,
                                        String deliveryStatus, Instant queuedAt, Instant sentAt,
                                        Instant handoffReadyAt, String deliveryBlockedReason,
                                        Instant lastAttemptAt, int deliveryAttempts,
                                        boolean handoffReady) {
    }
}
