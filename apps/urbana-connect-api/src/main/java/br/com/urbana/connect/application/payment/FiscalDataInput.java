package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.FiscalAddress;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;

/**
 * Business fields collected in one block on the payment step. Technical
 * identifiers, provider customer ids and amounts are never accepted here.
 */
public record FiscalDataInput(
        FiscalPersonType personType,
        String name,
        String taxId,
        String email,
        String postalCode,
        String street,
        String number,
        String complement,
        String district,
        String city,
        String state,
        String country,
        String phone) {

    public FiscalDataInput(FiscalPersonType personType, String name, String taxId, String email,
                           String postalCode, String street, String number, String complement,
                           String district, String city, String state, String country) {
        this(personType, name, taxId, email, postalCode, street, number, complement,
                district, city, state, country, null);
    }

    public FiscalAddress toAddress() {
        return new FiscalAddress(postalCode, street, number, complement, district, city, state,
                country);
    }
}
