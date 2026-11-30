package br.com.urbana.connect.domain.payment.model;

/** Raised when the provider could not create a charge; no provider charge exists for the caller. */
public class PaymentProviderUnavailableException extends RuntimeException {
    public PaymentProviderUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public PaymentProviderUnavailableException(String message) {
        super(message);
    }
}
