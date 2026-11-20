package br.com.urbana.connect.domain.payment.model;

/** Release state owned by one unit inside a joint charge. */
public enum JointChargeItemStatus {
    PENDING_CREATION,
    AWAITING_PAYMENT,
    RELEASED,
    SUPERSEDED,
    REVIEW_REQUIRED
}
