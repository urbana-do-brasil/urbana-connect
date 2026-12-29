package br.com.urbana.connect.infrastructure.payment.asaas;

import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.ProviderAuthorizationException;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.AsaasPixDetails;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.infrastructure.http.EgressProxy;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.util.List;
import java.util.Map;

/**
 * Official Asaas HTTP contract: Pix via POST /v3/payments and
 * GET /v3/payments/{id}/pixQrCode; single-payment credit card via
 * POST /v3/checkouts and GET /v3/payments?checkoutSession={id}. The API key
 * always comes from environment configuration and is never logged.
 */
public final class HttpAsaasPaymentGateway implements AsaasPaymentGateway {
    private static final Logger LOGGER = LoggerFactory.getLogger(HttpAsaasPaymentGateway.class);
    private static final ObjectMapper ERROR_JSON = new ObjectMapper();
    private static final DateTimeFormatter ASAAS_DATE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId SAO_PAULO = ZoneId.of("America/Sao_Paulo");

    private final RestClient client;

    public HttpAsaasPaymentGateway(RestClient.Builder builder, String baseUrl, String apiKey,
                                   String userAgent, Duration timeout, String proxyUrl) {
        this(builder.clone().requestFactory(EgressProxy.requestFactory(timeout, proxyUrl, "Asaas")), baseUrl, apiKey, userAgent);
    }

    HttpAsaasPaymentGateway(RestClient.Builder builder, String baseUrl, String apiKey, String userAgent) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Asaas apiKey is required when the integration is enabled");
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("Asaas baseUrl is required when the integration is enabled");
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
    public void cancelCheckout(String checkoutId) {
        if (checkoutId == null || checkoutId.isBlank()) {
            throw new IllegalArgumentException("checkoutId must not be blank");
        }
        try {
            CheckoutResponse response = client.post()
                    .uri("/v3/checkouts/{id}/cancel", checkoutId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of())
                    .retrieve()
                    .body(CheckoutResponse.class);
            if (response == null || !checkoutId.equals(response.id()) || !"CANCELED".equals(response.status())) {
                throw new PaymentProviderUnavailableException("Asaas did not confirm checkout cancellation");
            }
        } catch (RestClientException failure) {
            throw new PaymentProviderUnavailableException("Asaas did not confirm checkout cancellation", failure);
        }
    }

    /**
     * Official single-payment credit-card Checkout. The request contains only
     * amount, description, callback URLs and the internal reference; the payer
     * enters card data exclusively on the Asaas-hosted page.
     */
    @Override
    public AsaasHostedCheckout createCardCheckout(HostedCardCheckoutRequest request) {
        Map<String, Object> callback = new LinkedHashMap<>();
        callback.put("successUrl", request.successUrl());
        callback.put("cancelUrl", request.cancelUrl());
        callback.put("expiredUrl", request.expiredUrl());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("billingTypes", List.of("CREDIT_CARD"));
        body.put("chargeTypes", List.of("DETACHED"));
        body.put("minutesToExpire", request.minutesToExpire());
        body.put("customer", request.customerId());
        body.put("externalReference", request.externalReference());
        body.put("callback", callback);
        body.put("items", request.items().stream().map(line -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", line.name());
            item.put("description", line.description());
            item.put("quantity", 1);
            item.put("value", line.value());
            if (line.externalReference() != null) {
                item.put("externalReference", line.externalReference());
            }
            return item;
        }).toList());

        CheckoutResponse checkout;
        try {
            checkout = client.post()
                    .uri("/v3/checkouts")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(CheckoutResponse.class);
        } catch (RestClientException failure) {
            logProviderFailure("create_card_checkout", failure);
            throw new PaymentProviderUnavailableException(
                    "Asaas rejected the hosted credit-card checkout creation", failure);
        }
        if (checkout == null || checkout.id() == null || checkout.id().isBlank()) {
            throw new PaymentProviderUnavailableException("Asaas returned no checkout id");
        }
        if (checkout.link() == null || checkout.link().isBlank()) {
            throw new PaymentProviderUnavailableException("Asaas returned no checkout link");
        }
        if (checkout.externalReference() != null
                && !request.externalReference().equals(checkout.externalReference())) {
            throw new PaymentProviderUnavailableException(
                    "Asaas returned a different external reference for the checkout");
        }
        if (checkout.billingTypes() != null
                && (checkout.billingTypes().size() != 1
                || !"CREDIT_CARD".equals(checkout.billingTypes().getFirst()))) {
            throw new PaymentProviderUnavailableException(
                    "Asaas returned a checkout with an unapproved payment method");
        }
        if (checkout.chargeTypes() != null
                && (checkout.chargeTypes().size() != 1
                || !"DETACHED".equals(checkout.chargeTypes().getFirst()))) {
            throw new PaymentProviderUnavailableException(
                    "Asaas returned a checkout with an unapproved charge type");
        }
        return new AsaasHostedCheckout(checkout.id(), checkout.status(), checkout.link(),
                request.externalReference());
    }

    /**
     * Official reconciliation query: the payment created by a checkout carries
     * its checkoutSession id plus provider status, amount, reference and
     * billing type. The browser callback is never used as confirmation.
     */
    @Override
    public List<AsaasProviderPayment> findCheckoutPayments(String checkoutId) {
        if (checkoutId == null || checkoutId.isBlank()) {
            throw new IllegalArgumentException("checkoutId must not be blank");
        }
        PaymentListResponse response;
        try {
            response = client.get()
                    .uri(builder -> builder.path("/v3/payments")
                            .queryParam("checkoutSession", checkoutId)
                            .queryParam("limit", 100)
                            .build())
                    .retrieve()
                    .body(PaymentListResponse.class);
        } catch (RestClientException failure) {
            throw new PaymentProviderUnavailableException(
                    "Asaas did not answer the checkout payment lookup", failure);
        }
        if (response == null || response.data() == null) {
            return List.of();
        }
        return response.data().stream()
                .filter(payment -> payment != null && payment.id() != null && !payment.id().isBlank())
                .map(payment -> new AsaasProviderPayment(payment.id(), payment.checkoutSession(),
                        payment.status(), payment.billingType(), payment.value(),
                        payment.externalReference(), Boolean.TRUE.equals(payment.deleted())))
                .toList();
    }

    private CustomerListResponse lookup(String taxId) {
        CustomerListResponse existing;
        try {
            existing = client.get()
                    .uri(builder -> builder.path("/v3/customers")
                            .queryParam("cpfCnpj", taxId)
                            .queryParam("limit", 100)
                            .build())
                    .retrieve()
                    .body(CustomerListResponse.class);
        } catch (RestClientException failure) {
            throw customerFailure(failure);
        }
        if (existing == null || existing.data() == null) {
            throw new PaymentProviderUnavailableException("incomplete customer lookup");
        }
        if (Boolean.TRUE.equals(existing.hasMore())
                || existing.totalCount() != null && existing.totalCount() > existing.data().size()) {
            throw new FiscalReviewRequiredException("ambiguous customer lookup");
        }
        return existing;
    }

    @Override
    public List<String> matchingCustomerIds(String taxId) {
        return lookup(taxId).data().stream()
                .filter(customer -> customer != null && taxId.equals(digits(customer.cpfCnpj())))
                .map(CustomerResponse::id)
                .filter(id -> id != null && !id.isBlank())
                .distinct().toList();
    }

    @Override
    public void reconcileCustomerPhone(String customerId, String phone) {
        if (customerId == null || customerId.isBlank()) {
            throw new IllegalArgumentException("customerId must not be blank");
        }
        String normalized = AsaasCustomerRequest.normalizeBrazilianPhone(phone);
        if (normalized == null) {
            return;
        }
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("phone", normalized);
        if (normalized.length() == 11) {
            update.put("mobilePhone", normalized);
        }
        updateCustomerPhone(customerId, update);
    }

    /**
     * Reuses a provider customer with the same CPF/CNPJ or creates one from the
     * fiscal profile collected by Urbana. No fiscal data is trusted from the
     * payer's browser.
     */
    @Override
    public AsaasCustomer ensureCustomer(AsaasCustomerRequest request) {
        List<CustomerResponse> matches = matchingCustomers(request.taxId());
        if (matches.size() > 1) {
            throw new FiscalReviewRequiredException(
                    "more than one Asaas customer uses the same tax id and requires review");
        }
        if (matches.size() == 1) {
            return reuseCustomer(matches.getFirst(), request);
        }
        return createCustomer(request);
    }

    @Override
    public AsaasCustomer reconcileBoundCustomer(String customerId, AsaasCustomerRequest request) {
        if (customerId == null || customerId.isBlank()) {
            throw new IllegalArgumentException("customerId must not be blank");
        }
        List<CustomerResponse> matches = matchingCustomers(request.taxId());
        if (matches.isEmpty()) {
            throw new FiscalReviewRequiredException(
                    "bound Asaas customer was not found for the fiscal identity");
        }
        if (matches.size() > 1) {
            throw new FiscalReviewRequiredException(
                    "more than one Asaas customer uses the same tax id and requires review");
        }
        CustomerResponse customer = matches.getFirst();
        if (!customerId.equals(customer.id())) {
            throw new FiscalReviewRequiredException(
                    "customer lookup returned a different Asaas customer than the bound one");
        }
        ensureCustomerPhone(customer, request.phone());
        return customerResult(customer, request);
    }

    private List<CustomerResponse> matchingCustomers(String taxId) {
        CustomerListResponse existing = lookup(taxId);
        List<CustomerResponse> matches = existing.data().stream()
                .filter(customer -> matchesTaxId(customer, taxId))
                .toList();
        if (matches.size() != existing.data().size()) {
            throw new FiscalReviewRequiredException("inconsistent customer lookup");
        }
        return matches;
    }

    private static boolean matchesTaxId(CustomerResponse customer, String taxId) {
        return customer != null && customer.id() != null && !customer.id().isBlank()
                && taxId.equals(digits(customer.cpfCnpj()));
    }

    private AsaasCustomer reuseCustomer(CustomerResponse customer, AsaasCustomerRequest request) {
        ensureCustomerPhone(customer, request.phone());
        return customerResult(customer, request);
    }

    private AsaasCustomer createCustomer(AsaasCustomerRequest request) {
        CustomerResponse created;
        try {
            created = client.post()
                    .uri("/v3/customers")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(customerBody(request))
                    .retrieve()
                    .body(CustomerResponse.class);
        } catch (RestClientException failure) {
            throw customerFailure(failure);
        }
        if (created == null || created.id() == null || created.id().isBlank()) {
            throw new PaymentProviderUnavailableException("Asaas returned no customer id");
        }
        if (!request.taxId().equals(digits(created.cpfCnpj()))) {
            throw new PaymentProviderUnavailableException(
                    "Asaas returned a customer with a different tax id");
        }
        return customerResult(created, request);
    }

    private static AsaasCustomer customerResult(CustomerResponse customer, AsaasCustomerRequest request) {
        String name = customer.name() == null || customer.name().isBlank()
                ? request.name() : customer.name();
        return new AsaasCustomer(customer.id(), name, request.taxId());
    }

    private static Map<String, Object> customerBody(AsaasCustomerRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", request.name());
        body.put("cpfCnpj", request.taxId());
        body.put("email", request.email());
        body.put("personType", request.personType());
        body.put("postalCode", request.postalCode());
        body.put("address", request.street());
        body.put("addressNumber", request.number());
        if (request.complement() != null) {
            body.put("complement", request.complement());
        }
        body.put("province", request.district());
        body.put("city", request.city());
        body.put("state", request.state());
        body.put("country", request.country());
        if (request.phone() != null) {
            body.put("phone", request.phone());
            if (request.phone().length() == 11) {
                body.put("mobilePhone", request.phone());
            }
        }
        return body;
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
            logProviderFailure("create_pix_charge", failure);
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

        AsaasPixDetails pix = findPixDetails(payment.id());
        return new AsaasPixCharge(payment.id(), payment.status(), payment.invoiceUrl(),
                pix.payload(), pix.encodedImage(), pix.expiresAt());
    }

    @Override
    public AsaasPixDetails findPixDetails(String providerChargeId) {
        try {
            QrCodeResponse qrCode = client.get()
                    .uri("/v3/payments/{id}/pixQrCode", providerChargeId)
                    .retrieve()
                    .body(QrCodeResponse.class);
            if (qrCode != null) {
                return new AsaasPixDetails(qrCode.payload(), qrCode.encodedImage(),
                        parseExpiration(qrCode.expirationDate()));
            }
        } catch (RestClientException ignored) {
            // The invoice URL still lets the customer pay; a transient QR read
            // failure must not create a second provider charge.
        }
        return AsaasPixDetails.EMPTY;
    }

    private static String digits(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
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

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CheckoutResponse(String id, String link, String status, String externalReference,
                            List<String> billingTypes, List<String> chargeTypes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PaymentListResponse(String object, Boolean hasMore, Integer totalCount, Integer limit,
                               Integer offset, List<PaymentResponse> data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PaymentResponse(String id, String checkoutSession, String status, String billingType,
                           BigDecimal value, String externalReference, Boolean deleted) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CustomerListResponse(String object, Boolean hasMore, Integer totalCount, Integer limit,
                                Integer offset, List<CustomerResponse> data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CustomerResponse(String id, String name, String cpfCnpj, String email,
                            String phone, String mobilePhone) {
    }

    private void ensureCustomerPhone(CustomerResponse customer, String phone) {
        if (phone == null) {
            return;
        }
        String customerPhone = AsaasCustomerRequest.normalizeBrazilianPhone(customer.phone());
        String customerMobile = AsaasCustomerRequest.normalizeBrazilianPhone(customer.mobilePhone());
        boolean updatePhone = customerPhone == null || !customerPhone.equals(phone);
        boolean updateMobile = phone.length() == 11
                && (customerMobile == null || !customerMobile.equals(phone));
        if (!updatePhone && !updateMobile) {
            return;
        }
        Map<String, Object> update = new LinkedHashMap<>();
        if (updatePhone) {
            update.put("phone", phone);
        }
        if (updateMobile) {
            update.put("mobilePhone", phone);
        }
        updateCustomerPhone(customer.id(), update);
    }

    private void updateCustomerPhone(String customerId, Map<String, Object> update) {
        try {
            client.put()
                    .uri("/v3/customers/{id}", customerId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(update)
                    .retrieve()
                    .body(CustomerResponse.class);
        } catch (RestClientException failure) {
            logProviderFailure("update_customer_phone", failure);
            throw customerFailure(failure);
        }
    }

    private static void logProviderFailure(String operation, RestClientException failure) {
        if (failure instanceof RestClientResponseException response) {
            LOGGER.warn("asaas_request_failed operation={} status={} codes={}",
                    operation, response.getStatusCode().value(), errorCodes(response.getResponseBodyAsString()));
            return;
        }
        LOGGER.warn("asaas_request_failed operation={} errorType={}",
                operation, failure.getClass().getSimpleName());
    }

    private static List<String> errorCodes(String body) {
        if (body == null || body.isBlank()) {
            return List.of();
        }
        try {
            JsonNode errors = ERROR_JSON.readTree(body).path("errors");
            if (!errors.isArray()) {
                return List.of();
            }
            List<String> codes = new java.util.ArrayList<>();
            for (JsonNode error : errors) {
                String code = error.path("code").asText("");
                if (!code.isBlank() && code.length() <= 64) {
                    codes.add(code);
                }
            }
            return codes;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static PaymentProviderUnavailableException customerFailure(RestClientException failure) {
        // Avoid carrying query parameters or provider payloads into logs and API responses.
        if (failure instanceof RestClientResponseException response) {
            int status = response.getStatusCode().value();
            if (status == 400 || status == 422) {
                return new FiscalReviewRequiredException("customer registration requires verification");
            }
            if (status == 401 || status == 403) {
                return new ProviderAuthorizationException("customer operation unauthorized");
            }
        }
        return new PaymentProviderUnavailableException("customer operation unavailable");
    }
}
