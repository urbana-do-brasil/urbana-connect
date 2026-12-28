package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorConversationReleaseService;
import br.com.urbana.connect.application.operator.identity.OperatorAccountException;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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

import java.net.URI;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/operator/accounts")
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorAccountsController {
    private final OperatorIdentity identity;
    private final OperatorConversationReleaseService releases;
    private final String trustedOrigin;

    public OperatorAccountsController(OperatorIdentity identity,
                                      OperatorConversationReleaseService releases,
                                      @Value("${operator.identity.origin}") String trustedOrigin) {
        URI origin = URI.create(trustedOrigin);
        if (!"https".equals(origin.getScheme()) || origin.getHost() == null
                || origin.getUserInfo() != null || !origin.getPath().isEmpty()
                || origin.getQuery() != null || origin.getFragment() != null) {
            throw new IllegalArgumentException("operator.identity.origin must be the exact HTTPS browser origin");
        }
        this.identity = identity;
        this.releases = releases;
        this.trustedOrigin = trustedOrigin;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> create(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                             @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token,
                             @RequestBody JsonNode request) {
        requireOrigin(origin);
        OperatorIdentity.Principal actor = requireCeo(token, "account_create");
        if (!OperatorRequests.hasOnlyFields(request, "name", "email", "role")) {
            throw new OperatorAccountException(OperatorAccountException.Code.INVALID_INPUT);
        }
        if (request.has("role") && !request.get("role").isTextual()) {
            throw new OperatorAccountException(OperatorAccountException.Code.INVALID_INPUT);
        }
        String role = OperatorRequests.text(request, "role");
        if (role != null && !"ATTENDANT".equals(role)) {
            return OperatorHttpErrors.error(HttpStatus.BAD_REQUEST, "invalid_role");
        }
        OperatorIdentity.IssuedAccess issued = identity.createAttendant(actor.id(),
                OperatorRequests.text(request, "name"), OperatorRequests.text(request, "email"));
        return ResponseEntity.status(HttpStatus.CREATED).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(AccountResponse.issued(issued));
    }

    @GetMapping
    ResponseEntity<?> list(@CookieValue(value = OperatorSessionController.COOKIE, required = false) String token) {
        requireCeo(token, "account_list");
        List<AccountResponse> accounts = identity.listAccounts().stream().map(AccountResponse::of).toList();
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(accounts);
    }

    @GetMapping("/{id}")
    ResponseEntity<?> account(@PathVariable String id,
                              @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token) {
        requireCeo(token, "account_get");
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(AccountResponse.of(identity.account(id)));
    }

    @PostMapping("/{id}/access-reset")
    ResponseEntity<?> resetAccess(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                                  @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token,
                                  @PathVariable String id) {
        requireOrigin(origin);
        OperatorIdentity.Principal actor = requireCeo(token, "access_reset");
        OperatorIdentity.IssuedAccess issued = identity.resetAccess(actor.id(), id);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(AccountResponse.issued(issued));
    }

    @PostMapping("/{id}/deactivate")
    ResponseEntity<?> deactivate(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                                 @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token,
                                 @PathVariable String id) {
        requireOrigin(origin);
        OperatorIdentity.Principal actor = requireCeo(token, "account_deactivate");
        return identity.withAccountLifecycle(id, accountId -> deactivateLocked(actor, accountId));
    }

    private ResponseEntity<?> deactivateLocked(OperatorIdentity.Principal actor, String accountId) {
        OperatorIdentity.AccountView account;
        try {
            account = identity.deactivate(actor.id(), accountId);
        } catch (OperatorAccountException failure) {
            if (failure.code() == OperatorAccountException.Code.ACCOUNT_ALREADY_INACTIVE) {
                try {
                    releases.recoverPendingRelease(actor.id(), accountId);
                } catch (RuntimeException releaseFailure) {
                    return OperatorHttpErrors.error(HttpStatus.INTERNAL_SERVER_ERROR, "release_failed");
                }
            }
            throw failure;
        }
        try {
            releases.releaseAllForDeactivatedAccount(actor.id(), account.id());
        } catch (RuntimeException releaseFailure) {
            return OperatorHttpErrors.error(HttpStatus.INTERNAL_SERVER_ERROR, "release_failed");
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(AccountResponse.of(account));
    }

    @PostMapping("/{id}/reactivate")
    ResponseEntity<?> reactivate(@RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                                 @CookieValue(value = OperatorSessionController.COOKIE, required = false) String token,
                                 @PathVariable String id) {
        requireOrigin(origin);
        OperatorIdentity.Principal actor = requireCeo(token, "account_reactivate");
        return identity.withAccountLifecycle(id, accountId -> reactivateLocked(actor, identity.account(accountId)));
    }

    private ResponseEntity<?> reactivateLocked(OperatorIdentity.Principal actor, OperatorIdentity.AccountView current) {
        if ("ATTENDANT".equals(current.role()) && !current.active()) {
            try {
                releases.recoverPendingRelease(actor.id(), current.id());
            } catch (RuntimeException releaseFailure) {
                return OperatorHttpErrors.error(HttpStatus.INTERNAL_SERVER_ERROR, "release_failed");
            }
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(AccountResponse.of(identity.reactivate(actor.id(), current.id())));
    }

    private void requireOrigin(String origin) {
        if (!trustedOrigin.equals(origin)) {
            throw new OperatorAccountException(OperatorAccountException.Code.ORIGIN_NOT_ALLOWED);
        }
    }

    private OperatorIdentity.Principal requireCeo(String token, String action) {
        OperatorIdentity.Principal principal = identity.current(token)
                .orElseThrow(() -> new OperatorAccountException(OperatorAccountException.Code.UNAUTHORIZED));
        if (!"CEO".equals(principal.role())) {
            identity.auditDenied(action, principal.id());
            throw new OperatorAccountException(OperatorAccountException.Code.FORBIDDEN);
        }
        return principal;
    }

    @ExceptionHandler(OperatorAccountException.class)
    ResponseEntity<Map<String, String>> failure(OperatorAccountException failure) {
        return OperatorHttpErrors.rejected(failure);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> malformed() {
        return OperatorHttpErrors.error(HttpStatus.BAD_REQUEST, "invalid_request");
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AccountResponse(String id, String name, String email, String role, boolean active,
                                  String accessCode) {
        static AccountResponse of(OperatorIdentity.AccountView view) {
            return new AccountResponse(view.id(), view.name(), view.email(), view.role(), view.active(), null);
        }

        static AccountResponse issued(OperatorIdentity.IssuedAccess issued) {
            OperatorIdentity.AccountView view = issued.account();
            return new AccountResponse(view.id(), view.name(), view.email(), view.role(), view.active(),
                    issued.accessCode());
        }
    }
}
