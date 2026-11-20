package br.com.urbana.connect.domain.payment.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Server-owned request for one Asaas-hosted credit-card checkout. It contains
 * no card number, CVV, token or holder data by construction: the payer enters
 * those only on the provider page.
 */
public record HostedCardCheckoutRequest(
        String customerId,
        BigDecimal value,
        String itemName,
        String description,
        String externalReference,
        String successUrl,
        String cancelUrl,
        String expiredUrl,
        int minutesToExpire) {

    public HostedCardCheckoutRequest {
        customerId = require(customerId, "customerId");
        value = Objects.requireNonNull(value, "value");
        if (value.signum() <= 0) {
            throw new IllegalArgumentException("value must be positive");
        }
        itemName = require(itemName, "itemName");
        if (itemName.length() > 30) {
            throw new IllegalArgumentException("itemName must have at most 30 characters");
        }
        description = require(description, "description");
        if (description.length() > 150) {
            throw new IllegalArgumentException("description must have at most 150 characters");
        }
        externalReference = require(externalReference, "externalReference");
        successUrl = require(successUrl, "successUrl");
        cancelUrl = require(cancelUrl, "cancelUrl");
        expiredUrl = require(expiredUrl, "expiredUrl");
        if (minutesToExpire < 10 || minutesToExpire > 1440) {
            throw new IllegalArgumentException("minutesToExpire must be between 10 and 1440");
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
