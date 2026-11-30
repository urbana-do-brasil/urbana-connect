package br.com.urbana.connect.interfaces.rest.poc;

import br.com.urbana.connect.application.payment.JointChargeCheckoutRequest;
import br.com.urbana.connect.application.payment.JointChargeResult;
import br.com.urbana.connect.application.payment.JointChargeService;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.payment.model.FiscalDataRequiredException;
import br.com.urbana.connect.domain.payment.model.FreshAcceptanceRequiredException;
import br.com.urbana.connect.domain.payment.model.JointChargeCancellationRequiresReviewException;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.TermsNotAcceptedException;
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
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Operator/demo boundary for explicitly referenced units. Values, services and
 * acceptance evidence are never accepted from the client; only the opaque
 * presentation ids are submitted and the server rebuilds the itemized charge.
 */
@RestController
@RequestMapping("/api/poc/payments/joint-charges")
@ConditionalOnProperty(name = "urbana.payments.poc-api.enabled", havingValue = "true")
public class PocJointPaymentController {
    private static final Pattern CONTACT_ALIAS = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final JointChargeService jointCharges;
    private final String expectedToken;

    public PocJointPaymentController(JointChargeService jointCharges,
                                     @Value("${urbana.payments.poc-api.token:}") String expectedToken) {
        this.jointCharges = jointCharges;
        this.expectedToken = expectedToken == null ? "" : expectedToken;
    }

    @PostMapping("/{contactAlias}")
    public ResponseEntity<?> create(@PathVariable String contactAlias,
                                    @RequestBody(required = false) JointChargeCheckoutRequest request,
                                    @RequestHeader(value = "Authorization", required = false)
                                    String authorization) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!CONTACT_ALIAS.matcher(contactAlias).matches() || request == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_PAYMENT_REQUEST"));
        }
        try {
            JointChargeResult result = jointCharges.createOrResumeForContact(
                    "poc:" + contactAlias, request);
            HttpStatus status = result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
            return ResponseEntity.status(status).body(result);
        } catch (FreshAcceptanceRequiredException fresh) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "FRESH_ACCEPTANCE_REQUIRED"));
        } catch (TermsNotAcceptedException rejected) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "TERMS_NOT_ACCEPTED"));
        } catch (JointChargeCancellationRequiresReviewException review) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "CHARGE_CANCELLATION_REQUIRES_REVIEW"));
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
            return ResponseEntity.ok(jointCharges.statusForContact("poc:" + contactAlias));
        } catch (IllegalArgumentException | IllegalStateException missing) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "PAYMENT_NOT_FOUND"));
        }
    }

    @GetMapping("/{contactAlias}/history")
    public ResponseEntity<List<JointChargeResult>> history(@PathVariable String contactAlias,
                                                           @RequestHeader(value = "Authorization",
                                                                   required = false) String authorization) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!CONTACT_ALIAS.matcher(contactAlias).matches()) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(jointCharges.historyForContact("poc:" + contactAlias));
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
