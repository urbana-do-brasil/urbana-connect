package br.com.urbana.connect.domain.minorsconsent.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Durable private request for the legal guardian to read the minors term and
 * record a separate acceptance. There is at most one request document per
 * contracting unit and order revision; reissuing the link rotates the token and
 * increments {@code requestRevision}, so an old token can no longer be used.
 */
public record MinorConsentRequest(
        String id,
        String tokenHash,
        String conversationId,
        String contactId,
        String contractingUnitId,
        String serviceType,
        String environmentLabel,
        long orderRevision,
        MinorConsentTerms terms,
        MinorConsentStatus status,
        long requestRevision,
        Instant expiresAt,
        Instant createdAt,
        Instant updatedAt,
        String acceptanceId,
        Instant acceptedAt,
        long version) {

    public MinorConsentRequest {
        id = require(id, "id");
        tokenHash = require(tokenHash, "tokenHash");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        serviceType = require(serviceType, "serviceType");
        environmentLabel = require(environmentLabel, "environmentLabel");
        if (orderRevision < 0) {
            throw new IllegalArgumentException("orderRevision must be non-negative");
        }
        terms = Objects.requireNonNull(terms, "terms");
        status = Objects.requireNonNull(status, "status");
        if (requestRevision < 1 || version < 0) {
            throw new IllegalArgumentException("requestRevision and version are invalid");
        }
        expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        if (status == MinorConsentStatus.ACCEPTED) {
            acceptanceId = require(acceptanceId, "acceptanceId");
            acceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt");
        } else if (acceptanceId != null || acceptedAt != null) {
            throw new IllegalArgumentException("only an accepted request can carry acceptance evidence");
        }
    }

    public static MinorConsentRequest open(String id, String tokenHash, String conversationId,
                                           String contactId, String contractingUnitId,
                                           String serviceType, String environmentLabel,
                                           long orderRevision, MinorConsentTerms terms,
                                           Instant now, Instant expiresAt) {
        return new MinorConsentRequest(id, tokenHash, conversationId, contactId, contractingUnitId,
                serviceType, environmentLabel, orderRevision, terms, MinorConsentStatus.PENDING, 1,
                expiresAt, now, now, null, null, 0);
    }

    public MinorConsentStatus effectiveStatus(Instant now) {
        Objects.requireNonNull(now, "now");
        if (status == MinorConsentStatus.PENDING && !now.isBefore(expiresAt)) {
            return MinorConsentStatus.EXPIRED;
        }
        return status;
    }

    public boolean active(Instant now) {
        return effectiveStatus(now) == MinorConsentStatus.PENDING;
    }

    /** Rotates the private locator without changing unit, order revision or terms evidence. */
    public MinorConsentRequest reissue(String nextTokenHash, MinorConsentTerms nextTerms,
                                       Instant now, Instant nextExpiresAt) {
        if (status == MinorConsentStatus.ACCEPTED) {
            throw MinorConsentException.alreadyAccepted();
        }
        return new MinorConsentRequest(id, require(nextTokenHash, "tokenHash"), conversationId, contactId,
                contractingUnitId, serviceType, environmentLabel, orderRevision,
                Objects.requireNonNull(nextTerms, "terms"), MinorConsentStatus.PENDING,
                requestRevision + 1, nextExpiresAt, createdAt, now, null, null, version + 1);
    }

    public MinorConsentRequest accept(String nextAcceptanceId, Instant now) {
        Objects.requireNonNull(now, "now");
        if (status == MinorConsentStatus.ACCEPTED) {
            return this;
        }
        if (!active(now)) {
            throw MinorConsentException.unavailable();
        }
        return new MinorConsentRequest(id, tokenHash, conversationId, contactId, contractingUnitId,
                serviceType, environmentLabel, orderRevision, terms, MinorConsentStatus.ACCEPTED,
                requestRevision, expiresAt, createdAt, now, require(nextAcceptanceId, "acceptanceId"),
                now, version + 1);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
