package br.com.urbana.connect.interfaces.rest.poc;

import br.com.urbana.connect.application.payment.PixCheckoutResult;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.payment.PixCheckoutStatus;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.payment.model.FiscalDataRequiredException;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.TermsNotAcceptedException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Operator/demo boundary for one contracting unit. The legacy pix-charges path
 * stays valid; the unit-charges path selects PIX or a hosted single-payment
 * credit card by query parameter or a method-only body. Card and CVV fields
 * are not model fields, so card data cannot enter through this boundary.
 */
@RestController
@RequestMapping("/api/poc/payments")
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

    @PostMapping({"/pix-charges/{contactAlias}", "/unit-charges/{contactAlias}"})
    public ResponseEntity<?> create(@PathVariable String contactAlias,
                                    @RequestParam(value = "method", required = false) String method,
                                    @RequestBody(required = false) UnitCheckoutRequest body,
                                    @RequestHeader(value = "Authorization", required = false)
                                    String authorization) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!CONTACT_ALIAS.matcher(contactAlias).matches()) {
            return ResponseEntity.badRequest().build();
        }
        String selectedMethod = method != null && !method.isBlank()
                ? method
                : body != null && body.method() != null && !body.method().isBlank()
                ? body.method()
                : "PIX";
        try {
            PixCheckoutResult result = checkout.createOrResumeForContact(
                    "poc:" + contactAlias, selectedMethod);
            HttpStatus status = result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
            return ResponseEntity.status(status).body(result);
        } catch (TermsNotAcceptedException rejected) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "TERMS_NOT_ACCEPTED"));
        } catch (FiscalDataRequiredException required) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "FISCAL_DATA_REQUIRED"));
        } catch (MinorConsentException consent) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "MINOR_CONSENT_REQUIRED", "reason", consent.code().name()));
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

    @GetMapping({"/pix-charges/{contactAlias}", "/unit-charges/{contactAlias}"})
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

    /** Only the payment method is read; card and CVV fields are never model fields. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UnitCheckoutRequest(String method) {
    }
}
