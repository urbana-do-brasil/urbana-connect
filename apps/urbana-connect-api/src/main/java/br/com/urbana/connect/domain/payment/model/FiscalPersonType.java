package br.com.urbana.connect.domain.payment.model;

import java.util.Locale;

/** Fiscal person type used both by the local profile and by the Asaas customer. */
public enum FiscalPersonType {
    INDIVIDUAL("FISICA"),
    LEGAL_ENTITY("JURIDICA");

    private final String asaasValue;

    FiscalPersonType(String asaasValue) {
        this.asaasValue = asaasValue;
    }

    public String asaasValue() {
        return asaasValue;
    }

    public static FiscalPersonType from(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "PF", "FISICA", "FÍSICA", "INDIVIDUAL", "PESSOA_FISICA", "PESSOA FÍSICA" ->
                    INDIVIDUAL;
            case "PJ", "JURIDICA", "JURÍDICA", "LEGAL_ENTITY", "PESSOA_JURIDICA",
                    "PESSOA JURÍDICA" -> LEGAL_ENTITY;
            default -> throw new IllegalArgumentException(
                    "personType must be PF (pessoa física) or PJ (pessoa jurídica)");
        };
    }
}
