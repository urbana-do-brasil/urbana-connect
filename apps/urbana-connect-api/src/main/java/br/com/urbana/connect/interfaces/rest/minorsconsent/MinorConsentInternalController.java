package br.com.urbana.connect.interfaces.rest.minorsconsent;

import br.com.urbana.connect.application.minorsconsent.MinorConsentProperties;
import br.com.urbana.connect.application.minorsconsent.MinorConsentService;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

/**
 * Internal boundary used by the conversation/order layer to issue the private
 * link. It is protected by its own bearer token, never by the payment or
 * architect credential, and is default-deny when no token is configured.
 */
@RestController
@RequestMapping("/internal/minors-consent")
@Profile("!test")
public class MinorConsentInternalController {
    private final MinorConsentService service;
    private final String expectedToken;

    public MinorConsentInternalController(MinorConsentService service,
                                          MinorConsentProperties properties) {
        this.service = service;
        this.expectedToken = properties.getInternalToken() == null
                ? "" : properties.getInternalToken().trim();
    }

    @PostMapping(value = "/requests", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> open(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) OpenRequest request) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .cacheControl(CacheControl.noStore())
                    .build();
        }
        if (request == null || request.contactId() == null || request.contactId().isBlank()
                || request.conversationId() == null || request.conversationId().isBlank()
                || request.orderRevision() == null || request.orderRevision() < 0) {
            return json(HttpStatus.BAD_REQUEST, new ErrorResponse("INVALID",
                    "contato, conversa e revisão do pedido são obrigatórios"));
        }
        try {
            MinorConsentService.OpenResult result = service.open(request.contactId(),
                    request.conversationId(), request.orderRevision());
            return json(HttpStatus.CREATED, OpenResponse.from(result));
        } catch (MinorConsentException failure) {
            HttpStatus status = switch (failure.code()) {
                case INVALID -> HttpStatus.BAD_REQUEST;
                case NOT_FOUND -> HttpStatus.NOT_FOUND;
                case UNAVAILABLE, PURGED -> HttpStatus.GONE;
                case ALREADY_ACCEPTED, REQUIRED, STALE_REVISION, TERMS_STALE, CONFLICT ->
                        HttpStatus.CONFLICT;
            };
            return json(status, new ErrorResponse(failure.code().name(), failure.getMessage()));
        }
    }

    private boolean authorized(String authorization) {
        if (expectedToken.isBlank() || authorization == null
                || !authorization.startsWith("Bearer ")) {
            return false;
        }
        String presented = authorization.substring("Bearer ".length()).trim();
        return !presented.isBlank() && MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    private static ResponseEntity<?> json(HttpStatus status, Object body) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Referrer-Policy", "no-referrer")
                .body(body);
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record OpenRequest(String contactId, String conversationId, Long orderRevision) {
    }

    public record OpenResponse(String requestId, String token, String pagePath, String pageUrl,
                               String contractingUnitId, long orderRevision, long requestRevision,
                               String termsVersion, String termsHash, Instant expiresAt,
                               String verificationCode) {
        static OpenResponse from(MinorConsentService.OpenResult result) {
            var request = result.request();
            return new OpenResponse(request.id(), result.token(), result.pagePath(), result.pageUrl(),
                    request.contractingUnitId(), request.orderRevision(), request.requestRevision(),
                    request.terms().version(), request.terms().hash(), request.expiresAt(),
                    result.verificationCode());
        }
    }

    public record ErrorResponse(String code, String message) {
    }
}
