package br.com.urbana.connect.interfaces.rest.briefing;

import br.com.urbana.connect.application.briefing.BriefingArchitectAuthenticator;
import br.com.urbana.connect.application.briefing.BriefingDraftService;
import br.com.urbana.connect.application.briefing.BriefingException;
import br.com.urbana.connect.application.briefing.BriefingRetentionService;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition;
import br.com.urbana.connect.domain.briefing.model.BriefingFormRequirements;
import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Separate architect identity surface. It never accepts the customer browser
 * cookie and never reuses the operator panel token; only a principal assigned
 * to the briefing can retrieve its content, list the review queue or record a
 * human decision.
 */
@RestController
@RequestMapping("/api/briefing/architect")
@ConditionalOnProperty(name = "urbana.payments.asaas.enabled", havingValue = "true")
public class BriefingArchitectController {
    private final BriefingArchitectAuthenticator authenticator;
    private final BriefingDraftService service;
    private final BriefingRetentionService retentionService;

    public BriefingArchitectController(BriefingArchitectAuthenticator authenticator,
                                       BriefingDraftService service,
                                       BriefingRetentionService retentionService) {
        this.authenticator = authenticator;
        this.service = service;
        this.retentionService = retentionService;
    }

    @GetMapping("/queue")
    public ResponseEntity<QueueResponse> queue(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        BriefingArchitectPrincipal principal = authenticate(authorization);
        BriefingDraftService.QueueSnapshot snapshot = service.architectQueue(principal);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(new QueueResponse(snapshot.items().stream().map(QueueItem::from).toList(),
                        snapshot.waitingCount()));
    }

    @GetMapping("/{briefingId}")
    public ResponseEntity<StateResponse> view(
            @PathVariable String briefingId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        BriefingArchitectPrincipal principal = authenticate(authorization);
        BriefingDraftService.StateView state = service.architectView(principal, briefingId);
        return ok(StateResponse.from(briefingId, state, false,
                retentionService.findForBriefing(briefingId).orElse(null)));
    }

    @PostMapping("/{briefingId}/delivery")
    public ResponseEntity<DeliveryResponse> delivery(
            @PathVariable String briefingId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) DeliveryRequest request) {
        BriefingArchitectPrincipal principal = authenticate(authorization);
        if (request == null) {
            throw BriefingException.retentionInvalid("delivery body is required");
        }
        BriefingRetentionService.DeliveryResult result = retentionService.recordDelivery(principal,
                briefingId, request.deliveryDate());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(DeliveryResponse.from(result));
    }

    @PostMapping("/{briefingId}/review")
    public ResponseEntity<StateResponse> review(
            @PathVariable String briefingId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) ReviewRequest request) {
        BriefingArchitectPrincipal principal = authenticate(authorization);
        if (request == null) {
            throw BriefingException.invalidReview("review body is required");
        }
        BriefingDraftService.ReviewResult result = service.review(principal, briefingId,
                request.decision(), request.missingItems(), request.correctionFields(),
                request.correctionQuestionIds());
        return ok(StateResponse.from(briefingId, result.state(), result.duplicate(),
                retentionService.findForBriefing(briefingId).orElse(null)));
    }

    @GetMapping("/{briefingId}/files/{fileId}")
    public ResponseEntity<byte[]> file(
            @PathVariable String briefingId,
            @PathVariable String fileId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        BriefingArchitectPrincipal principal = authenticate(authorization);
        BriefingDraftService.StoredFile file = service.architectFile(principal, briefingId, fileId);
        return BriefingFileResponses.privateFile(file);
    }

    private BriefingArchitectPrincipal authenticate(String authorization) {
        return authenticator.authenticate(authorization).orElseThrow(BriefingException::principalRequired);
    }

    private static ResponseEntity<StateResponse> ok(StateResponse response) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(response);
    }

    public record QueueResponse(List<QueueItem> items, int waitingCount) {
        public QueueResponse {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record QueueItem(String briefingId, String status, String serviceType, String serviceName,
                            String environmentName, Instant submittedAt, long revision, long photoCount) {
        static QueueItem from(BriefingDraftService.QueueItem item) {
            return new QueueItem(item.briefingId(), item.status(), item.serviceType(), item.serviceName(),
                    item.environmentName(), item.submittedAt(), item.revision(), item.photoCount());
        }
    }

    public record ReviewRequest(String decision, List<String> missingItems,
                                List<String> correctionFields, List<String> correctionQuestionIds) {
    }

    public record DeliveryRequest(String deliveryDate) {
    }

    public record DeliveryResponse(String briefingId, String deliveryDate, String supportEndsOn,
                                   String retentionStatus, boolean duplicate) {
        static DeliveryResponse from(BriefingRetentionService.DeliveryResult result) {
            BriefingRetention retention = result.retention();
            return new DeliveryResponse(retention.briefingId(),
                    retention.deliveryDate() == null ? null : retention.deliveryDate().toString(),
                    retention.supportEndsOn() == null ? null : retention.supportEndsOn().toString(),
                    retention.status(), result.duplicate());
        }
    }

    public record StateResponse(String briefingId, String serviceType, String serviceName,
                                String formVersion, String status,
                                Instant submittedAt, Instant reviewedAt, String reviewedBy,
                                List<String> missingItems, List<String> correctionFields,
                                List<String> correctionQuestionIds, long revision,
                                boolean readyForScheduling, boolean duplicate, DraftResponse draft,
                                Map<String, List<String>> answers, BriefingFormDefinition form,
                                BriefingDraftService.PublicationView photoPublication,
                                List<AttachmentResponse> attachments, RequirementsResponse requirements,
                                String deliveryDate, String supportEndsOn, String retentionStatus) {
        static StateResponse from(String briefingId, BriefingDraftService.StateView view,
                                  boolean duplicate, BriefingRetention retention) {
            BriefingDraft draft = view.draft();
            return new StateResponse(briefingId, draft.serviceType(), view.serviceName(),
                    draft.formVersion(), draft.status(), draft.submittedAt(), draft.reviewedAt(),
                    draft.reviewedBy(), draft.missingItems(), draft.correctionFields(),
                    draft.correctionQuestionIds(), draft.revision(), draft.isReadyForScheduling(),
                    duplicate,
                    new DraftResponse(draft.environmentName(), draft.widthMeters(), draft.lengthMeters(),
                            draft.ceilingMeters(), draft.notes(), draft.updatedAt()),
                    draft.answers(), view.form(),
                    view.publication(),
                    view.attachments().stream().map(attachment -> AttachmentResponse.from(briefingId, attachment))
                            .toList(),
                    RequirementsResponse.from(view.requirements()),
                    retention == null || retention.deliveryDate() == null ? null
                            : retention.deliveryDate().toString(),
                    retention == null || retention.supportEndsOn() == null ? null
                            : retention.supportEndsOn().toString(),
                    retention == null ? null : retention.status());
        }
    }

    public record DraftResponse(String environmentName, BigDecimal widthMeters, BigDecimal lengthMeters,
                                BigDecimal ceilingMeters, String notes, Instant updatedAt) {
    }

    public record AttachmentResponse(String id, BriefingAttachmentKind kind, String contentType, long size,
                                     String questionId, String url) {
        static AttachmentResponse from(String briefingId, BriefingAttachment attachment) {
            return new AttachmentResponse(attachment.id(), attachment.kind(), attachment.contentType(),
                    attachment.sizeBytes(), attachment.questionId(),
                    "/api/briefing/architect/" + briefingId + "/files/" + attachment.id());
        }
    }

    public record RequirementsResponse(int minPhotos, int maxPhotos, int maxVideos, boolean videoRequired,
                                       boolean measurementsRequired) {
        static RequirementsResponse from(BriefingFormRequirements requirements) {
            return new RequirementsResponse(requirements.minPhotos(), requirements.maxPhotos(),
                    requirements.maxVideos(), requirements.videoRequired(),
                    requirements.measurementsRequired());
        }
    }
}
