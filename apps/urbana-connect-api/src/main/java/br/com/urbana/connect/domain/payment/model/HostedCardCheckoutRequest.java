package br.com.urbana.connect.domain.payment.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Server-owned request for one Asaas-hosted credit-card checkout. It contains
 * no card number, CVV, token or holder data by construction: the payer enters
 * those only on the provider page.
 */
public record HostedCardCheckoutRequest(
        String customerId,
        List<Item> items,
        String externalReference,
        String successUrl,
        String cancelUrl,
        String expiredUrl,
        int minutesToExpire) {

    public HostedCardCheckoutRequest {
        customerId = require(customerId, "customerId");
        items = List.copyOf(items);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("checkout must include at least one item");
        }
        externalReference = require(externalReference, "externalReference");
        successUrl = require(successUrl, "successUrl");
        cancelUrl = require(cancelUrl, "cancelUrl");
        expiredUrl = require(expiredUrl, "expiredUrl");
        if (minutesToExpire < 10 || minutesToExpire > 1440) {
            throw new IllegalArgumentException("minutesToExpire must be between 10 and 1440");
        }
    }

    public HostedCardCheckoutRequest(String customerId, BigDecimal value, String itemName,
                                     String description, String externalReference, String successUrl,
                                     String cancelUrl, String expiredUrl, int minutesToExpire) {
        this(customerId, List.of(new Item(itemName, description, value, null)), externalReference,
                successUrl, cancelUrl, expiredUrl, minutesToExpire);
    }

    public record Item(String name, String description, BigDecimal value, String externalReference) {
        public Item {
            name = require(name, "name");
            description = require(description, "description");
            if (name.length() > 30 || description.length() > 150) {
                throw new IllegalArgumentException("checkout item exceeds the name or description limit");
            }
            if (Objects.requireNonNull(value, "value").signum() <= 0) {
                throw new IllegalArgumentException("value must be positive");
            }
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
