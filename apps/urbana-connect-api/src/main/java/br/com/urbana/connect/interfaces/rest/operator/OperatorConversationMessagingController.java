package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorConversationMessagingService;
import br.com.urbana.connect.application.operator.OperatorConversationMessagingService.ReconciliationOutcome;
import br.com.urbana.connect.application.operator.OperatorConversationMessagingService.SendReceipt;
import br.com.urbana.connect.application.operator.OperatorMessagingException;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Session-authenticated operator message sending. Authorship is always
 * derived from the Connect session cookie; Origin is mandatory and the legacy
 * shared bearer token is never accepted while individual identity is enabled.
 */
@RestController
@RequestMapping("/api/operator/conversations")
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorConversationMessagingController {
    private static final Pattern CONTACT_ID = Pattern.compile("[A-Za-z0-9:._-]{1,160}");
    private static final Set<String> ALLOWED_ROLES = Set.of("CEO", "ATTENDANT");
    private final OperatorIdentity identity;
    private final OperatorConversationMessagingService messaging;
    private final String trustedOrigin;

    public OperatorConversationMessagingController(OperatorIdentity identity,
                                                   OperatorConversationMessagingService messaging,
                                                   @Value("${operator.identity.origin}") String trustedOrigin) {
        this.identity = identity;
        this.messaging = messaging;
        this.trustedOrigin = trustedOrigin;
    }

    @PostMapping("/{contactId}/messages")
    ResponseEntity<?> send(
            @PathVariable String contactId,
            @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token,
            @RequestBody(required = false) JsonNode request) {
        if (!trustedOrigin.equals(origin)) {
            return error(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        Optional<OperatorIdentity.Principal> principal = identity.current(token);
        if (principal.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "session_required");
        }
        OperatorIdentity.Principal actor = principal.orElseThrow();
        if (!ALLOWED_ROLES.contains(actor.role())) {
            return error(HttpStatus.FORBIDDEN, "role_not_allowed");
        }
        if (!validContactId(contactId)) {
            return error(HttpStatus.BAD_REQUEST, "invalid_contact");
        }
        String key = OperatorConversationMessagingService.normalizeIdempotencyKey(idempotencyKey);
        if (key == null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_idempotency_key");
        }
        if (request == null || !request.isObject() || !request.has("text")
                || !request.get("text").isTextual()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        String text = request.get("text").asText();
        if (!OperatorConversationMessagingService.isValidUsefulText(text)) {
            return error(HttpStatus.BAD_REQUEST, "invalid_text");
        }
        try {
            SendReceipt receipt = messaging.send(contactId, key, text, actor);
            return ok(receipt);
        } catch (OperatorMessagingException failure) {
            return mapped(failure);
        }
    }

    @PostMapping("/{contactId}/messages/reconcile")
    ResponseEntity<?> reconcile(
            @PathVariable String contactId,
            @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
            @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token,
            @RequestBody(required = false) JsonNode request) {
        if (!trustedOrigin.equals(origin)) {
            return error(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        Optional<OperatorIdentity.Principal> principal = identity.current(token);
        if (principal.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "session_required");
        }
        OperatorIdentity.Principal actor = principal.orElseThrow();
        if (!ALLOWED_ROLES.contains(actor.role())) {
            return error(HttpStatus.FORBIDDEN, "role_not_allowed");
        }
        if (!validContactId(contactId)) {
            return error(HttpStatus.BAD_REQUEST, "invalid_contact");
        }
        if (request == null || !request.isObject()
                || !request.has("idempotencyKey") || !request.get("idempotencyKey").isTextual()
                || !request.has("outcome") || !request.get("outcome").isTextual()) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        String key = OperatorConversationMessagingService.normalizeIdempotencyKey(
                request.get("idempotencyKey").asText());
        if (key == null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_idempotency_key");
        }
        ReconciliationOutcome outcome;
        try {
            outcome = ReconciliationOutcome.valueOf(request.get("outcome").asText());
        } catch (IllegalArgumentException invalid) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        try {
            SendReceipt receipt = messaging.reconcile(contactId, key, outcome, actor);
            return ok(receipt);
        } catch (OperatorMessagingException failure) {
            return mapped(failure);
        }
    }

    private ResponseEntity<?> mapped(OperatorMessagingException failure) {
        HttpStatus status = switch (failure.code()) {
            case NOT_FOUND, MESSAGE_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case SEND_FAILED, SEND_PENDING -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.CONFLICT;
        };
        if (failure.pending() != null) {
            return response(status).body(new PendingError(
                    failure.code().name(), failure.getMessage(), failure.pending()));
        }
        return response(status).body(new OperatorError(failure.code().name(), failure.getMessage()));
    }

    private static boolean validContactId(String contactId) {
        return contactId != null && CONTACT_ID.matcher(contactId).matches();
    }

    private static ResponseEntity<?> ok(Object body) {
        return response(HttpStatus.OK).body(body);
    }

    private static ResponseEntity<?> error(HttpStatus status, String error) {
        return response(status).body(Map.of("error", error));
    }

    private static ResponseEntity.BodyBuilder response(HttpStatus status) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> malformed() {
        return error(HttpStatus.BAD_REQUEST, "invalid_request");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid() {
        return error(HttpStatus.BAD_REQUEST, "invalid_request");
    }

    public record OperatorError(String code, String message) { }

    public record PendingError(String code, String message,
                               OperatorMessagingException.PendingMessage pending) { }
}
