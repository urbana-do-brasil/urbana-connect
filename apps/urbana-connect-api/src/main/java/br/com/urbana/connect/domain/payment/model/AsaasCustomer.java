package br.com.urbana.connect.domain.payment.model;

/** Minimal Asaas customer identity reused across charges of the same order. */
public record AsaasCustomer(String customerId, String name, String taxId) {
    public AsaasCustomer {
        customerId = require(customerId, "customerId");
        name = require(name, "name");
        taxId = require(taxId, "taxId");
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
