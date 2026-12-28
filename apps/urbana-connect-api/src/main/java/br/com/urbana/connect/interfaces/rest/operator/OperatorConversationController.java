package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorConversationOwnershipService;
import br.com.urbana.connect.application.operator.OperatorConversationQueryService;
import br.com.urbana.connect.application.operator.OperatorConversationReleaseService;
import br.com.urbana.connect.application.operator.OperatorConversationReturnException;
import br.com.urbana.connect.application.operator.OperatorConversationReturnService;
import br.com.urbana.connect.application.operator.OperatorPanelException;
import br.com.urbana.connect.application.operator.identity.OperatorAccountException;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Session-authenticated read routes for the operator panel. The shared legacy
 * panel token is never accepted here; the actor is derived from the Connect
 * session cookie and the role must be CEO or ATTENDANT.
 */
@RestController
@RequestMapping("/api/operator/conversations")
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorConversationController {
    private static final Pattern CONTACT_ID = Pattern.compile("[A-Za-z0-9:._-]{1,160}");
    private static final Set<String> ALLOWED_ROLES = Set.of("CEO", "ATTENDANT");
    private static final int MAX_IDEMPOTENCY_LENGTH = 128;
    private final OperatorIdentity identity;
    private final OperatorConversationQueryService queries;
    private final OperatorConversationOwnershipService ownership;
    private final OperatorConversationReturnService returns;
    private final OperatorConversationReleaseService releases;
    private final String trustedOrigin;

    public OperatorConversationController(OperatorIdentity identity,
                                          OperatorConversationQueryService queries,
                                          OperatorConversationOwnershipService ownership,
                                          OperatorConversationReturnService returns,
                                          OperatorConversationReleaseService releases,
                                          @Value("${operator.identity.origin}") String trustedOrigin) {
        this.identity = identity;
        this.queries = queries;
        this.ownership = ownership;
        this.returns = returns;
        this.releases = releases;
        this.trustedOrigin = trustedOrigin;
    }

    @GetMapping
    ResponseEntity<?> queue(
            @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token) {
        return withSession(token, principal -> ok(queries.queue(principal)));
    }

    @GetMapping("/{contactId}")
    ResponseEntity<?> history(
            @PathVariable String contactId,
            @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token) {
        return withSession(token, principal -> {
            if (!validContactId(contactId)) {
                return error(HttpStatus.BAD_REQUEST, "invalid_contact");
            }
            try {
                return ok(queries.history(contactId, principal));
            } catch (OperatorPanelException failure) {
                return mapped(failure);
            }
        });
    }

    @PostMapping("/{contactId}/assume")
    ResponseEntity<?> assume(
            @PathVariable String contactId,
            @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
            @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token) {
        if (!trustedOrigin.equals(origin)) {
            return error(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        return withSession(token, principal -> {
            if (!validContactId(contactId)) {
                return error(HttpStatus.BAD_REQUEST, "invalid_contact");
            }
            try {
                return identity.withAccountLifecycle(principal.id(), accountId ->
                        withSession(token, current -> ok(ownership.assume(contactId, current))));
            } catch (OperatorAccountException failure) {
                return OperatorHttpErrors.rejected(failure);
            } catch (OperatorPanelException failure) {
                return mapped(failure);
            }
        });
    }

    @PostMapping("/{contactId}/release")
    ResponseEntity<?> release(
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
        OperatorIdentity.Principal actor = principal.get();
        if (!"CEO".equals(actor.role())) {
            identity.auditDenied("release_conversation", actor.id());
            return error(HttpStatus.FORBIDDEN, "forbidden");
        }
        if (!validContactId(contactId)) {
            return error(HttpStatus.BAD_REQUEST, "invalid_contact");
        }
        if (!OperatorRequests.hasOnlyFields(request, "reason")) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        String reason = OperatorRequests.text(request, "reason");
        if (reason == null || reason.strip().isEmpty()
                || reason.strip().length() > OperatorConversationReleaseService.MAX_REASON_LENGTH) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        try {
            return ok(releases.releaseConversation(contactId, actor.id(), reason));
        } catch (OperatorPanelException failure) {
            return mapped(failure);
        }
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> malformed() {
        return error(HttpStatus.BAD_REQUEST, "invalid_request");
    }

    private ResponseEntity<?> withSession(String token,
                                          Function<OperatorIdentity.Principal, ResponseEntity<?>> action) {
        Optional<OperatorIdentity.Principal> principal = identity.current(token);
        if (principal.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "session_required");
        }
        if (!ALLOWED_ROLES.contains(principal.get().role())) {
            return error(HttpStatus.FORBIDDEN, "role_not_allowed");
        }
        return action.apply(principal.get());
    }

    @PostMapping("/{contactId}/ownership/urba")
    ResponseEntity<?> returnToUrba(
            @PathVariable String contactId,
            @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
            @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) JsonNode request) {
        if (!trustedOrigin.equals(origin)) {
            return error(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        return withSession(token, principal -> {
            if (!validContactId(contactId)) {
                return error(HttpStatus.BAD_REQUEST, "invalid_contact");
            }
            if (idempotencyKey == null || idempotencyKey.isBlank()
                    || idempotencyKey.trim().length() > MAX_IDEMPOTENCY_LENGTH) {
                return error(HttpStatus.BAD_REQUEST, "invalid_idempotency_key");
            }
            if (!OperatorRequests.hasOnlyFields(request, "expectedVersion")
                    || !request.has("expectedVersion")) {
                return error(HttpStatus.BAD_REQUEST, "invalid_request");
            }
            JsonNode expected = request.get("expectedVersion");
            if (!expected.isIntegralNumber() || !expected.canConvertToLong()
                    || expected.asLong() < 0) {
                return error(HttpStatus.BAD_REQUEST, "invalid_request");
            }
            try {
                return ok(returns.returnToUrba(contactId, idempotencyKey.trim(),
                        expected.asLong(), principal));
            } catch (OperatorConversationReturnException failure) {
                return mappedReturn(failure);
            }
        });
    }

    private ResponseEntity<?> mapped(OperatorPanelException failure) {
        HttpStatus status = switch (failure.code()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case NOT_HUMAN -> HttpStatus.CONFLICT;
            default -> HttpStatus.CONFLICT;
        };
        return response(status).body(new OperatorError(failure.code().name(), failure.getMessage()));
    }

    private ResponseEntity<?> mappedReturn(OperatorConversationReturnException failure) {
        HttpStatus status = switch (failure.code()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case RESULT_UNCERTAIN -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.CONFLICT;
        };
        if (failure.code() == OperatorConversationReturnException.Code.VERSION_CONFLICT) {
            return response(status).body(new VersionConflictError(
                    failure.code().name(), failure.getMessage(), failure.currentVersion(),
                    failure.conversation()));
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

    public record OperatorError(String code, String message) { }

    public record VersionConflictError(String code, String message, Long currentVersion,
                                       br.com.urbana.connect.domain.reception.model.ReceptionConversation conversation) { }
}
