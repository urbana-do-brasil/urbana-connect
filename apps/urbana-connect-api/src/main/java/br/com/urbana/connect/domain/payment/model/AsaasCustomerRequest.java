package br.com.urbana.connect.domain.payment.model;

/** Provider-neutral fiscal identity sent to the Asaas customer registry. */
public record AsaasCustomerRequest(
        String name,
        String taxId,
        String email,
        String personType,
        String postalCode,
        String street,
        String number,
        String complement,
        String district,
        String city,
        String state,
        String country) {

    public AsaasCustomerRequest {
        name = require(name, "name");
        taxId = require(taxId, "taxId");
        email = require(email, "email");
        personType = require(personType, "personType");
        postalCode = require(postalCode, "postalCode");
        street = require(street, "street");
        number = require(number, "number");
        district = require(district, "district");
        city = require(city, "city");
        state = require(state, "state");
        country = require(country, "country");
        complement = complement == null || complement.isBlank() ? null : complement.trim();
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
