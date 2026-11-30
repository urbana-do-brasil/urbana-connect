package br.com.urbana.connect.domain.minorsconsent.model;

/** Lifecycle of one private consent request addressed to a legal guardian. */
public enum MinorConsentStatus {
    PENDING,
    ACCEPTED,
    EXPIRED,
    SUPERSEDED
}
