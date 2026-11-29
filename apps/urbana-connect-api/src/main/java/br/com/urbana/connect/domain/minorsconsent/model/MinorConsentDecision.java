package br.com.urbana.connect.domain.minorsconsent.model;

import java.time.Instant;
import java.util.Objects;

/** Minimal evidence a charge path needs before creating a provider charge. */
public record MinorConsentDecision(
        String acceptanceId,
        String contractingUnitId,
        long orderRevision,
        long requestRevision,
        String termsVersion,
        String termsHash,
        String maskedCpf,
        Instant acceptedAt) {

    public MinorConsentDecision {
        acceptanceId = require(acceptanceId, "acceptanceId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        if (orderRevision < 0 || requestRevision < 1) {
            throw new IllegalArgumentException("consent revisions are invalid");
        }
        termsVersion = require(termsVersion, "termsVersion");
        termsHash = require(termsHash, "termsHash");
        maskedCpf = require(maskedCpf, "maskedCpf");
        acceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt");
    }

    public static MinorConsentDecision from(MinorConsentAcceptance acceptance) {
        return new MinorConsentDecision(acceptance.id(), acceptance.contractingUnitId(),
                acceptance.orderRevision(), acceptance.requestRevision(), acceptance.termsVersion(),
                acceptance.termsHash(), acceptance.cpfMasked(), acceptance.acceptedAt());
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
