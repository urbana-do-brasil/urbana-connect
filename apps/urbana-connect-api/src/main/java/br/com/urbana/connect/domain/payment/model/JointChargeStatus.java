package br.com.urbana.connect.domain.payment.model;

/** Lifecycle of one itemized charge that may aggregate several units. */
public enum JointChargeStatus {
    PENDING_CREATION,
    AWAITING_PAYMENT,
    RELEASED,
    CREATION_FAILED,
    SUPERSEDED,
    PAID_ON_SUPERSEDED,
    REVIEW_REQUIRED
}
