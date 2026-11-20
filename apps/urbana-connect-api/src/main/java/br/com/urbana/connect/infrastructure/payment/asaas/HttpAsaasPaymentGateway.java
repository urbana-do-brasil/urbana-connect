package br.com.urbana.connect.infrastructure.payment.asaas;

import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Official Asaas HTTP contract: POST /v3/payments with billingType PIX and
 * GET /v3/payments/{id}/pixQrCode. The API key always comes from environment
 * configuration and is never logged.
 */
public final class HttpAsaasPaymentGateway implements AsaasPaymentGateway {
    private static final DateTimeFormatter ASAAS_DATE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId SAO_PAULO = ZoneId.of("America/Sao_Paulo");

    private final RestClient client;

    public HttpAsaasPaymentGateway(RestClient.Builder builder, String baseUrl, String apiKey,
                                   String userAgent, Duration timeout) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Asaas apiKey is required when the Pix integration is enabled");
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("Asaas baseUrl is required when the Pix integration is enabled");
        }
        this.client = builder.clone()
                .baseUrl(baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl)
                .defaultHeader("access_token", apiKey)
                .defaultHeader("User-Agent", userAgent == null || userAgent.isBlank()
                        ? "urbana-connect/1.0" : userAgent)
                .defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public boolean supportsCancellation() {
        return true;
    }

    /**
     * Official Asaas removal of a still-payable charge. The endpoint returns
     * {@code {deleted, id}} and never refunds paid amounts; an amount already
     * received must follow the refund/regularization flow instead.
     */
    @Override
    public void cancelCharge(String providerChargeId) {
        if (providerChargeId == null || providerChargeId.isBlank()) {
            throw new IllegalArgumentException("providerChargeId must not be blank");
        }
        try {
            PaymentDeleteResponse response = client.delete()
                    .uri("/v3/payments/{id}", providerChargeId)
                    .retrieve()
                    .body(PaymentDeleteResponse.class);
            if (response != null && Boolean.TRUE.equals(response.deleted())
                    && providerChargeId.equals(response.id())) {
                return;
            }
            throw new PaymentProviderUnavailableException(
                    "Asaas did not confirm removal of the superseded Pix charge");
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 404) {
                // A previous removal is idempotent for our purpose: the charge
                // is no longer payable.
                return;
            }
            throw new PaymentProviderUnavailableException(
                    "Asaas rejected removal of the superseded Pix charge", failure);
        } catch (RestClientException failure) {
            throw new PaymentProviderUnavailableException(
                    "Asaas did not answer the superseded Pix charge removal", failure);
        }
    }

    @Override
    public AsaasPixCharge createPixCharge(PixChargeRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("customer", request.customerId());
        body.put("billingType", "PIX");
        body.put("value", request.value());
        body.put("dueDate", request.dueDate().toString());
        body.put("description", request.description());
        body.put("externalReference", request.externalReference());

        AsaasPaymentResponse payment;
        try {
            payment = client.post()
                    .uri("/v3/payments")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(AsaasPaymentResponse.class);
        } catch (RestClientException failure) {
            throw new PaymentProviderUnavailableException("Asaas rejected the Pix charge creation", failure);
        }
        if (payment == null || payment.id() == null || payment.id().isBlank()) {
            throw new PaymentProviderUnavailableException("Asaas returned no payment id");
        }
        if (payment.externalReference() != null
                && !request.externalReference().equals(payment.externalReference())) {
            throw new PaymentProviderUnavailableException("Asaas returned a different external reference");
        }
        if (payment.value() != null && request.value().compareTo(payment.value()) != 0) {
            throw new PaymentProviderUnavailableException("Asaas returned a different charge amount");
        }

        String pixPayload = null;
        String encodedImage = null;
        Instant expiresAt = null;
        try {
            QrCodeResponse qrCode = client.get()
                    .uri("/v3/payments/{id}/pixQrCode", payment.id())
                    .retrieve()
                    .body(QrCodeResponse.class);
            if (qrCode != null) {
                pixPayload = qrCode.payload();
                encodedImage = qrCode.encodedImage();
                expiresAt = parseExpiration(qrCode.expirationDate());
            }
        } catch (RestClientException ignored) {
            // The invoice URL still lets the customer pay; a transient QR read
            // failure must not create a second provider charge.
        }
        return new AsaasPixCharge(payment.id(), payment.status(), payment.invoiceUrl(),
                pixPayload, encodedImage, expiresAt);
    }

    private static Instant parseExpiration(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value, ASAAS_DATE_TIME).atZone(SAO_PAULO).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record AsaasPaymentResponse(String id, String status, BigDecimal value, String invoiceUrl,
                                String externalReference) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PaymentDeleteResponse(String id, Boolean deleted) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record QrCodeResponse(String encodedImage, String payload, String expirationDate, String description) {
    }
}
