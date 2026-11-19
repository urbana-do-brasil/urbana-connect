package br.com.urbana.connect.domain.reception.model;

public enum PaymentStatus {
    NOT_STARTED,
    PREPARED,
    AWAITING_PROVIDER,
    PROOF_RECEIVED,
    CONFIRMED,
    REJECTED
}
