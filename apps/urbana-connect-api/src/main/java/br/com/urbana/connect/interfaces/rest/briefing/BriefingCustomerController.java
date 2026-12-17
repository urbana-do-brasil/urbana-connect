package br.com.urbana.connect.interfaces.rest.briefing;

import br.com.urbana.connect.application.briefing.BriefingAccessService;
import br.com.urbana.connect.application.briefing.BriefingDraftService;
import br.com.urbana.connect.application.briefing.BriefingProperties;
import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition;
import br.com.urbana.connect.domain.briefing.model.BriefingFormRequirements;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Customer boundary for the locator page. Every content and file operation
 * requires the browser-bound WhatsApp session; the token alone is never enough.
 */
@RestController
@ConditionalOnCustomerBriefingEnabled
public class BriefingCustomerController {
    private final BriefingAccessService access;
    private final BriefingDraftService service;
    private final BriefingProperties properties;

    public BriefingCustomerController(BriefingAccessService access, BriefingDraftService service,
                                      BriefingProperties properties) {
        this.access = access;
        this.service = service;
        this.properties = properties;
    }

    @PostMapping("/briefing/{token}/api/verification")
    public ResponseEntity<VerificationResponse> verification(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String presentedCookie) {
        String browser = BriefingCookies.valid(presentedCookie)
                ? presentedCookie : access.newBrowserToken();
        BriefingAccessService.VerificationTicket ticket = access.issueChallenge(token, browser);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Referrer-Policy", "no-referrer");
        if (!browser.equals(presentedCookie)) {
            response.header(HttpHeaders.SET_COOKIE, BriefingCookies.cookie(browser, properties).toString());
        }
        return response.body(new VerificationResponse(ticket.code(), ticket.maskedPhone(), ticket.expiresAt(),
                ticket.simulator()));
    }

    @GetMapping("/briefing/{token}/api/session")
    public ResponseEntity<StateResponse> session(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String browser) {
        BriefingPageService.BriefingAccess subject = access.requireSession(token, browser);
        return ok(StateResponse.from(token, service.state(subject)));
    }

    @GetMapping("/briefing/{token}/api/form")
    public ResponseEntity<BriefingFormDefinition> form(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String browser) {
        BriefingPageService.BriefingAccess subject = access.requireSession(token, browser);
        return ok(service.form(subject));
    }

    @PutMapping("/briefing/{token}/api/draft")
    public ResponseEntity<StateResponse> save(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String browser,
            @RequestBody(required = false) DraftRequest request) {
        BriefingPageService.BriefingAccess subject = access.requireSession(token, browser);
        if (request == null) {
            throw br.com.urbana.connect.application.briefing.BriefingException.invalid("draft body is required");
        }
        BriefingDraftService.StateView state = service.save(subject, new BriefingDraftService.DraftContent(
                request.environmentName(), request.widthMeters(), request.lengthMeters(),
                request.ceilingMeters(), request.notes(), request.answers()));
        return ok(StateResponse.from(token, state));
    }

    public record PublicationRequest(Boolean authorized, String termsVersion, List<String> photos, Long version) {}

    @PutMapping("/briefing/{token}/api/photo-publication")
    public ResponseEntity<BriefingDraftService.PublicationView> decidePublication(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String browser,
            @RequestBody PublicationRequest request) {
        return ok(service.decidePublication(access.requireSession(token, browser), request.authorized(),
                request.termsVersion(), request.photos(), request.version()));
    }

    @PostMapping("/briefing/{token}/api/submission")
    public ResponseEntity<StateResponse> submit(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String browser) {
        BriefingPageService.BriefingAccess subject = access.requireSession(token, browser);
        return ok(StateResponse.from(token, service.submit(subject)));
    }

    @PostMapping("/briefing/{token}/api/files")
    public ResponseEntity<AttachmentResponse> upload(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String browser,
            @RequestParam("kind") BriefingAttachmentKind kind,
            @RequestParam(value = "questionId", required = false) String questionId,
            @RequestParam("file") MultipartFile file) throws IOException {
        BriefingPageService.BriefingAccess subject = access.requireSession(token, browser);
        if (file == null) {
            throw br.com.urbana.connect.application.briefing.BriefingException.unsupportedFileType();
        }
        long limit = switch (kind) {
            case PHOTO -> properties.getMaxPhotoBytes();
            case VIDEO -> properties.getMaxVideoBytes();
            case DOCUMENT -> properties.getMaxDocumentBytes();
        };
        if (file.getSize() > limit) {
            throw br.com.urbana.connect.application.briefing.BriefingException.fileTooLarge();
        }
        BriefingAttachment attachment = service.upload(subject, kind, questionId, file.getBytes());
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(AttachmentResponse.from(token, attachment));
    }

    @PutMapping("/briefing/{token}/api/files/{fileId}")
    public ResponseEntity<AttachmentResponse> replace(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String browser,
            @PathVariable String fileId,
            @RequestParam("file") MultipartFile file) throws IOException {
        BriefingPageService.BriefingAccess subject = access.requireSession(token, browser);
        if (file == null) {
            throw br.com.urbana.connect.application.briefing.BriefingException.unsupportedFileType();
        }
        BriefingAttachment attachment = service.replace(subject, fileId, file.getBytes());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(AttachmentResponse.from(token, attachment));
    }

    @GetMapping("/briefing/{token}/api/files/{fileId}")
    public ResponseEntity<byte[]> file(
            @PathVariable String token,
            @CookieValue(value = BriefingCookies.NAME, required = false) String browser,
            @PathVariable String fileId) {
        BriefingPageService.BriefingAccess subject = access.requireSession(token, browser);
        BriefingDraftService.StoredFile file = service.customerFile(subject, fileId);
        return BriefingFileResponses.privateFile(file);
    }

    private static <T> ResponseEntity<T> ok(T response) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Referrer-Policy", "no-referrer")
                .body(response);
    }

    public record VerificationResponse(String code, String maskedPhone, Instant expiresAt, boolean simulator) {
    }

    public record DraftRequest(String environmentName, BigDecimal widthMeters, BigDecimal lengthMeters,
                               BigDecimal ceilingMeters, String notes,
                               Map<String, List<String>> answers) {
    }

    public record StateResponse(String briefingId, String serviceType, String serviceName,
                                String formVersion, String status, Instant submittedAt,
                                Instant reviewedAt, List<String> missingItems,
                                List<String> correctionFields, List<String> correctionQuestionIds,
                                long revision, boolean readyForScheduling,
                                DraftResponse draft, Map<String, List<String>> answers,
                                BriefingDraftService.PublicationView photoPublication,
                                List<AttachmentResponse> attachments,
                                RequirementsResponse requirements) {
        static StateResponse from(String token, BriefingDraftService.StateView view) {
            BriefingDraft draft = view.draft();
            return new StateResponse(draft.id(), draft.serviceType(), view.serviceName(),
                    draft.formVersion(), draft.status(), draft.submittedAt(), draft.reviewedAt(),
                    draft.missingItems(), draft.correctionFields(), draft.correctionQuestionIds(),
                    draft.revision(), draft.isReadyForScheduling(),
                    new DraftResponse(draft.environmentName(), draft.widthMeters(), draft.lengthMeters(),
                            draft.ceilingMeters(), draft.notes(), draft.updatedAt()),
                    draft.answers(),
                    view.publication(),
                    view.attachments().stream().map(attachment -> AttachmentResponse.from(token, attachment))
                            .toList(),
                    RequirementsResponse.from(view.requirements()));
        }
    }

    public record DraftResponse(String environmentName, BigDecimal widthMeters, BigDecimal lengthMeters,
                                BigDecimal ceilingMeters, String notes, Instant updatedAt) {
    }

    public record AttachmentResponse(String id, BriefingAttachmentKind kind, String contentType, long size,
                                     String questionId, String url) {
        static AttachmentResponse from(String token, BriefingAttachment attachment) {
            return new AttachmentResponse(attachment.id(), attachment.kind(), attachment.contentType(),
                    attachment.sizeBytes(), attachment.questionId(),
                    "/briefing/" + token + "/api/files/" + attachment.id());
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
