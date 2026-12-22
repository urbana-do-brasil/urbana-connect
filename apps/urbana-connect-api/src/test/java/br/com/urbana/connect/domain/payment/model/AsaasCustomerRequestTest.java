package br.com.urbana.connect.domain.payment.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AsaasCustomerRequestTest {
    @Test
    void normalizesBrazilianPhonesAndRejectsUnusableValues() {
        assertThat(AsaasCustomerRequest.normalizeBrazilianPhone(null)).isNull();
        assertThat(AsaasCustomerRequest.normalizeBrazilianPhone("  ")).isNull();
        assertThat(AsaasCustomerRequest.normalizeBrazilianPhone("(11) 99999-8888"))
                .isEqualTo("11999998888");
        assertThat(AsaasCustomerRequest.normalizeBrazilianPhone("+55 (21) 3333-4444"))
                .isEqualTo("2133334444");
        assertThat(AsaasCustomerRequest.normalizeBrazilianPhone("123")).isNull();
        assertThat(new AsaasCustomerRequest("Ana Souza", "52998224725", "ana@example.com",
                "FISICA", "01310000", "Av. Paulista", "150", null, "Bela Vista", "São Paulo",
                "SP", "Brasil", "(11) 99999-8888").phone()).isEqualTo("11999998888");
    }
}
