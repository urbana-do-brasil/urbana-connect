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
        String country,
        String phone) {

    public AsaasCustomerRequest(String name, String taxId, String email, String personType,
                                String postalCode, String street, String number, String complement,
                                String district, String city, String state, String country) {
        this(name, taxId, email, personType, postalCode, street, number, complement,
                district, city, state, country, null);
    }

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
        phone = normalizeBrazilianPhone(phone);
    }

    /** Returns 10 or 11 Brazilian phone digits (strips optional country code 55), or null. */
    public static String normalizeBrazilianPhone(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String digits = value.replaceAll("\\D", "");
        if (digits.startsWith("55") && (digits.length() == 12 || digits.length() == 13)) {
            digits = digits.substring(2);
        }
        return (digits.length() == 10 || digits.length() == 11) ? digits : null;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
