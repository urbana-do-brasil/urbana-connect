package br.com.urbana.connect.domain.payment.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FiscalProfileTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    @Test
    void acceptsAnIndividualWithMaskedCpfAndNormalizesStoredValues() {
        FiscalProfile profile = FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "529.982.247-25", "Ana@Example.com",
                new FiscalAddress("01310-000", "Av. Paulista", "150", "Sala 201", "Bela Vista",
                        "São Paulo", "sp", "Brasil"), NOW);

        assertThat(profile.personType()).isEqualTo(FiscalPersonType.INDIVIDUAL);
        assertThat(profile.taxId()).isEqualTo("52998224725");
        assertThat(profile.email()).isEqualTo("Ana@Example.com");
        assertThat(profile.address().postalCode()).isEqualTo("01310000");
        assertThat(profile.address().state()).isEqualTo("SP");
        assertThat(profile.maskedTaxId()).isEqualTo("529.***.***-25");
        assertThat(profile.asaasCustomerId()).isNull();
    }

    @Test
    void phoneIsMutableContactMetadataOutsideTheLockedFiscalContent() {
        FiscalProfile profile = FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                address(), NOW);
        FiscalProfile withPhone = profile.withPhone("(11) 99999-8888", NOW.plusSeconds(5));
        FiscalProfile otherPhone = withPhone.withPhone("(21) 98888-7777", NOW.plusSeconds(10));

        assertThat(profile.fiscalContentEquals(withPhone)).isTrue();
        assertThat(otherPhone.fiscalContentEquals(profile)).isTrue();
        assertThat(withPhone.phone()).isEqualTo("11999998888");
        assertThat(otherPhone.phone()).isEqualTo("21988887777");
        assertThat(withPhone.asaasCustomerId()).isNull();
    }

    @Test
    void acceptsALegalEntityWithMaskedCnpj() {
        FiscalProfile profile = FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.LEGAL_ENTITY, "Urbana do Brasil Ltda", "11.222.333/0001-81",
                "financeiro@example.com",
                new FiscalAddress("01310-000", "Av. Paulista", "150", null, "Bela Vista",
                        "São Paulo", "SP", "Brasil"), NOW);

        assertThat(profile.personType()).isEqualTo(FiscalPersonType.LEGAL_ENTITY);
        assertThat(profile.taxId()).isEqualTo("11222333000181");
        assertThat(profile.maskedTaxId()).isEqualTo("11.***.***/****-81");
    }

    @Test
    void normalizesAnOptionalBrazilianPhoneAndRejectsInvalidNumbers() {
        FiscalProfile profile = FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                "(11) 99999-8888", address(), NOW);

        assertThat(profile.phone()).isEqualTo("11999998888");
        assertThat(FiscalProfile.create("profile-2", "conversation-2", "contact-2",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                "   ", address(), NOW).phone()).isNull();
        assertThatThrownBy(() -> FiscalProfile.create("profile-3", "conversation-3", "contact-3",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                "123", address(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("phone");
    }

    @Test
    void infersThePersonTypeWhenItIsNotSupplied() {
        assertThat(FiscalProfile.create("profile-1", "conversation-1", "contact-1", null,
                "Ana Souza", "52998224725", "ana@example.com", address(), NOW).personType())
                .isEqualTo(FiscalPersonType.INDIVIDUAL);
        assertThat(FiscalProfile.create("profile-2", "conversation-2", "contact-2", null,
                "Urbana do Brasil Ltda", "11222333000181", "financeiro@example.com", address(), NOW)
                .personType()).isEqualTo(FiscalPersonType.LEGAL_ENTITY);
    }

    @Test
    void rejectsTaxIdsWhoseCheckDigitsDoNotMatch() {
        assertThatThrownBy(() -> FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "529.982.247-26", "ana@example.com",
                address(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CPF");
        assertThatThrownBy(() -> FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.LEGAL_ENTITY, "Urbana do Brasil Ltda", "11.222.333/0001-82",
                "financeiro@example.com", address(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CNPJ");
    }

    @Test
    void rejectsRepeatedDigitsAndConflictingPersonType() {
        assertThatThrownBy(() -> FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "111.111.111-11", "ana@example.com",
                address(), NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.LEGAL_ENTITY, "Ana Souza", "52998224725", "ana@example.com",
                address(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("personType");
    }

    @Test
    void rejectsInvalidEmailAndIncompleteAddress() {
        assertThatThrownBy(() -> FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana.example.com",
                address(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("email");
        assertThatThrownBy(() -> new FiscalAddress("1234", "Av. Paulista", "150", null,
                "Bela Vista", "São Paulo", "SP", "Brasil"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("postalCode");
        assertThatThrownBy(() -> new FiscalAddress("01310000", "Av. Paulista", "150", null,
                "Bela Vista", "São Paulo", "XX", "Brasil"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("state");
    }

    @Test
    void aResolvedAsaasCustomerIsKeptWithTheProfile() {
        FiscalProfile profile = FiscalProfile.create("profile-1", "conversation-1", "contact-1",
                FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725", "ana@example.com",
                address(), NOW);

        FiscalProfile resolved = profile.withAsaasCustomer("cus_123", NOW.plusSeconds(5));

        assertThat(resolved.asaasCustomerId()).isEqualTo("cus_123");
        assertThat(resolved.updatedAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(resolved.fiscalContentEquals(profile)).isTrue();
        assertThat(resolved.withAsaasCustomer("cus_123", NOW.plusSeconds(6))).isSameAs(resolved);
    }

    private static FiscalAddress address() {
        return new FiscalAddress("01310-000", "Av. Paulista", "150", null, "Bela Vista",
                "São Paulo", "SP", "Brasil");
    }
}
