package br.com.urbana.connect.domain.payment.model;

public final class FiscalReviewRequiredException extends PaymentProviderUnavailableException {
    public FiscalReviewRequiredException(String message) {
        super(message);
    }
}
