package br.com.urbana.connect.application.scheduling;

import br.com.urbana.connect.application.briefing.BriefingException;
import br.com.urbana.connect.application.notice.NoticeDispatchResult;
import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.scheduling.model.ApprovedBriefingCandidate;
import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import br.com.urbana.connect.domain.scheduling.port.out.ApprovedBriefingReader;
import br.com.urbana.connect.domain.scheduling.port.out.UnitSchedulingHandoffGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * T08 application boundary. Approved briefing revisions are reconciled into
 * durable, unit-scoped handoffs with the authoritative booking link. Automatic
 * delivery stays queued whenever the conversation is paused, the paid-inference
 * funds are exhausted, the WhatsApp customer-service window is closed, or the
 * unit is no longer approved at the same revision.
 *
 * <p>The durable notice outbox records transport acceptance. The handoff then
 * moves atomically to {@code HANDOFF_READY} with both {@code sentAt} and
 * {@code handoffReadyAt}; the legacy {@code SENT} state remains recoverable but
 * is never treated as booking evidence. Google Agenda remains the booking
 * source of truth.</p>
 */
public final class SchedulingHandoffService implements SchedulingHandoffLookup {
    private static final Logger LOGGER = LoggerFactory.getLogger(SchedulingHandoffService.class);

    public static final String BRIEFING_NOT_READY = "BRIEFING_NOT_READY";
    public static final String CONVERSATION_UNAVAILABLE = "CONVERSATION_UNAVAILABLE";
    public static final String HUMAN_PAUSE = "HUMAN_PAUSE";
    public static final String FUNDS_PAUSE = "FUNDS_PAUSE";
    public static final String WINDOW_CLOSED = "WINDOW_CLOSED";
    public static final String RECIPIENT_UNAVAILABLE = "RECIPIENT_UNAVAILABLE";
    public static final String DELIVERY_REJECTED = "DELIVERY_REJECTED";
    public static final String NOTICE_OUTBOX_DISABLED = "NOTICE_OUTBOX_DISABLED";

    private final UnitSchedulingHandoffGateway handoffs;
    private final ApprovedBriefingReader approvedBriefings;
    private final CommercialPolicyService catalog;
    private final SchedulingProperties properties;
    private final Clock clock;
    private final String bookingUrl;
    private OperationalNoticeService operationalNotices;

    public SchedulingHandoffService(UnitSchedulingHandoffGateway handoffs,
                                    ApprovedBriefingReader approvedBriefings,
                                    CommercialPolicyService catalog,
                                    SchedulingProperties properties,
                                    Clock clock) {
        this.handoffs = Objects.requireNonNull(handoffs, "handoffs");
        this.approvedBriefings = Objects.requireNonNull(approvedBriefings, "approvedBriefings");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.bookingUrl = properties.isEnabled() ? properties.validatedBookingUri().toString() : null;
    }

    /**
     * T09 transport boundary. Every send is claimed in the durable notice
     * outbox before the provider call. Without it, the handoff stays queued
     * instead of falling back to an unclaimed direct send.
     */
    public void setOperationalNotices(OperationalNoticeService operationalNotices) {
        this.operationalNotices = operationalNotices;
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

    @Override
    public List<SchedulingHandoffView> handoffsFor(String contactId, String conversationId) {
        if (!properties.isEnabled() || contactId == null || contactId.isBlank()
                || conversationId == null || conversationId.isBlank()) {
            return List.of();
        }
        return handoffs.findByContactId(contactId).stream()
                .filter(handoff -> conversationId.equals(handoff.conversationId()))
                .sorted(Comparator.comparing(UnitSchedulingHandoff::queuedAt)
                        .thenComparing(UnitSchedulingHandoff::id))
                .map(this::view)
                .toList();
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
        if (operationalNotices != null) {
            // A notice already accepted by the provider may have crashed before
            // the handoff CAS. Promote it without calling the provider again.
            operationalNotices.recover();
            for (UnitSchedulingHandoff sent : handoffs.findSent()) {
                if (promoteSentHandoff(sent.id())) {
                    ready++;
                }
            }
        }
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
        if (operationalNotices == null) {
            UnitSchedulingHandoff current = handoffs.recordBlocked(handoff.id(), handoff.version(),
                            NOTICE_OUTBOX_DISABLED, now)
                    .orElseGet(() -> reload(handoff.id()));
            return view(current);
        }
        return deliverThroughNotices(handoff, now);
    }

    private SchedulingHandoffView deliverThroughNotices(UnitSchedulingHandoff handoff, Instant now) {
        if (!approvedBriefings.isApprovedAtRevision(handoff.briefingId(), handoff.briefingRevision())) {
            UnitSchedulingHandoff blocked = handoffs.recordBlocked(handoff.id(), handoff.version(),
                            BRIEFING_NOT_READY, now)
                    .orElseGet(() -> reload(handoff.id()));
            return view(blocked);
        }
        var notice = operationalNotices.briefingApproved(handoff).orElse(null);
        if (notice == null) {
            return view(reload(handoff.id()));
        }
        NoticeDispatchResult result = operationalNotices.dispatch(notice.id());
        if (result.sent()) {
            return view(promoteAcceptedHandoff(handoff.id(), clock.instant()));
        }
        String reason = transportReason(result.reason());
        if (reason != null) {
            UnitSchedulingHandoff current = reload(handoff.id());
            if (current.isQueued()) {
                String currentId = current.id();
                current = handoffs.recordBlocked(currentId, current.version(), reason,
                                clock.instant())
                        .orElseGet(() -> reload(currentId));
            }
            return view(current);
        }
        return view(reload(handoff.id()));
    }

    private String transportReason(String reason) {
        if (reason == null) {
            return null;
        }
        return switch (reason) {
            case "WAITING_HUMAN" -> HUMAN_PAUSE;
            case "WAITING_FUNDS" -> FUNDS_PAUSE;
            case "WAITING_WINDOW" -> WINDOW_CLOSED;
            case "WAITING_RECIPIENT" -> RECIPIENT_UNAVAILABLE;
            case "WAITING_CONSENT" -> "WAITING_CONSENT";
            case "CONSENT_WITHDRAWN" -> "CONSENT_WITHDRAWN";
            case "LOCATOR_UNAVAILABLE" -> "LOCATOR_UNAVAILABLE";
            case "CONVERSATION_UNAVAILABLE" -> CONVERSATION_UNAVAILABLE;
            case "DELIVERY_REJECTED" -> DELIVERY_REJECTED;
            case "DELIVERY_UNKNOWN" -> "DELIVERY_UNKNOWN";
            case "DISPATCH_DISABLED" -> "AUTOMATIC_DELIVERY_DISABLED";
            case "RETRY_BACKOFF", "BUSY", "IN_FLIGHT" -> null;
            default -> reason;
        };
    }

    private UnitSchedulingHandoff promoteAcceptedHandoff(String handoffId, Instant now) {
        UnitSchedulingHandoff current = reload(handoffId);
        if (current.isHandoffReady()) {
            return current;
        }
        if (current.isQueued()) {
            return handoffs.markHandoffAccepted(current.id(), current.version(), now)
                    .orElseGet(() -> reload(current.id()));
        }
        if (current.isSent()) {
            return handoffs.markHandoffReady(current.id(), current.version(), now)
                    .orElseGet(() -> reload(current.id()));
        }
        return current;
    }

    private boolean promoteSentHandoff(String handoffId) {
        UnitSchedulingHandoff current = reload(handoffId);
        if (current.isHandoffReady()) {
            return true;
        }
        if (current.isSent()) {
            return handoffs.markHandoffReady(current.id(), current.version(), clock.instant())
                    .map(UnitSchedulingHandoff::isHandoffReady)
                    .orElseGet(() -> reload(current.id()).isHandoffReady());
        }
        return false;
    }

    private UnitSchedulingHandoffGateway.InsertResult materialize(ApprovedBriefingCandidate candidate) {
        String key = candidate.briefingId() + ":" + candidate.briefingRevision();
        String id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        UnitSchedulingHandoff handoff = UnitSchedulingHandoff.queued(id, candidate.briefingId(),
                candidate.briefingRevision(), candidate.chargeId(), candidate.contractingUnitId(),
                candidate.conversationId(), candidate.contactId(), candidate.architectId(),
                candidate.serviceType(), serviceName(candidate.serviceType()),
                candidate.environmentName(), bookingUrl, clock.instant());
        UnitSchedulingHandoffGateway.InsertResult inserted = handoffs.insertIfAbsent(handoff);
        if (operationalNotices != null) {
            try {
                operationalNotices.briefingApproved(inserted.handoff());
            } catch (RuntimeException failure) {
                LOGGER.warn("scheduling_handoff_notice_not_queued handoff={} unit={}",
                        inserted.handoff().id(), inserted.handoff().contractingUnitId());
            }
        }
        return inserted;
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
