package br.com.urbana.connect.domain.payment.model;

public enum PaymentChargeStatus {
    PENDING_CREATION,
    AWAITING_PAYMENT,
    RELEASED,
    CREATION_FAILED,
    SUPERSEDED,
    PAID_ON_SUPERSEDED,
    PAID_REVIEW_REQUIRED
}
