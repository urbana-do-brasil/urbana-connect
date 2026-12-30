package br.com.urbana.connect.interfaces.rest.payment;

import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.ProviderAuthorizationException;
import br.com.urbana.connect.application.payment.FiscalDataInput;
import br.com.urbana.connect.application.payment.FiscalFormService;
import br.com.urbana.connect.application.payment.PrivatePixCheckout;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalDataLockedException;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Private fiscal page; the token is the only capability and is never a chat argument. */
@RestController
@RequestMapping(FiscalFormService.BASE_PATH)
@ConditionalOnProperty(name = "urbana.payments.asaas.enabled", havingValue = "true")
public class FiscalFormController {
    private static final String ERROR_FIELD = "error";
    private final FiscalFormService service;
    private final PrivatePixCheckout checkout;

    public FiscalFormController(FiscalFormService service) {
        this(service, null);
    }

    @Autowired
    public FiscalFormController(FiscalFormService service, PrivatePixCheckout checkout) {
        this.service = service;
        this.checkout = checkout;
    }

    @GetMapping(value = "/{token}", produces = "text/html;charset=UTF-8")
    public ResponseEntity<ClassPathResource> page(@PathVariable String token) {
        HttpStatus status = HttpStatus.OK;
        try {
            service.view(token);
        } catch (IllegalStateException unavailable) {
            // Render the same private page so the browser shows the friendly
            // unavailable state instead of raw JSON; the page never receives order data.
            status = HttpStatus.GONE;
        }
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer")
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Robots-Tag", "noindex, nofollow")
                .header("Content-Security-Policy",
                        "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src data:; "
                                + "base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
                .body(new ClassPathResource("static/fiscal-assets/fiscal-form.html"));
    }

    @GetMapping(value = "/{token}/api", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FiscalFormService.Presentation> state(@PathVariable String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.view(token));
    }

    @PostMapping(value = "/{token}/api", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FiscalFormService.Receipt> submit(@PathVariable String token,
                                                            @RequestBody(required = false) FiscalRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("fiscal data is required");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(checkout == null ? service.submit(token, request.verificationCode(), request.toInput())
                        : checkout.submit(token, request.verificationCode(), request.toInput()));
    }

    @PostMapping(value = "/{token}/api/pix", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PrivatePixCheckout.PixDetails> pix(@PathVariable String token,
                                                            @RequestBody PixRequest request) {
        if (checkout == null) {
            throw new IllegalStateException("Pix checkout is unavailable");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(checkout.pix(token, request.verificationCode()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalid() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(Map.of(ERROR_FIELD, "INVALID_FISCAL_DATA"));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> unavailable() {
        return ResponseEntity.status(HttpStatus.GONE).cacheControl(CacheControl.noStore())
                .body(Map.of(ERROR_FIELD, "FISCAL_FORM_UNAVAILABLE"));
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record PixRequest(String verificationCode) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record FiscalRequest(String verificationCode, String personType, String name, String taxId,
                                String email, String phone, String postalCode, String street, String number,
                                String complement, String district, String city, String state,
                                String country) {
        FiscalDataInput toInput() {
            return new FiscalDataInput(FiscalPersonType.from(personType), name, taxId, email,
                    postalCode, street, number, complement, district, city, state,
                    country == null || country.isBlank() ? "Brasil" : country, phone);
        }
    }

    @ExceptionHandler(FiscalFormService.InvalidCodeException.class)
    public ResponseEntity<Map<String, String>> invalidCode() {
        return error(HttpStatus.FORBIDDEN, "INVALID_CODE");
    }

    @ExceptionHandler(FiscalReviewRequiredException.class)
    public ResponseEntity<Map<String, String>> needsReview() {
        return error(HttpStatus.CONFLICT, "FISCAL_REVIEW_REQUIRED");
    }

    @ExceptionHandler(FiscalDataLockedException.class)
    public ResponseEntity<Map<String, String>> profileLocked() {
        return error(HttpStatus.CONFLICT, "FISCAL_PROFILE_LOCKED");
    }

    @ExceptionHandler(ProviderAuthorizationException.class)
    public ResponseEntity<Map<String, String>> providerAuthorization() {
        return error(HttpStatus.BAD_GATEWAY, "PROVIDER_AUTHORIZATION_FAILED");
    }

    @ExceptionHandler(PaymentProviderUnavailableException.class)
    public ResponseEntity<Map<String, String>> providerUnavailable() {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "PROVIDER_UNAVAILABLE");
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of(ERROR_FIELD, code));
    }

    @PostMapping(value = "/{token}/api/summary", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PrivatePixCheckout.Summary> summary(@PathVariable String token,
                                                              @RequestBody PixRequest request) {
        if (checkout == null) {
            throw new IllegalStateException("order checkout is unavailable");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(checkout.summary(token, request.verificationCode()));
    }
}
