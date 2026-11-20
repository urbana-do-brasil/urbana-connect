package br.com.urbana.connect.interfaces.rest.briefing;

import br.com.urbana.connect.application.briefing.BriefingException;
import br.com.urbana.connect.application.briefing.BriefingRetentionService;
import br.com.urbana.connect.application.briefing.RetentionOperationsAuthenticator;
import br.com.urbana.connect.application.briefing.RetentionOperationsAuthenticator.RetentionOperationsPrincipal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Isolated, default-off retention operations surface. It lists the exact
 * criteria used for each unit and requires a final explicit approval before a
 * destructive expunge. It is not the architect review channel and never
 * accepts a customer briefing token.
 */
@RestController
@RequestMapping("/api/briefing/retention/operations")
@ConditionalOnProperty(name = "urbana.briefing.retention.operations-enabled", havingValue = "true")
public class RetentionOperationsController {
    private final RetentionOperationsAuthenticator authenticator;
    private final BriefingRetentionService service;

    public RetentionOperationsController(RetentionOperationsAuthenticator authenticator,
                                         BriefingRetentionService service) {
        this.authenticator = authenticator;
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<OperationsResponse> operations(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authenticate(authorization);
        BriefingRetentionService.OperationsReport report = service.operations();
        return ok(new OperationsResponse(PolicyResponse.from(report.policy()),
                report.operations().stream().map(OperationResponse::from).toList()));
    }

    @PostMapping("/{briefingId}/cancellation-requests")
    public ResponseEntity<OperationResponse> requestCancellation(
            @PathVariable String briefingId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) ReasonRequest request) {
        RetentionOperationsPrincipal principal = authenticate(authorization);
        if (request == null) {
            throw BriefingException.retentionInvalid("reason body is required");
        }
        service.requestCancellation(briefingId, request.reason(), principal.id());
        return ok(operationView(briefingId));
    }

    @PostMapping("/{briefingId}/cancellation-decisions")
    public ResponseEntity<OperationResponse> decideCancellation(
            @PathVariable String briefingId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) CancellationDecisionRequest request) {
        RetentionOperationsPrincipal principal = authenticate(authorization);
        if (request == null) {
            throw BriefingException.retentionInvalid("cancellation decision body is required");
        }
        service.decideCancellation(briefingId, request.decision(), request.reason(), principal.id());
        return ok(operationView(briefingId));
    }

    @PostMapping("/{briefingId}/holds")
    public ResponseEntity<OperationResponse> placeHold(
            @PathVariable String briefingId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) ReasonRequest request) {
        RetentionOperationsPrincipal principal = authenticate(authorization);
        if (request == null) {
            throw BriefingException.retentionInvalid("hold reason is required");
        }
        service.placeHold(briefingId, request.reason(), principal.id());
        return ok(operationView(briefingId));
    }

    @PostMapping("/{briefingId}/holds/release")
    public ResponseEntity<OperationResponse> releaseHold(
            @PathVariable String briefingId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        RetentionOperationsPrincipal principal = authenticate(authorization);
        service.releaseHold(briefingId, principal.id());
        return ok(operationView(briefingId));
    }

    @PostMapping("/{briefingId}/purge")
    public ResponseEntity<OperationResponse> purge(
            @PathVariable String briefingId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) PurgeRequest request) {
        RetentionOperationsPrincipal principal = authenticate(authorization);
        if (request == null || !Boolean.TRUE.equals(request.approved())) {
            throw BriefingException.retentionInvalid("explicit final approval is required");
        }
        BriefingRetentionService.OperationsReport report = service.operations();
        BriefingRetentionService.OperationView view = report.operations().stream()
                .filter(item -> item.briefingId().equals(briefingId))
                .findFirst()
                .orElseThrow(BriefingException::notFound);
        if (!view.eligibleNow() && !"DISPOSED".equals(view.status())
                && !"DISPOSING".equals(view.status())) {
            throw BriefingException.retentionNotEligible(view.blockingReasons());
        }
        service.purge(briefingId, request.reason(), principal.id());
        return ok(operationView(briefingId));
    }

    private OperationResponse operationView(String briefingId) {
        return service.operations().operations().stream()
                .filter(item -> item.briefingId().equals(briefingId))
                .findFirst()
                .map(OperationResponse::from)
                .orElseThrow(BriefingException::notFound);
    }

    private RetentionOperationsPrincipal authenticate(String authorization) {
        return authenticator.authenticate(authorization)
                .orElseThrow(BriefingException::retentionPrincipalRequired);
    }

    private static ResponseEntity<OperationsResponse> ok(OperationsResponse response) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(response);
    }

    private static ResponseEntity<OperationResponse> ok(OperationResponse response) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(response);
    }

    public record ReasonRequest(String reason) {
    }

    public record CancellationDecisionRequest(String decision, String reason) {
    }

    public record PurgeRequest(Boolean approved, String reason) {
    }

    public record OperationsResponse(PolicyResponse policy, List<OperationResponse> operations) {
        public OperationsResponse {
            operations = operations == null ? List.of() : List.copyOf(operations);
        }
    }

    public record PolicyResponse(int supportMonths, boolean calendarMonths,
                                 boolean deliveryRequiredForCancellationDisposal,
                                 boolean activeHoldBlocksDisposal,
                                 boolean underReviewCancellationBlocksDisposal,
                                 boolean contractualAndFinancialHistoryPreserved,
                                 boolean automaticSchedulerEnabled) {
        static PolicyResponse from(BriefingRetentionService.PolicyView policy) {
            return new PolicyResponse(policy.supportMonths(), policy.calendarMonths(),
                    policy.deliveryRequiredForCancellationDisposal(),
                    policy.activeHoldBlocksDisposal(),
                    policy.underReviewCancellationBlocksDisposal(),
                    policy.contractualAndFinancialHistoryPreserved(),
                    policy.automaticSchedulerEnabled());
        }
    }

    public record OperationResponse(
            String briefingId,
            String contractingUnitId,
            String chargeId,
            String status,
            String retentionBasis,
            String deliveryDate,
            String supportEndsOn,
            String deliveryRegisteredBy,
            Instant deliveryRegisteredAt,
            String cancellationStatus,
            String cancellationReason,
            String cancellationRequestedBy,
            Instant cancellationRequestedAt,
            String cancellationDecisionReason,
            String cancellationDecidedBy,
            Instant cancellationDecidedAt,
            boolean holdActive,
            String holdReason,
            String holdPlacedBy,
            Instant holdPlacedAt,
            String holdReleasedBy,
            Instant holdReleasedAt,
            boolean eligibleNow,
            boolean retryable,
            List<String> blockingReasons,
            String disposedBy,
            Instant disposedAt,
            String lastFailure,
            int purgedAttachments,
            int purgedFiles,
            Instant updatedAt) {

        static OperationResponse from(BriefingRetentionService.OperationView view) {
            return new OperationResponse(view.briefingId(), view.contractingUnitId(),
                    view.chargeId(), view.status(), view.retentionBasis(), view.deliveryDate(),
                    view.supportEndsOn(), view.deliveryRegisteredBy(),
                    view.deliveryRegisteredAt(), view.cancellationStatus(),
                    view.cancellationReason(), view.cancellationRequestedBy(),
                    view.cancellationRequestedAt(), view.cancellationDecisionReason(),
                    view.cancellationDecidedBy(), view.cancellationDecidedAt(),
                    view.holdActive(), view.holdReason(), view.holdPlacedBy(), view.holdPlacedAt(),
                    view.holdReleasedBy(), view.holdReleasedAt(), view.eligibleNow(),
                    view.retryable(), view.blockingReasons(), view.disposedBy(), view.disposedAt(),
                    view.lastFailure(), view.purgedAttachments(), view.purgedFiles(),
                    view.updatedAt());
        }
    }
}
