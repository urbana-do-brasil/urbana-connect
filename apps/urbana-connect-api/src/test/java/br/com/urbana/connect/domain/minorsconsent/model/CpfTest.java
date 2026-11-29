package br.com.urbana.connect.domain.minorsconsent.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CpfTest {
    private static final String VALID_CPF = "52998224725";
    private static final String VALID_CPF_FORMATTED = "529.982.247-25";

    @Test
    void acceptsFormattedOrDigitsAndStoresOnlyTheElevenDigits() {
        Cpf formatted = Cpf.parse(VALID_CPF_FORMATTED);
        Cpf digits = Cpf.parse(VALID_CPF);

        assertThat(formatted).isEqualTo(digits);
        assertThat(formatted.digits()).isEqualTo(VALID_CPF);
        assertThat(formatted.digits()).hasSize(11).containsOnlyDigits();
        assertThat(formatted.formatted()).isEqualTo(VALID_CPF_FORMATTED);
    }

    @Test
    void masksTheStoredValueSoTheFullNumberIsNeverRendered() {
        Cpf cpf = Cpf.parse(VALID_CPF_FORMATTED);

        assertThat(cpf.masked()).isEqualTo("***.***.***-25");
        assertThat(cpf.toString()).isEqualTo("***.***.***-25");
        assertThat(cpf.toString()).doesNotContain("529").doesNotContain("982").doesNotContain("247");
    }

    @Test
    void rejectsInvalidCheckDigitsRepeatedDigitsAndMalformedInput() {
        assertThatThrownBy(() -> Cpf.parse("52998224724"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CPF");
        assertThatThrownBy(() -> Cpf.parse("11111111111"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CPF");
        assertThatThrownBy(() -> Cpf.parse("123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CPF");
        assertThatThrownBy(() -> Cpf.parse(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CPF");
        assertThatThrownBy(() -> Cpf.parse(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CPF");
    }

    @Test
    void acceptsAnotherKnownValidCpf() {
        assertThat(Cpf.parse("111.444.777-35").digits()).isEqualTo("11144477735");
    }
}
