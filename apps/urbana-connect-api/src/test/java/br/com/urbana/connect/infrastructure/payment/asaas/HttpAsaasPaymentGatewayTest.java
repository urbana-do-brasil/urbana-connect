package br.com.urbana.connect.infrastructure.payment.asaas;

import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.ProviderAuthorizationException;
import br.com.urbana.connect.application.payment.PaymentConfiguration;
import br.com.urbana.connect.application.payment.PaymentProperties;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class HttpAsaasPaymentGatewayTest {

    @ParameterizedTest
    @ValueSource(strings = {"", "/"})
    void sendsAsaasRequestsThroughTheConfiguredProxy(String suffix) throws Exception {
        HttpServer proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> target = new AtomicReference<>();
        proxy.createContext("/", exchange -> {
            try (exchange) {
                target.set(exchange.getRequestURI().toString());
                byte[] body = "{\"id\":\"pay_fixture\",\"deleted\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        proxy.start();
        try {
            var properties = new Binder(new MapConfigurationPropertySource(Map.of(
                    "urbana.payments.asaas.enabled", "true",
                    "urbana.payments.asaas.base-url", "http://asaas.invalid",
                    "urbana.payments.asaas.api-key", "fixture",
                    "urbana.payments.asaas.proxy-url", "http://127.0.0.1:" + proxy.getAddress().getPort() + suffix)))
                    .bind("urbana.payments", Bindable.of(PaymentProperties.class)).get();
            var gateway = new PaymentConfiguration().asaasPaymentGateway(properties, RestClient.builder());

            gateway.cancelCharge("pay_fixture");

            assertThat(target.get()).isEqualTo("http://asaas.invalid/v3/payments/pay_fixture");
        } finally {
            proxy.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://proxy.invalid:3128/%",
            "https://proxy.invalid:3128",
            "http:/path:3128",
            "http://proxy.invalid",
            "http://proxy.invalid:0",
            "http://proxy.invalid:65536",
            "http://user:password@proxy.invalid:3128",
            "http://proxy.invalid:3128/path",
            "http://proxy.invalid:3128?target=sandbox",
            "http://proxy.invalid:3128#fragment"
    })
    void rejectsInvalidProxyUrls(String proxyUrl) {
        RestClient.Builder builder = RestClient.builder();
        Duration timeout = Duration.ofSeconds(5);

        assertThatThrownBy(() -> new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "fixture", "urbana-connect-test", timeout, proxyUrl))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Asaas proxy URL must be http://host:port");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void acceptsUnconfiguredProxy(String proxyUrl) {
        var gateway = new HttpAsaasPaymentGateway(RestClient.builder(),
                "https://api-sandbox.asaas.com", "fixture", "urbana-connect-test", Duration.ofSeconds(5), proxyUrl);

        assertThat(gateway.available()).isTrue();
    }

    @Test
    void createsPixPaymentAndReadsTheQrCodeWithoutRealNetworkAccess() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/payments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("access_token", "sandbox-key"))
                .andExpect(header("User-Agent", "urbana-connect-test"))
                .andExpect(jsonPath("$.customer").value("cus_test"))
                .andExpect(jsonPath("$.billingType").value("PIX"))
                .andExpect(jsonPath("$.value").value(400.00))
                .andExpect(jsonPath("$.dueDate").value("2026-11-20"))
                .andExpect(jsonPath("$.externalReference").value("charge-1"))
                .andRespond(withSuccess("""
                        {"id":"pay_1","status":"PENDING","invoiceUrl":"https://sandbox.asaas.com/i/pay_1",
                         "externalReference":"charge-1"}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/payments/pay_1/pixQrCode"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"payload":"000201PIX","encodedImage":"aW1hZ2U=",
                         "expirationDate":"2026-11-20 23:59:59"}
                        """, MediaType.APPLICATION_JSON));

        AsaasPixCharge charge = gateway.createPixCharge(new PixChargeRequest("cus_test",
                new BigDecimal("400.00"), LocalDate.of(2026, 11, 20),
                "Decor DECOR_INTERIORES - sala", "charge-1"));

        assertThat(charge.providerChargeId()).isEqualTo("pay_1");
        assertThat(charge.providerStatus()).isEqualTo("PENDING");
        assertThat(charge.invoiceUrl()).isEqualTo("https://sandbox.asaas.com/i/pay_1");
        assertThat(charge.pixPayload()).isEqualTo("000201PIX");
        assertThat(charge.pixEncodedImage()).isEqualTo("aW1hZ2U=");
        assertThat(charge.pixExpiresAt()).isNotNull();
        server.verify();
    }

    @Test
    void createsAHostedSinglePaymentCardCheckoutWithoutAcceptingCardData() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/checkouts"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("access_token", "sandbox-key"))
                .andExpect(jsonPath("$.billingTypes[0]").value("CREDIT_CARD"))
                .andExpect(jsonPath("$.chargeTypes[0]").value("DETACHED"))
                .andExpect(jsonPath("$.customer").value("cus_test"))
                .andExpect(jsonPath("$.externalReference").value("charge-1"))
                .andExpect(jsonPath("$.callback.successUrl").value("https://app.example/briefing"))
                .andExpect(jsonPath("$.callback.cancelUrl").value("https://app.example/briefing"))
                .andExpect(jsonPath("$.callback.expiredUrl").value("https://app.example/briefing"))
                .andExpect(jsonPath("$.items[0].name").value("Decor Interiores"))
                .andExpect(jsonPath("$.items[0].description").value("Decor Interiores - sala"))
                .andExpect(jsonPath("$.items[0].quantity").value(1))
                .andExpect(jsonPath("$.items[0].value").value(400.00))
                .andExpect(jsonPath("$.creditCard").doesNotExist())
                .andExpect(jsonPath("$.creditCardNumber").doesNotExist())
                .andExpect(jsonPath("$.creditCardCcv").doesNotExist())
                .andExpect(jsonPath("$.customerData").doesNotExist())
                .andRespond(withSuccess("""
                        {"id":"checkout_1","link":"https://sandbox.asaas.com/checkoutSession/show/checkout_1",
                         "status":"ACTIVE","externalReference":"charge-1",
                         "billingTypes":["CREDIT_CARD"],"chargeTypes":["DETACHED"]}
                        """, MediaType.APPLICATION_JSON));

        AsaasHostedCheckout checkout = gateway.createCardCheckout(new HostedCardCheckoutRequest(
                "cus_test", new BigDecimal("400.00"), "Decor Interiores",
                "Decor Interiores - sala", "charge-1", "https://app.example/briefing",
                "https://app.example/briefing", "https://app.example/briefing", 1440));

        assertThat(checkout.checkoutId()).isEqualTo("checkout_1");
        assertThat(checkout.providerStatus()).isEqualTo("ACTIVE");
        assertThat(checkout.checkoutUrl())
                .isEqualTo("https://sandbox.asaas.com/checkoutSession/show/checkout_1");
        assertThat(checkout.externalReference()).isEqualTo("charge-1");
        server.verify();
    }

    @Test
    void readsTheCardPaymentLinkedToACheckoutForProviderAuthoritativeVerification() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/payments"
                        + "?checkoutSession=checkout_1&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("access_token", "sandbox-key"))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":1,"limit":100,"offset":0,
                         "data":[{"id":"pay_card_1","checkoutSession":"checkout_1",
                         "status":"CONFIRMED","billingType":"CREDIT_CARD","value":400.00,
                         "externalReference":"charge-1","deleted":false}]}
                        """, MediaType.APPLICATION_JSON));

        assertThat(gateway.findCheckoutPayments("checkout_1"))
                .singleElement()
                .satisfies(payment -> {
                    assertThat(payment.paymentId()).isEqualTo("pay_card_1");
                    assertThat(payment.checkoutSessionId()).isEqualTo("checkout_1");
                    assertThat(payment.providerStatus()).isEqualTo("CONFIRMED");
                    assertThat(payment.billingType()).isEqualTo("CREDIT_CARD");
                    assertThat(payment.value()).isEqualByComparingTo("400.00");
                    assertThat(payment.externalReference()).isEqualTo("charge-1");
                    assertThat(payment.deleted()).isFalse();
                });
        server.verify();
    }

    @Test
    void rejectsACheckoutResponseForADifferentInternalCharge() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/checkouts"))
                .andRespond(withSuccess("""
                        {"id":"checkout_1","link":"https://sandbox.asaas.com/checkoutSession/show/checkout_1",
                         "status":"ACTIVE","externalReference":"other-charge",
                         "billingTypes":["CREDIT_CARD"],"chargeTypes":["DETACHED"]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.createCardCheckout(new HostedCardCheckoutRequest(
                "cus_test", new BigDecimal("400.00"), "Decor Interiores",
                "Decor Interiores - sala", "charge-1", "https://app.example/briefing",
                "https://app.example/briefing", "https://app.example/briefing", 1440)))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessageContaining("different external reference");
        server.verify();
    }

    @Test
    void removesAStillPayableChargeUsingTheOfficialDeleteContract() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/payments/pay_1"))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(header("access_token", "sandbox-key"))
                .andRespond(withSuccess("""
                        {"deleted":true,"id":"pay_1"}
                        """, MediaType.APPLICATION_JSON));

        assertThat(gateway.supportsCancellation()).isTrue();
        gateway.cancelCharge("pay_1");
        server.verify();
    }

    @Test
    void cancelsHostedCheckoutOnlyWhenAsaasConfirmsTheSameCheckoutIsCanceled() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        String url = "https://api-sandbox.asaas.com/v3/checkouts/checkout-1/cancel";
        server.expect(requestTo(url)).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"id":"checkout-1","status":"CANCELED"}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(url)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        gateway.cancelCheckout("checkout-1");
        assertThatThrownBy(() -> gateway.cancelCheckout("checkout-1"))
                .isInstanceOf(PaymentProviderUnavailableException.class);
        server.verify();
    }

    @Test
    void treatsAnAlreadyRemovedChargeAsAnIdempotentCancellation() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/payments/pay_1"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        gateway.cancelCharge("pay_1");
        server.verify();
    }

    @Test
    void createsTheAsaasCustomerWhenTheTaxIdIsNotRegisteredYet() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("access_token", "sandbox-key"))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":0,"limit":100,"offset":0,
                         "data":[]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.name").value("Ana Souza"))
                .andExpect(jsonPath("$.cpfCnpj").value("52998224725"))
                .andExpect(jsonPath("$.email").value("ana@example.com"))
                .andExpect(jsonPath("$.personType").value("FISICA"))
                .andExpect(jsonPath("$.postalCode").value("01310000"))
                .andExpect(jsonPath("$.address").value("Av. Paulista"))
                .andExpect(jsonPath("$.addressNumber").value("150"))
                .andExpect(jsonPath("$.complement").value("Sala 201"))
                .andExpect(jsonPath("$.province").value("Bela Vista"))
                .andExpect(jsonPath("$.city").value("São Paulo"))
                .andExpect(jsonPath("$.state").value("SP"))
                .andExpect(jsonPath("$.country").value("Brasil"))
                .andRespond(withSuccess("""
                        {"id":"cus_1","name":"Ana Souza","cpfCnpj":"52998224725",
                         "email":"ana@example.com"}
                        """, MediaType.APPLICATION_JSON));

        AsaasCustomer customer = gateway.ensureCustomer(request());

        assertThat(customer.customerId()).isEqualTo("cus_1");
        assertThat(customer.taxId()).isEqualTo("52998224725");
        assertThat(customer.name()).isEqualTo("Ana Souza");
        server.verify();
    }

    @Test
    void reusesAnExistingAsaasCustomerWithTheSameTaxId() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":1,"limit":100,"offset":0,
                         "data":[{"id":"cus_existing","name":"Ana Souza",
                                  "cpfCnpj":"52998224725","email":"ana@example.com"}]}
                        """, MediaType.APPLICATION_JSON));

        AsaasCustomer customer = gateway.ensureCustomer(request());

        assertThat(customer.customerId()).isEqualTo("cus_existing");
        server.verify();
    }

    @Test
    void createsANewAsaasCustomerWithTheProvidedPhone() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":0,"limit":100,"offset":0,
                         "data":[]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.phone").value("11999998888"))
                .andExpect(jsonPath("$.mobilePhone").value("11999998888"))
                .andRespond(withSuccess("""
                        {"id":"cus_phone","name":"Ana Souza","cpfCnpj":"52998224725",
                         "email":"ana@example.com","phone":"11999998888",
                         "mobilePhone":"11999998888"}
                        """, MediaType.APPLICATION_JSON));

        AsaasCustomer customer = gateway.ensureCustomer(requestWithPhone("11999998888"));

        assertThat(customer.customerId()).isEqualTo("cus_phone");
        server.verify();
    }

    @Test
    void completesThePhoneOfAnExistingAsaasCustomerBeforeCardCheckout() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":1,"limit":100,"offset":0,
                         "data":[{"id":"cus_existing","name":"Ana Souza",
                                  "cpfCnpj":"52998224725","email":"ana@example.com"}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers/cus_existing"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.phone").value("11999998888"))
                .andExpect(jsonPath("$.mobilePhone").value("11999998888"))
                .andRespond(withSuccess("""
                        {"id":"cus_existing","name":"Ana Souza","cpfCnpj":"52998224725",
                         "email":"ana@example.com","phone":"11999998888",
                         "mobilePhone":"11999998888"}
                        """, MediaType.APPLICATION_JSON));

        AsaasCustomer customer = gateway.ensureCustomer(requestWithPhone("11999998888"));

        assertThat(customer.customerId()).isEqualTo("cus_existing");
        server.verify();
    }

    @Test
    void correctsAnExistingAsaasCustomerPhoneWhenItDiffers() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":1,"limit":100,"offset":0,
                         "data":[{"id":"cus_existing","name":"Ana Souza",
                                  "cpfCnpj":"52998224725","email":"ana@example.com",
                                  "phone":"(21) 98888-7777","mobilePhone":"(21) 98888-7777"}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers/cus_existing"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.phone").value("11999998888"))
                .andExpect(jsonPath("$.mobilePhone").value("11999998888"))
                .andRespond(withSuccess("""
                        {"id":"cus_existing","name":"Ana Souza","cpfCnpj":"52998224725",
                         "email":"ana@example.com","phone":"11999998888",
                         "mobilePhone":"11999998888"}
                        """, MediaType.APPLICATION_JSON));

        assertThat(gateway.ensureCustomer(requestWithPhone("11999998888")).customerId())
                .isEqualTo("cus_existing");
        server.verify();
    }

    @Test
    void verifiesTheSameBoundCustomerBeforeUpdatingItsPhone() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":1,"limit":100,"offset":0,
                         "data":[{"id":"cus_bound","name":"Ana Souza",
                                  "cpfCnpj":"52998224725","email":"ana@example.com"}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers/cus_bound"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.phone").value("11999998888"))
                .andExpect(jsonPath("$.mobilePhone").value("11999998888"))
                .andRespond(withSuccess("""
                        {"id":"cus_bound","name":"Ana Souza","cpfCnpj":"52998224725",
                         "phone":"11999998888","mobilePhone":"11999998888"}
                        """, MediaType.APPLICATION_JSON));

        AsaasCustomer customer = gateway.reconcileBoundCustomer(
                "cus_bound", requestWithPhone("11999998888"));

        assertThat(customer.customerId()).isEqualTo("cus_bound");
        server.verify();
    }

    @Test
    void emptyLookupForABoundCustomerRequiresReviewWithoutCreatingAnother() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":0,"limit":100,"offset":0,
                         "data":[]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.reconcileBoundCustomer(
                "cus_bound", requestWithPhone("11999998888")))
                .isInstanceOf(FiscalReviewRequiredException.class)
                .hasMessageContaining("not found");
        server.verify();
    }

    @Test
    void differentLookupCandidateForABoundCustomerRequiresReviewWithoutUpdatingIt() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":1,"limit":100,"offset":0,
                         "data":[{"id":"cus_other","name":"Outra Pessoa",
                                  "cpfCnpj":"52998224725","phone":"(21) 98888-7777"}]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.reconcileBoundCustomer(
                "cus_bound", requestWithPhone("11999998888")))
                .isInstanceOf(FiscalReviewRequiredException.class)
                .hasMessageContaining("different");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"hasMore\":false,\"totalCount\":2,\"data\":[{\"id\":\"cus_1\",\"cpfCnpj\":\"52998224725\"},{\"id\":\"cus_2\",\"cpfCnpj\":\"52998224725\"}]}",
            "{\"hasMore\":false,\"totalCount\":2,\"data\":[{\"id\":\"cus_1\",\"cpfCnpj\":\"52998224725\"},{\"id\":\"cus_2\",\"cpfCnpj\":\"11144477735\"}]}",
            "{\"hasMore\":true,\"data\":[{\"id\":\"cus_1\",\"cpfCnpj\":\"52998224725\"}]}",
            "{\"totalCount\":1,\"data\":[]}"
    })
    void boundCustomerLookupMustBeUniqueAndConsistentBeforeAnyUpdate(String json) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.reconcileBoundCustomer(
                "cus_1", requestWithPhone("11999998888")))
                .isInstanceOf(FiscalReviewRequiredException.class);
        server.verify();
    }

    @Test
    void updatesOnlyTheBoundCustomerPhoneWithoutRepeatingTheDocumentLookup() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers/cus_released"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.phone").value("11999998888"))
                .andExpect(jsonPath("$.mobilePhone").value("11999998888"))
                .andRespond(withSuccess("""
                        {"id":"cus_released","name":"Ana Souza","cpfCnpj":"52998224725",
                         "phone":"11999998888","mobilePhone":"11999998888"}
                        """, MediaType.APPLICATION_JSON));

        gateway.reconcileCustomerPhone("cus_released", "(11) 99999-8888");

        server.verify();
    }

    @Test
    void keepsAnExistingAsaasCustomerPhoneWithoutUpdatingIt() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":1,"limit":100,"offset":0,
                         "data":[{"id":"cus_existing","name":"Ana Souza",
                                  "cpfCnpj":"52998224725","email":"ana@example.com",
                                  "phone":"11999998888","mobilePhone":"11999998888"}]}
                        """, MediaType.APPLICATION_JSON));

        AsaasCustomer customer = gateway.ensureCustomer(requestWithPhone("11999998888"));

        assertThat(customer.customerId()).isEqualTo("cus_existing");
        server.verify();
    }

    @Test
    void createsANewAsaasCustomerWithA10DigitPhoneWithoutMobilePhone() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":0,"limit":100,"offset":0,
                         "data":[]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.phone").value("1133334444"))
                .andExpect(jsonPath("$.mobilePhone").doesNotExist())
                .andRespond(withSuccess("""
                        {"id":"cus_landline","name":"Ana Souza","cpfCnpj":"52998224725",
                         "email":"ana@example.com","phone":"1133334444"}
                        """, MediaType.APPLICATION_JSON));

        assertThat(gateway.ensureCustomer(requestWithPhone("1133334444")).customerId())
                .isEqualTo("cus_landline");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "not-json",
            "{\"errors\":[]}",
            "{\"errors\":[{\"code\":\"invalid_phone\"}]}",
            "{\"errors\":[{\"code\":\"\"},{\"code\":\"12345678901234567890123456789012345678901234567890123456789012345\"}]}"
    })
    void rejectsCardCheckoutWithoutLeakingProviderErrorBodies(String providerBody) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/checkouts"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON).body(providerBody));

        assertThatThrownBy(() -> gateway.createCardCheckout(hostedCardRequest()))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessageNotContaining("invalid_phone")
                .hasMessageNotContaining("not-json")
                .hasMessageNotContaining("12345678901234567890");
        server.verify();
    }

    @Test
    void logsAndFailsSafelyWhenTheCustomerPhoneUpdateIsRejected() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":1,"limit":100,"offset":0,
                         "data":[{"id":"cus_existing","name":"Ana Souza",
                                  "cpfCnpj":"52998224725","email":"ana@example.com"}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers/cus_existing"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"errors\":[{\"code\":\"invalid_phone\"}]}"));

        assertThatThrownBy(() -> gateway.ensureCustomer(requestWithPhone("11999998888")))
                .isInstanceOf(PaymentProviderUnavailableException.class);
        server.verify();
    }

    @Test
    void failsSafelyWhenTheProviderCannotBeReached() {
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(RestClient.builder(),
                "http://127.0.0.1:1", "sandbox-key", "urbana-connect-test");

        assertThatThrownBy(() -> gateway.createCardCheckout(hostedCardRequest()))
                .isInstanceOf(PaymentProviderUnavailableException.class);
    }

    @Test
    void refusesToGuessWhenMoreThanOneAsaasCustomerUsesTheSameTaxId() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":2,"limit":100,"offset":0,
                         "data":[{"id":"cus_1","name":"Ana Souza","cpfCnpj":"52998224725"},
                                 {"id":"cus_2","name":"Ana Souza","cpfCnpj":"52998224725"}]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.ensureCustomer(request()))
                .isInstanceOf(FiscalReviewRequiredException.class)
                .hasMessageContaining("more than one");
        server.verify();
    }

    @Test
    void financeOnlySeesDistinctMatchesForTheFiscalIdentity() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers?cpfCnpj=52998224725&limit=100"))
                .andRespond(withSuccess("""
                        {"hasMore":false,"totalCount":3,
                         "data":[{"id":"cus_1","cpfCnpj":"529.982.247-25"},
                                 {"id":"cus_1","cpfCnpj":"52998224725"},
                                 {"id":"cus_2","cpfCnpj":"11144477735"}]}
                        """, MediaType.APPLICATION_JSON));
        assertThat(gateway.matchingCustomerIds("52998224725")).containsExactly("cus_1");
        server.verify();
    }

    @Test
    void rejectsACustomerResponseWithADifferentTaxId() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"
                        + "?cpfCnpj=52998224725&limit=100"))
                .andRespond(withSuccess("""
                        {"object":"list","hasMore":false,"totalCount":0,"limit":100,"offset":0,
                         "data":[]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-sandbox.asaas.com/v3/customers"))
                .andRespond(withSuccess("""
                        {"id":"cus_1","name":"Ana Souza","cpfCnpj":"11222333000181"}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.ensureCustomer(request()))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessageContaining("different tax id");
        server.verify();
    }

    private static HostedCardCheckoutRequest hostedCardRequest() {
        return new HostedCardCheckoutRequest("cus_test", new BigDecimal("400.00"), "Decor Interiores",
                "Decor Interiores - sala", "charge-1", "https://app.example/briefing",
                "https://app.example/briefing", "https://app.example/briefing", 1440);
    }

    private static AsaasCustomerRequest request() {
        return new AsaasCustomerRequest("Ana Souza", "52998224725", "ana@example.com", "FISICA",
                "01310000", "Av. Paulista", "150", "Sala 201", "Bela Vista", "São Paulo", "SP",
                "Brasil");
    }

    private static AsaasCustomerRequest requestWithPhone(String phone) {
        return new AsaasCustomerRequest("Ana Souza", "52998224725", "ana@example.com", "FISICA",
                "01310000", "Av. Paulista", "150", "Sala 201", "Bela Vista", "São Paulo", "SP",
                "Brasil", phone);
    }

    @Test
    void aRejectedRemovalIsNeverTreatedAsAnInactiveCharge() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/payments/pay_1"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("""
                                {"errors":[{"code":"invalid_action","description":"payment cannot be deleted"}]}
                                """));

        assertThatThrownBy(() -> gateway.cancelCharge("pay_1"))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessageContaining("rejected removal");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 422, 503})
    void classifiesCustomerFailuresWithoutExposingRequestOrResponse(int status) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        server.expect(method(HttpMethod.GET)).andRespond(withStatus(HttpStatus.valueOf(status)).body("private"));
        Class<?> type = switch (status) {
            case 400, 422 -> FiscalReviewRequiredException.class;
            case 401, 403 -> ProviderAuthorizationException.class;
            default -> PaymentProviderUnavailableException.class;
        };

        assertThatThrownBy(() -> gateway.ensureCustomer(request())).isExactlyInstanceOf(type)
                .hasNoCause().hasMessageNotContaining("private").hasMessageNotContaining(request().taxId());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"hasMore\":true,\"data\":[]}", "{\"totalCount\":1,\"data\":[]}",
            "{\"data\":[{\"id\":\"other\",\"cpfCnpj\":\"999\"}]}"})
    void incompleteOrInconsistentLookupCannotCreateOrLinkCustomers(String json) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test");
        server.expect(method(HttpMethod.GET)).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        AsaasCustomerRequest customer = request();
        assertThatThrownBy(() -> gateway.ensureCustomer(customer)).isInstanceOf(FiscalReviewRequiredException.class);
        server.verify();
    }
}
