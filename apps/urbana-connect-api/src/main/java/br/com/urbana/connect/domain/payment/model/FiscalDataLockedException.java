package br.com.urbana.connect.domain.payment.model;

/**
 * The fiscal identity of an open order is immutable. A different identity is
 * never written over the first one; a correction requires human review.
 */
public final class FiscalDataLockedException extends IllegalStateException {
    public FiscalDataLockedException(String message) {
        super(message);
    }
}
