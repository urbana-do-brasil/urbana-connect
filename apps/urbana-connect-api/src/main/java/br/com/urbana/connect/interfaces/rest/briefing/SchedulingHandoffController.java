package br.com.urbana.connect.interfaces.rest.briefing;

import br.com.urbana.connect.application.briefing.BriefingArchitectAuthenticator;
import br.com.urbana.connect.application.briefing.BriefingException;
import br.com.urbana.connect.application.scheduling.SchedulingHandoffService;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Read-only authorized surface for the unit scheduling handoff. It carries the
 * queued booking link and the unit context only; customer identity, briefing
 * answers and attachments stay out of this response.
 */
@RestController
@RequestMapping("/api/briefing/architect/scheduling")
@ConditionalOnProperty(name = "urbana.scheduling.enabled", havingValue = "true")
public class SchedulingHandoffController {
    private final BriefingArchitectAuthenticator authenticator;
    private final SchedulingHandoffService service;

    public SchedulingHandoffController(BriefingArchitectAuthenticator authenticator,
                                       SchedulingHandoffService service) {
        this.authenticator = authenticator;
        this.service = service;
    }

    @GetMapping("/queue")
    public ResponseEntity<QueueResponse> queue(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        BriefingArchitectPrincipal principal = authenticate(authorization);
        List<SchedulingHandoffView> items = service.queueFor(principal).stream()
                .map(SchedulingHandoffView::from)
                .toList();
        int queued = (int) items.stream()
                .filter(item -> UnitSchedulingHandoff.QUEUED.equals(item.deliveryStatus()))
                .count();
        int ready = (int) items.stream().filter(SchedulingHandoffView::handoffReady).count();
        return ok(new QueueResponse(items, queued, ready));
    }

    @GetMapping("/{handoffId}")
    public ResponseEntity<SchedulingHandoffView> handoff(
            @PathVariable String handoffId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        BriefingArchitectPrincipal principal = authenticate(authorization);
        return ok(SchedulingHandoffView.from(service.viewFor(principal, handoffId)));
    }

    private BriefingArchitectPrincipal authenticate(String authorization) {
        return authenticator.authenticate(authorization).orElseThrow(BriefingException::principalRequired);
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(body);
    }

    public record QueueResponse(List<SchedulingHandoffView> items, int queuedCount, int handoffReadyCount) {
        public QueueResponse {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record SchedulingHandoffView(String id, String briefingId, long briefingRevision,
                                        String chargeId, String contractingUnitId, String serviceType,
                                        String serviceName, String environmentName, String bookingUrl,
                                        String deliveryStatus, Instant queuedAt, Instant sentAt,
                                        Instant handoffReadyAt, String deliveryBlockedReason,
                                        Instant lastAttemptAt, int deliveryAttempts,
                                        boolean handoffReady) {
        static SchedulingHandoffView from(
                SchedulingHandoffService.SchedulingHandoffView view) {
            return new SchedulingHandoffView(view.id(), view.briefingId(), view.briefingRevision(),
                    view.chargeId(), view.contractingUnitId(), view.serviceType(), view.serviceName(),
                    view.environmentName(), view.bookingUrl(), view.deliveryStatus(), view.queuedAt(),
                    view.sentAt(), view.handoffReadyAt(), view.deliveryBlockedReason(),
                    view.lastAttemptAt(), view.deliveryAttempts(), view.handoffReady());
        }
    }
}
