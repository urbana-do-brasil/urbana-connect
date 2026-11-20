package br.com.urbana.connect.infrastructure.payment.asaas;

import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class HttpAsaasPaymentGatewayTest {

    @Test
    void createsPixPaymentAndReadsTheQrCodeWithoutRealNetworkAccess() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test",
                Duration.ofSeconds(2));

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
    void removesAStillPayableChargeUsingTheOfficialDeleteContract() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test",
                Duration.ofSeconds(2));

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
    void treatsAnAlreadyRemovedChargeAsAnIdempotentCancellation() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test",
                Duration.ofSeconds(2));

        server.expect(requestTo("https://api-sandbox.asaas.com/v3/payments/pay_1"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        gateway.cancelCharge("pay_1");
        server.verify();
    }

    @Test
    void aRejectedRemovalIsNeverTreatedAsAnInactiveCharge() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpAsaasPaymentGateway gateway = new HttpAsaasPaymentGateway(builder,
                "https://api-sandbox.asaas.com", "sandbox-key", "urbana-connect-test",
                Duration.ofSeconds(2));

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
}
