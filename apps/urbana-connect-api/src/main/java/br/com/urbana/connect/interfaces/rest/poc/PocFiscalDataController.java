package br.com.urbana.connect.interfaces.rest.poc;

import br.com.urbana.connect.application.payment.FiscalDataInput;
import br.com.urbana.connect.application.payment.FiscalDataResult;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.domain.payment.model.FiscalDataLockedException;
import br.com.urbana.connect.domain.payment.model.FiscalDataTooEarlyException;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.ProviderAuthorizationException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Demo/operator boundary for the one-block fiscal collection. It accepts only
 * business fields; it never accepts amount, provider ids or card data, and it
 * never issues an invoice.
 */
@RestController
@RequestMapping("/api/poc/payments/fiscal-data")
@ConditionalOnProperty(name = "urbana.payments.poc-api.enabled", havingValue = "true")
public class PocFiscalDataController {
    private static final Pattern CONTACT_ALIAS = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final FiscalDataService fiscalData;
    private final String expectedToken;

    public PocFiscalDataController(FiscalDataService fiscalData,
                                   @Value("${urbana.payments.poc-api.token:}") String expectedToken) {
        this.fiscalData = fiscalData;
        this.expectedToken = expectedToken == null ? "" : expectedToken;
    }

    @PostMapping("/{contactAlias}")
    public ResponseEntity<?> submit(@PathVariable String contactAlias,
                                    @RequestBody(required = false) FiscalDataRequest request,
                                    @RequestHeader(value = "Authorization", required = false)
                                    String authorization) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!CONTACT_ALIAS.matcher(contactAlias).matches() || request == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_FISCAL_DATA"));
        }
        try {
            FiscalDataResult result = fiscalData.submit("poc:" + contactAlias, request.toInput());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", result.duplicate() ? "ALREADY_RECORDED" : "RECORDED");
            body.put("personType", result.profile().personType().name());
            body.put("taxIdMasked", result.profile().maskedTaxId());
            return ResponseEntity.status(result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED)
                    .body(body);
        } catch (FiscalDataTooEarlyException tooEarly) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "TERMS_NOT_ACCEPTED"));
        } catch (FiscalDataLockedException locked) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "FISCAL_DATA_LOCKED"));
        } catch (FiscalReviewRequiredException review) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "FISCAL_REVIEW_REQUIRED"));
        } catch (ProviderAuthorizationException unauthorized) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", "PROVIDER_AUTHORIZATION_FAILED"));
        } catch (PaymentProviderUnavailableException unavailable) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "PAYMENT_PROVIDER_UNAVAILABLE"));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_FISCAL_DATA"));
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

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record FiscalDataRequest(String personType, String name, String taxId, String email,
                                    String phone, String postalCode, String street, String number, String complement,
                                    String district, String city, String state, String country) {
        FiscalDataInput toInput() {
            return new FiscalDataInput(FiscalPersonType.from(personType), name, taxId, email,
                    postalCode, street, number, complement, district, city, state,
                    country == null || country.isBlank() ? "Brasil" : country, phone);
        }
    }
}
