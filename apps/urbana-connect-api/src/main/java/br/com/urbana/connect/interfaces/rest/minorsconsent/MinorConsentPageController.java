package br.com.urbana.connect.interfaces.rest.minorsconsent;

import br.com.urbana.connect.application.minorsconsent.MinorConsentService;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentAcceptance;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;

/**
 * Private page addressed only by an unguessable locator. The term is rendered
 * server-side so the guardian can read it even before the small form script
 * runs. No customer data is retrieved by the token alone.
 */
@RestController
@Profile("!test")
public class MinorConsentPageController {
    private static final MediaType HTML = MediaType.parseMediaType("text/html;charset=UTF-8");
    private static final String PAGE_CSP = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; form-action 'self'; base-uri 'none'; "
            + "frame-ancestors 'none'; object-src 'none'";

    private final MinorConsentService service;
    private final String pendingHtml;
    private final String acceptedHtml;
    private final String messageHtml;

    public MinorConsentPageController(MinorConsentService service) {
        this.service = service;
        this.pendingHtml = read("static/consentimento-assets/consent-pending.html");
        this.acceptedHtml = read("static/consentimento-assets/consent-accepted.html");
        this.messageHtml = read("static/consentimento-assets/consent-message.html");
    }

    @GetMapping(value = "/consentimento-menores/{token}", produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> page(@PathVariable String token) {
        MinorConsentService.PageView view;
        try {
            view = service.view(token);
        } catch (MinorConsentException failure) {
            return html(failure.code() == MinorConsentException.Code.NOT_FOUND
                    ? HttpStatus.NOT_FOUND : HttpStatus.GONE, message("Link indisponível",
                    "Este link de consentimento não está disponível. Peça um novo link à Urbana."));
        }
        if (view.status() == br.com.urbana.connect.domain.minorsconsent.model.MinorConsentStatus.ACCEPTED) {
            return html(HttpStatus.OK, accepted(view));
        }
        return html(HttpStatus.OK, pending(token, view));
    }

    @GetMapping(value = "/consentimento-menores/{token}/api/state",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> state(@PathVariable String token) {
        try {
            return json(HttpStatus.OK, StateResponse.from(service.view(token)));
        } catch (MinorConsentException failure) {
            return apiError(failure);
        }
    }

    @PostMapping(value = "/consentimento-menores/{token}/api/acceptance",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> accept(@PathVariable String token,
                                    @RequestBody(required = false) AcceptanceRequest request) {
        if (request == null || request.declarationAccepted() == null
                || !request.declarationAccepted()) {
            return apiError(MinorConsentException.invalid(
                    "a declaração de ciência e concordância é obrigatória"));
        }
        try {
            MinorConsentAcceptance acceptance = service.accept(token,
                    new MinorConsentService.AcceptanceCommand(request.verificationCode(),
                            request.guardianName(),
                            request.guardianCpf(), request.guardianAddress(), request.guardianContact(),
                            request.guardianEmail(), request.childName(), request.childBirthDate(),
                            true, request.termsVersion(), request.termsHash()));
            return json(HttpStatus.OK, AcceptanceResponse.from(acceptance));
        } catch (MinorConsentException failure) {
            return apiError(failure);
        }
    }

    private String pending(String token, MinorConsentService.PageView view) {
        var request = view.request();
        return pendingHtml
                .replace("{{TITLE}}", "Termo de Consentimento Informado")
                .replace("{{SERVICE}}", escape(request.serviceType()))
                .replace("{{ENVIRONMENT}}", escape(request.environmentLabel()))
                .replace("{{TERMS_VERSION}}", escape(request.terms().version()))
                .replace("{{TERMS_HASH}}", escape(request.terms().hash()))
                .replace("{{TERM}}", escape(request.terms().text()))
                .replace("{{OFFICIAL_EMAIL}}", escape(MinorConsentTerms.OFFICIAL_EMAIL))
                .replace("{{OFFICIAL_PHONE}}", escape(MinorConsentTerms.OFFICIAL_PHONE))
                .replace("{{TOKEN}}", escape(token))
                .replace("{{DECLARATION}}", escape(MinorConsentAcceptance.DECLARATION));
    }

    private String accepted(MinorConsentService.PageView view) {
        var request = view.request();
        var acceptance = view.acceptance();
        return acceptedHtml
                .replace("{{SERVICE}}", escape(request.serviceType()))
                .replace("{{ENVIRONMENT}}", escape(request.environmentLabel()))
                .replace("{{CPF_MASKED}}", escape(acceptance.cpfMasked()))
                .replace("{{ACCEPTED_AT}}", escape(acceptance.acceptedAt().toString()))
                .replace("{{TERMS_VERSION}}", escape(acceptance.termsVersion()))
                .replace("{{TERMS_HASH}}", escape(acceptance.termsHash()))
                .replace("{{OFFICIAL_EMAIL}}", escape(MinorConsentTerms.OFFICIAL_EMAIL))
                .replace("{{OFFICIAL_PHONE}}", escape(MinorConsentTerms.OFFICIAL_PHONE));
    }

    private String message(String title, String message) {
        return messageHtml
                .replace("{{TITLE}}", escape(title))
                .replace("{{MESSAGE}}", escape(message))
                .replace("{{OFFICIAL_EMAIL}}", escape(MinorConsentTerms.OFFICIAL_EMAIL))
                .replace("{{OFFICIAL_PHONE}}", escape(MinorConsentTerms.OFFICIAL_PHONE));
    }

    private static ResponseEntity<String> html(HttpStatus status, String html) {
        return ResponseEntity.status(status)
                .contentType(HTML)
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", PAGE_CSP)
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Frame-Options", "DENY")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Robots-Tag", "noindex")
                .body(html);
    }

    private static ResponseEntity<?> json(HttpStatus status, Object body) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Robots-Tag", "noindex")
                .body(body);
    }

    private static ResponseEntity<?> apiError(MinorConsentException failure) {
        HttpStatus status = switch (failure.code()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case UNAVAILABLE, PURGED -> HttpStatus.GONE;
            case ALREADY_ACCEPTED, REQUIRED, STALE_REVISION, TERMS_STALE, CONFLICT ->
                    HttpStatus.CONFLICT;
        };
        return json(status, new ErrorResponse(failure.code().name(), failure.getMessage()));
    }

    private static String escape(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value, StandardCharsets.UTF_8.name());
    }

    private static String read(String location) {
        try {
            return new ClassPathResource(location).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("missing minors consent page resource: " + location, failure);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record AcceptanceRequest(String verificationCode, String guardianName, String guardianCpf,
                                    String guardianAddress, String guardianContact, String guardianEmail,
                                    String childName, LocalDate childBirthDate, Boolean declarationAccepted,
                                    String termsVersion, String termsHash) {
    }

    public record AcceptanceResponse(String consentId, String status, String contractingUnitId,
                                     long orderRevision, long requestRevision, String termsVersion,
                                     String termsHash, Instant acceptedAt, String cpfMasked) {
        static AcceptanceResponse from(MinorConsentAcceptance acceptance) {
            return new AcceptanceResponse(acceptance.id(), "ACCEPTED",
                    acceptance.contractingUnitId(), acceptance.orderRevision(),
                    acceptance.requestRevision(), acceptance.termsVersion(), acceptance.termsHash(),
                    acceptance.acceptedAt(), acceptance.cpfMasked());
        }
    }

    public record StateResponse(String status, String contractingUnitId, String serviceType,
                                String environmentLabel, long orderRevision, long requestRevision,
                                String termsVersion, String termsHash, String termsText,
                                String officialEmail, String officialPhone, String declarationText,
                                Instant acceptedAt, String cpfMasked) {
        static StateResponse from(MinorConsentService.PageView view) {
            var request = view.request();
            var acceptance = view.acceptance();
            return new StateResponse(view.status().name(), request.contractingUnitId(),
                    request.serviceType(), request.environmentLabel(), request.orderRevision(),
                    request.requestRevision(), request.terms().version(), request.terms().hash(),
                    request.terms().text(), MinorConsentTerms.OFFICIAL_EMAIL,
                    MinorConsentTerms.OFFICIAL_PHONE, MinorConsentAcceptance.DECLARATION,
                    acceptance == null ? null : acceptance.acceptedAt(),
                    acceptance == null ? null : acceptance.cpfMasked());
        }
    }

    public record ErrorResponse(String code, String message) {
    }
}
