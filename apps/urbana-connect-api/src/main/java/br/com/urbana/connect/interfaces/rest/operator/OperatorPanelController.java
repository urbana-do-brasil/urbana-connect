package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorPanelException;
import br.com.urbana.connect.application.operator.OperatorPanelService;
import br.com.urbana.connect.application.reception.ReceptionOrchestrator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * Authorized architect panel API. The whole surface is disabled unless
 * operator.panel.enabled=true and a non-blank bearer token is configured.
 * Histories and outbound operator messages are never anonymously reachable.
 */
@RestController
@RequestMapping("/api/operator")
@ConditionalOnProperty(name = {"operator.panel.enabled", "hermes.poc.enabled"}, havingValue = "true")
public class OperatorPanelController {
    private static final int MAX_TEXT_LENGTH = 8000;
    private static final int MAX_IDEMPOTENCY_LENGTH = 128;
    private static final Pattern CONTACT_ID = Pattern.compile("[A-Za-z0-9:._-]{1,160}");
    private final OperatorPanelService service;
    private final String expectedToken;

    @Autowired
    public OperatorPanelController(OperatorPanelService service,
                                   @Value("${operator.panel.api-token:}") String expectedToken) {
        this.service = service;
        this.expectedToken = expectedToken == null ? "" : expectedToken.trim();
        if (this.expectedToken.isBlank()) {
            throw new IllegalStateException("operator.panel.api-token must be configured when the panel is enabled");
        }
    }

    @GetMapping("/conversations")
    public ResponseEntity<?> queue(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!authorized(authorization)) return unauthorized();
        return ResponseEntity.ok(service.queue());
    }

    @GetMapping("/conversations/{contactId}")
    public ResponseEntity<?> history(
            @PathVariable String contactId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!authorized(authorization)) return unauthorized();
        if (!validContactId(contactId)) return badRequest();
        try {
            return ResponseEntity.ok(service.history(contactId));
        } catch (OperatorPanelException failure) {
            return mapped(failure);
        }
    }

    @PostMapping("/conversations/{contactId}/assume")
    public ResponseEntity<?> assume(
            @PathVariable String contactId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!authorized(authorization)) return unauthorized();
        if (!validContactId(contactId)) return badRequest();
        try {
            return ResponseEntity.ok(service.assume(contactId));
        } catch (OperatorPanelException failure) {
            return mapped(failure);
        }
    }

    @PostMapping("/conversations/{contactId}/messages")
    public ResponseEntity<?> send(
            @PathVariable String contactId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) HumanResponseRequest request) {
        if (!authorized(authorization)) return unauthorized();
        if (!validContactId(contactId) || !validIdempotencyKey(idempotencyKey) || request == null
                || request.text() == null || request.text().isBlank()
                || request.text().length() > MAX_TEXT_LENGTH) {
            return badRequest();
        }
        try {
            return ResponseEntity.ok(service.send(contactId, idempotencyKey.trim(), request.text(),
                    request.occurredAt()));
        } catch (IllegalArgumentException failure) {
            return badRequest();
        } catch (OperatorPanelException failure) {
            return mapped(failure);
        }
    }

    @PostMapping("/conversations/{contactId}/ownership/urba")
    public ResponseEntity<?> returnToUrba(
            @PathVariable String contactId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) ReturnRequest request) {
        if (!authorized(authorization)) return unauthorized();
        if (!validContactId(contactId) || !validIdempotencyKey(idempotencyKey)) return badRequest();
        long expectedVersion = request == null || request.expectedVersion() == null
                ? -1 : request.expectedVersion();
        try {
            return ResponseEntity.ok(service.returnToUrba(contactId, idempotencyKey.trim(), expectedVersion));
        } catch (IllegalArgumentException failure) {
            return badRequest();
        } catch (OperatorPanelException failure) {
            return mapped(failure);
        }
    }

    private ResponseEntity<?> mapped(OperatorPanelException failure) {
        return switch (failure.code()) {
            case NOT_FOUND -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(failure.getMessage());
            case NOT_HUMAN, NOT_ASSUMED -> ResponseEntity.status(HttpStatus.CONFLICT).body(failure.getMessage());
            case RECIPIENT_UNAVAILABLE -> ResponseEntity.status(HttpStatus.CONFLICT).body(failure.getMessage());
            case SEND_FAILED -> ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(failure.getMessage());
        };
    }

    private boolean authorized(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return false;
        }
        String presented = authorization.substring("Bearer ".length()).trim();
        return !presented.isBlank() && MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean validContactId(String contactId) {
        return contactId != null && CONTACT_ID.matcher(contactId).matches();
    }

    private static boolean validIdempotencyKey(String value) {
        return value != null && !value.isBlank() && value.trim().length() <= MAX_IDEMPOTENCY_LENGTH;
    }

    private static ResponseEntity<Void> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    private static ResponseEntity<Void> badRequest() {
        return ResponseEntity.badRequest().build();
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record HumanResponseRequest(String text, Instant occurredAt) { }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ReturnRequest(Long expectedVersion) { }
}
