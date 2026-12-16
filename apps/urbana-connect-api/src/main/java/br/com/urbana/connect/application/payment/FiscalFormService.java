package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;
import br.com.urbana.connect.application.security.PrivateLinkCode;
import br.com.urbana.connect.domain.payment.port.out.FiscalFormGateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * Issues and consumes private fiscal links. The conversation layer receives
 * only the URL; the form posts CPF/CNPJ and address directly to this service,
 * never through the model or transcript.
 */
public final class FiscalFormService {
    public static final String BASE_PATH = "/pagamento/dados-fiscais";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration DEFAULT_TTL = Duration.ofHours(24);

    private final FiscalFormGateway forms;
    private final FiscalDataService fiscalData;
    private final Clock clock;
    private final String pageBaseUrl;
    private final Duration ttl;
    private final String codeSecret;

    public FiscalFormService(FiscalFormGateway forms, FiscalDataService fiscalData, Clock clock,
                             String pageBaseUrl, Duration ttl, String codeSecret) {
        this.forms = Objects.requireNonNull(forms, "forms");
        this.fiscalData = Objects.requireNonNull(fiscalData, "fiscalData");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.pageBaseUrl = pageBaseUrl == null ? "" : pageBaseUrl.trim();
        this.ttl = ttl == null || ttl.isZero() || ttl.isNegative() ? DEFAULT_TTL : ttl;
        this.codeSecret = codeSecret == null ? "" : codeSecret.trim();
    }

    public Link open(String contactId, String conversationId) {
        return issue(contactId, conversationId, null, null, null);
    }

    /**
     * Retained only to reproduce and reject links issued before the order ID
     * binding. Any request with a revision but no order ID is ambiguous and is
     * refused when submitted or used to request Pix.
     */
    @Deprecated
    public Link open(String contactId, String conversationId, Long orderRevision) {
        return issue(contactId, conversationId, null, orderRevision, null);
    }

    public Link open(String contactId, String conversationId, String orderId, Long orderRevision) {
        return open(contactId, conversationId, orderId, orderRevision, null);
    }

    public Link open(String contactId, String conversationId, String orderId, Long orderRevision,
                     PaymentMethod paymentMethod) {
        boolean hasOrderId = orderId != null && !orderId.isBlank();
        if (hasOrderId != (orderRevision != null)) {
            throw new IllegalArgumentException("order id and revision must be provided together");
        }
        return issue(contactId, conversationId, hasOrderId ? orderId : null, orderRevision, paymentMethod);
    }

    private Link issue(String contactId, String conversationId, String orderId, Long orderRevision,
                       PaymentMethod paymentMethod) {
        require(contactId, "contactId");
        require(conversationId, "conversationId");
        Instant now = clock.instant();
        String token = token();
        FiscalFormRequest request = forms.save(new FiscalFormRequest(UUID.randomUUID().toString(),
                sha256(token), contactId, conversationId, now.plus(ttl), null, now,
                orderRevision, orderId, paymentMethod));
        return new Link(request.id(), token, BASE_PATH + "/" + token, url(token), request.expiresAt(),
                PrivateLinkCode.issue(codeSecret, token));
    }

    public Presentation view(String token) {
        FiscalFormRequest request = authorized(token);
        return new Presentation(request.expired(clock.instant()) ? "EXPIRED"
                : request.used() ? "USED" : "PENDING", request.expiresAt(), request.hasOrderScope());
    }

    public Receipt submit(String token, String verificationCode, FiscalDataInput input) {
        Objects.requireNonNull(input, "input");
        FiscalFormRequest request = verify(token, verificationCode);
        if (request.used()) {
            throw new IllegalStateException("fiscal form link already used");
        }
        FiscalDataResult result = fiscalData.submit(request.contactId(), input);
        forms.markUsed(request.markUsed(clock.instant()));
        return new Receipt(result.duplicate() ? "ALREADY_RECORDED" : "RECORDED",
                result.profile().personType().name(), result.profile().maskedTaxId());
    }

    public FiscalFormRequest verify(String token, String verificationCode) {
        if (!PrivateLinkCode.verify(codeSecret, token, verificationCode)) {
            throw new InvalidCodeException();
        }
        FiscalFormRequest request = authorized(token);
        if (request.expired(clock.instant())) {
            throw new IllegalStateException("fiscal form link expired");
        }
        return request;
    }

    private FiscalFormRequest authorized(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("fiscal form link is invalid");
        }
        return forms.findByTokenHash(sha256(token))
                .orElseThrow(() -> new IllegalStateException("fiscal form link is invalid"));
    }

    private String url(String token) {
        String path = BASE_PATH + "/" + token;
        if (pageBaseUrl.isBlank()) {
            return path;
        }
        return (pageBaseUrl.endsWith("/") ? pageBaseUrl.substring(0, pageBaseUrl.length() - 1)
                : pageBaseUrl) + path;
    }

    private static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("unable to hash fiscal form token", failure);
        }
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    public record Link(String requestId, String token, String pagePath, String pageUrl,
                       Instant expiresAt, String verificationCode) {
    }

    public record Presentation(String status, Instant expiresAt, boolean pixCheckout) {
        public Presentation(String status, Instant expiresAt) {
            this(status, expiresAt, false);
        }
    }

    public record Receipt(String status, String personType, String taxIdMasked) {
    }

    public static final class InvalidCodeException extends IllegalArgumentException {
        public InvalidCodeException() {
            super("verification code is invalid");
        }
    }
}
