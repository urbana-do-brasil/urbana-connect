package br.com.urbana.connect.domain.payment.model;

import java.util.Locale;
import java.util.Set;

/**
 * Fiscal address of the service taker. It is deliberately independent from the
 * environment address: the invoice taker is whoever pays, not where the
 * decoration happens.
 */
public record FiscalAddress(
        String postalCode,
        String street,
        String number,
        String complement,
        String district,
        String city,
        String state,
        String country) {

    private static final Set<String> BRAZILIAN_STATES = Set.of(
            "AC", "AL", "AP", "AM", "BA", "CE", "DF", "ES", "GO", "MA", "MT", "MS", "MG", "PA",
            "PB", "PR", "PE", "PI", "RJ", "RN", "RS", "RO", "RR", "SC", "SP", "SE", "TO");

    public FiscalAddress {
        postalCode = digits(postalCode, "postalCode");
        if (postalCode.length() != 8) {
            throw new IllegalArgumentException("postalCode must contain exactly 8 digits");
        }
        street = require(street, "street");
        number = require(number, "number");
        complement = optional(complement);
        district = require(district, "district");
        city = require(city, "city");
        state = require(state, "state").toUpperCase(Locale.ROOT);
        if (!BRAZILIAN_STATES.contains(state)) {
            throw new IllegalArgumentException("state must be a valid Brazilian UF");
        }
        country = country == null || country.isBlank() ? "Brasil" : country.trim();
    }

    private static String digits(String value, String field) {
        String digits = require(value, field).replaceAll("\\D", "");
        if (digits.isBlank()) {
            throw new IllegalArgumentException(field + " must contain digits");
        }
        return digits;
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
