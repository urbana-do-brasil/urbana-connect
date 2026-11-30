package br.com.urbana.connect.interfaces.rest.payment;

import br.com.urbana.connect.application.payment.AsaasWebhookEvent;
import br.com.urbana.connect.application.payment.AsaasWebhookService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/** Receives Asaas payment events only when the integration is explicitly enabled. */
@RestController
@RequestMapping("/api/payments/asaas")
@ConditionalOnProperty(name = "urbana.payments.asaas.enabled", havingValue = "true")
public class AsaasWebhookController {
    private final AsaasWebhookService service;
    private final String expectedToken;

    @Autowired
    public AsaasWebhookController(AsaasWebhookService service,
                                  @Value("${urbana.payments.asaas.webhook-token:}") String expectedToken) {
        this.service = service;
        this.expectedToken = expectedToken == null ? "" : expectedToken;
    }

    @PostMapping("/webhook")
    public ResponseEntity<Map<String, Object>> receive(
            @RequestHeader(value = "asaas-access-token", required = false) String token,
            @RequestBody AsaasWebhookEvent event) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            AsaasWebhookService.Result result = service.process(event, hash(event));
            if (result == AsaasWebhookService.Result.RETRY_ASSOCIATION
                    || result == AsaasWebhookService.Result.RETRY_VERIFICATION) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(Map.of("received", false, "result", result.name()));
            }
            return ResponseEntity.ok(Map.of("received", true, "result", result.name()));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().build();
        }
    }

    private boolean authorized(String token) {
        if (expectedToken.isBlank() || token == null || token.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(expectedToken.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(AsaasWebhookEvent event) {
        try {
            String material = event.id() + "|" + event.event() + "|"
                    + (event.payment() == null ? "" : event.payment().id() + "|"
                    + event.payment().status() + "|" + event.payment().value() + "|"
                    + event.payment().externalReference())
                    + (event.checkout() == null ? "" : "|" + event.checkout().id() + "|"
                    + event.checkout().status() + "|" + event.checkout().externalReference());
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("unable to hash provider event", exception);
        }
    }
}
