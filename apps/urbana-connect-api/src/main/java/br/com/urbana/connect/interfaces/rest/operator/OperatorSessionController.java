package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.identity.OperatorAccountException;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

@RestController
@RequestMapping("/api/operator/session")
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorSessionController {
    static final String COOKIE = "__Host-urbana-operator";
    private final OperatorIdentity identity;
    private final String trustedOrigin;

    public OperatorSessionController(OperatorIdentity identity,
                                     @Value("${operator.identity.origin}") String trustedOrigin) {
        URI origin = URI.create(trustedOrigin);
        if (!"https".equals(origin.getScheme()) || origin.getHost() == null
                || origin.getUserInfo() != null || !origin.getPath().isEmpty()
                || origin.getQuery() != null || origin.getFragment() != null) {
            throw new IllegalArgumentException("operator.identity.origin must be the exact HTTPS browser origin");
        }
        this.identity = identity;
        this.trustedOrigin = trustedOrigin;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> login(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                            @RequestBody Credentials credentials) {
        if (!trustedOrigin.equals(origin)) {
            return rejected(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        OperatorIdentity.Login login = identity.login(credentials.email(), credentials.password());
        return switch (login.result()) {
            case RATE_LIMITED -> response(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, "900")
                    .body(Map.of("error", "try_again_later"));
            case UNAUTHORIZED -> rejected(HttpStatus.UNAUTHORIZED, "invalid_credentials");
            case OK -> response(HttpStatus.OK).header(HttpHeaders.SET_COOKIE, cookie(login.token(), false))
                    .body(login.principal());
        };
    }

    @PostMapping(value = "/first-access", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> firstAccess(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                                  @RequestBody JsonNode request) {
        if (!trustedOrigin.equals(origin)) {
            return rejected(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        if (!OperatorRequests.hasOnlyFields(request, "email", "code", "password")) {
            return rejected(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        try {
            OperatorIdentity.FirstAccessOutcome outcome = identity.firstAccess(
                    OperatorRequests.text(request, "email"), OperatorRequests.text(request, "code"),
                    OperatorRequests.text(request, "password"));
            return switch (outcome) {
                case COMPLETED -> response(HttpStatus.NO_CONTENT).build();
                case INVALID_CODE -> rejected(HttpStatus.UNAUTHORIZED, "invalid_access_code");
                case RATE_LIMITED -> response(HttpStatus.TOO_MANY_REQUESTS)
                        .header(HttpHeaders.RETRY_AFTER, "900")
                        .body(Map.of("error", "try_again_later"));
            };
        } catch (OperatorAccountException failure) {
            return OperatorHttpErrors.rejected(failure);
        }
    }

    @PostMapping(value = "/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> changePassword(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                                     @CookieValue(value = COOKIE, required = false) String token,
                                     @RequestBody JsonNode request) {
        if (!trustedOrigin.equals(origin)) {
            return rejected(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        try {
            OperatorIdentity.Principal principal = identity.current(token)
                    .orElseThrow(() -> new OperatorAccountException(OperatorAccountException.Code.UNAUTHORIZED));
            if (!OperatorRequests.hasOnlyFields(request, "currentPassword", "newPassword")) {
                throw new OperatorAccountException(OperatorAccountException.Code.INVALID_INPUT);
            }
            identity.changePassword(principal, OperatorRequests.text(request, "currentPassword"),
                    OperatorRequests.text(request, "newPassword"));
            return response(HttpStatus.NO_CONTENT).header(HttpHeaders.SET_COOKIE, cookie("", true)).build();
        } catch (OperatorAccountException failure) {
            return OperatorHttpErrors.rejected(failure);
        }
    }

    @GetMapping
    ResponseEntity<?> current(@CookieValue(value = COOKIE, required = false) String token) {
        return identity.current(token)
                .<ResponseEntity<?>>map(principal -> response(HttpStatus.OK).body(principal))
                .orElseGet(() -> rejected(HttpStatus.UNAUTHORIZED, "session_required"));
    }

    @PostMapping("/activity")
    ResponseEntity<?> activity(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                               @CookieValue(value = COOKIE, required = false) String token) {
        if (!trustedOrigin.equals(origin)) {
            return rejected(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        return identity.activity(token) ? response(HttpStatus.NO_CONTENT).build()
                : rejected(HttpStatus.UNAUTHORIZED, "session_required");
    }

    @DeleteMapping
    ResponseEntity<?> logout(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                             @CookieValue(value = COOKIE, required = false) String token) {
        if (!trustedOrigin.equals(origin)) {
            return rejected(HttpStatus.FORBIDDEN, "origin_not_allowed");
        }
        identity.logout(token);
        return response(HttpStatus.NO_CONTENT).header(HttpHeaders.SET_COOKIE, cookie("", true)).build();
    }

    private ResponseEntity<?> rejected(HttpStatus status, String error) {
        return response(status).body(Map.of("error", error));
    }

    private ResponseEntity.BodyBuilder response(HttpStatus status) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    private String cookie(String token, boolean remove) {
        ResponseCookie.ResponseCookieBuilder builder = ResponseCookie.from(COOKIE, token).path("/")
                .secure(true).httpOnly(true).sameSite("Strict");
        return (remove ? builder.maxAge(Duration.ZERO) : builder).build().toString();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> malformed() {
        return OperatorHttpErrors.error(HttpStatus.BAD_REQUEST, "invalid_request");
    }

    record Credentials(String email, String password) {}
}
