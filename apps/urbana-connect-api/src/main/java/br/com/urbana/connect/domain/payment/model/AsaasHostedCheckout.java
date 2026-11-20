package br.com.urbana.connect.domain.payment.model;

/** Provider-created hosted checkout. The checkout id is the authoritative association key. */
public record AsaasHostedCheckout(
        String checkoutId,
        String providerStatus,
        String checkoutUrl,
        String externalReference) {

    public AsaasHostedCheckout {
        checkoutId = require(checkoutId, "checkoutId");
        checkoutUrl = require(checkoutUrl, "checkoutUrl");
        externalReference = require(externalReference, "externalReference");
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
