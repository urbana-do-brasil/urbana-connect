package br.com.urbana.connect.domain.payment.model;

/**
 * A revised joint summary must be accepted again for every unit before a new
 * charge can replace the previous one.
 */
public class FreshAcceptanceRequiredException extends IllegalArgumentException {
    public FreshAcceptanceRequiredException(String message) {
        super(message);
    }
}
