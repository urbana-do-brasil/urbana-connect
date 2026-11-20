package br.com.urbana.connect.infrastructure.payment.asaas;

import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DisabledAsaasPaymentGatewayTest {

    @Test
    void defaultOffBoundaryCannotCreateAChargeOrReachTheNetwork() {
        DisabledAsaasPaymentGateway gateway = new DisabledAsaasPaymentGateway();

        assertThat(gateway.available()).isFalse();
        assertThat(gateway.supportsCancellation()).isFalse();
        assertThatThrownBy(() -> gateway.createPixCharge(new PixChargeRequest("cus_test",
                new BigDecimal("400.00"), LocalDate.of(2026, 11, 20), "test", "charge-1")))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessageContaining("disabled");
        assertThatThrownBy(() -> gateway.cancelCharge("pay_1"))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessageContaining("disabled");
    }
}
