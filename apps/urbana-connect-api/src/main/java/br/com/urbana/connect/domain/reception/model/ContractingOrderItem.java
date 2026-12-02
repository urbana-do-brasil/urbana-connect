package br.com.urbana.connect.domain.reception.model;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

/**
 * One service/environment pair of an open contracting order. The price is the
 * catalog price captured when the pair entered the order. Acceptance evidence
 * is per item and becomes stale whenever the order composition or price
 * changes.
 */
public record ContractingOrderItem(
        String itemId,
        String serviceType,
        String serviceName,
        String environmentLabel,
        String environmentSourceMessageId,
        String contractingUnitId,
        BigDecimal amount,
        Instant addedAt,
        Instant updatedAt,
        Instant acceptanceRequiredSince,
        String termsPresentationId,
        String termsResource,
        Instant acceptedAt) {

    public ContractingOrderItem {
        itemId = require(itemId, "itemId");
        serviceType = require(serviceType, "serviceType");
        serviceName = require(serviceName, "serviceName");
        environmentLabel = require(environmentLabel, "environmentLabel");
        environmentSourceMessageId = require(environmentSourceMessageId, "environmentSourceMessageId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        amount = Objects.requireNonNull(amount, "amount");
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        addedAt = Objects.requireNonNull(addedAt, "addedAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        acceptanceRequiredSince = Objects.requireNonNull(acceptanceRequiredSince,
                "acceptanceRequiredSince");
        if ((termsPresentationId == null) != (acceptedAt == null)) {
            throw new IllegalArgumentException("terms presentation and acceptance time must be provided together");
        }
        if ((termsPresentationId == null) != (termsResource == null)) {
            throw new IllegalArgumentException("terms presentation and resource must be provided together");
        }
        if (acceptedAt != null && acceptedAt.isBefore(acceptanceRequiredSince)) {
            throw new IllegalArgumentException("acceptance cannot precede the required acceptance time");
        }
    }

    public boolean accepted() {
        return termsPresentationId != null && acceptedAt != null;
    }

    public boolean matchesEnvironment(String label) {
        return label != null && normalizeEnvironment(environmentLabel).equals(normalizeEnvironment(label));
    }

    private static String normalizeEnvironment(String label) {
        return Normalizer.normalize(label, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toUpperCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
    }

    public ContractingOrderItem invalidate(Instant now) {
        return new ContractingOrderItem(itemId, serviceType, serviceName, environmentLabel,
                environmentSourceMessageId, contractingUnitId, amount, addedAt, now, now, null, null, null);
    }

    public ContractingOrderItem withComposition(String nextServiceType, String nextServiceName,
                                                String nextEnvironmentLabel,
                                                String nextEnvironmentSourceMessageId,
                                                String nextContractingUnitId, BigDecimal nextAmount,
                                                Instant now) {
        return new ContractingOrderItem(itemId, nextServiceType, nextServiceName,
                nextEnvironmentLabel, nextEnvironmentSourceMessageId, nextContractingUnitId,
                nextAmount, addedAt, now, now, null, null, null);
    }

    public ContractingOrderItem reprice(BigDecimal nextAmount, Instant now) {
        if (amount.compareTo(nextAmount) == 0) {
            return this;
        }
        return new ContractingOrderItem(itemId, serviceType, serviceName, environmentLabel,
                environmentSourceMessageId, contractingUnitId, nextAmount.setScale(2),
                addedAt, now, now, null, null, null);
    }

    public ContractingOrderItem accept(String presentationId, String resource, Instant acceptedAt,
                                       Instant now) {
        String checkedPresentation = require(presentationId, "termsPresentationId");
        String checkedResource = require(resource, "termsResource");
        Instant checkedAcceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt");
        if (checkedAcceptedAt.isBefore(acceptanceRequiredSince)) {
            throw new IllegalArgumentException(
                    "acceptance evidence is older than the current order composition");
        }
        return new ContractingOrderItem(itemId, serviceType, serviceName, environmentLabel,
                environmentSourceMessageId, contractingUnitId, amount, addedAt,
                Objects.requireNonNull(now, "now"), acceptanceRequiredSince, checkedPresentation,
                checkedResource, checkedAcceptedAt);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
