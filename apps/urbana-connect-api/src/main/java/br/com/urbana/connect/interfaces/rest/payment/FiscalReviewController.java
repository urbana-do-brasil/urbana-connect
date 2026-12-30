package br.com.urbana.connect.interfaces.rest.payment;

import br.com.urbana.connect.application.config.HermesReception;
import br.com.urbana.connect.application.payment.FiscalReviewService;
import br.com.urbana.connect.domain.payment.model.FiscalDataTooEarlyException;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RestController
@RequestMapping("/internal/finance/fiscal-reviews")
@ConditionalOnExpression(HermesReception.FISCAL)
public class FiscalReviewController {
    private final FiscalReviewService service;
    private final String token;

    public FiscalReviewController(FiscalReviewService service,
            @Value("${urbana.payments.finance-token:}") String token) {
        this.service = service;
        this.token = token;
    }

    private void authorize(String authorization) {
        if (token.isBlank() || authorization == null
                || !MessageDigest.isEqual(("Bearer " + token).getBytes(StandardCharsets.UTF_8),
                        authorization.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    @GetMapping
    public ResponseEntity<?> pending(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authorize(authorization);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.pending());
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> candidates(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable String id) {
        authorize(authorization);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.candidates(id));
    }

    public record Selection(String customerId) {}

    @PostMapping("/{id}")
    public ResponseEntity<?> release(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable String id, @RequestBody Selection selection) {
        authorize(authorization);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                java.util.Map.of("notification", service.release(id, selection.customerId())));
    }

    @ExceptionHandler({FiscalReviewService.Conflict.class, FiscalDataTooEarlyException.class})
    public ResponseEntity<Void> conflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    @ExceptionHandler(PaymentProviderUnavailableException.class)
    public ResponseEntity<Void> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
    }
}
