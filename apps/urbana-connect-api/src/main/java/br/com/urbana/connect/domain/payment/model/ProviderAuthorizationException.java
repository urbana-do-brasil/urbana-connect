package br.com.urbana.connect.domain.payment.model;

public final class ProviderAuthorizationException extends PaymentProviderUnavailableException {
    public ProviderAuthorizationException(String message) {
        super(message);
    }
}
