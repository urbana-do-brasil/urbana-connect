package br.com.urbana.connect.domain.payment.model;

/**
 * The provider did not confirm removal of the superseded charge. The old
 * charge stays blocked for a person to regularize; no new payment link is
 * presented as current.
 */
public class JointChargeCancellationRequiresReviewException extends RuntimeException {
    public JointChargeCancellationRequiresReviewException(String message, Throwable cause) {
        super(message, cause);
    }
}
