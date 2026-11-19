package br.com.urbana.connect.interfaces.rest.poc;

import br.com.urbana.connect.application.payment.PixCheckoutResult;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.payment.PixCheckoutStatus;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.TermsNotAcceptedException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Operator/demo boundary for the first MVP slice. Production conversation
 * invocation uses the same PixCheckoutService through the allowlisted tool.
 */
@RestController
@RequestMapping("/api/poc/payments/pix-charges")
@ConditionalOnProperty(name = "urbana.payments.poc-api.enabled", havingValue = "true")
public class PocPixPaymentController {
    private static final Pattern CONTACT_ALIAS = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final PixCheckoutService checkout;
    private final String expectedToken;

    public PocPixPaymentController(PixCheckoutService checkout,
                                   @Value("${urbana.payments.poc-api.token:}") String expectedToken) {
        this.checkout = checkout;
        this.expectedToken = expectedToken == null ? "" : expectedToken;
    }

    @PostMapping("/{contactAlias}")
    public ResponseEntity<?> create(@PathVariable String contactAlias,
                                    @RequestHeader(value = "Authorization", required = false)
                                    String authorization) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!CONTACT_ALIAS.matcher(contactAlias).matches()) {
            return ResponseEntity.badRequest().build();
        }
        try {
            PixCheckoutResult result = checkout.createOrResumeForContact("poc:" + contactAlias);
            HttpStatus status = result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
            return ResponseEntity.status(status).body(result);
        } catch (TermsNotAcceptedException rejected) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "TERMS_NOT_ACCEPTED"));
        } catch (PaymentProviderUnavailableException unavailable) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "PAYMENT_PROVIDER_UNAVAILABLE"));
        } catch (IllegalStateException conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "PAYMENT_STATE_CONFLICT"));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_PAYMENT_REQUEST"));
        }
    }

    @GetMapping("/{contactAlias}")
    public ResponseEntity<?> current(@PathVariable String contactAlias,
                                     @RequestHeader(value = "Authorization", required = false)
                                     String authorization) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!CONTACT_ALIAS.matcher(contactAlias).matches()) {
            return ResponseEntity.badRequest().build();
        }
        try {
            return ResponseEntity.ok(checkout.statusForContact("poc:" + contactAlias));
        } catch (IllegalArgumentException | IllegalStateException missing) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "PAYMENT_NOT_FOUND"));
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
}
