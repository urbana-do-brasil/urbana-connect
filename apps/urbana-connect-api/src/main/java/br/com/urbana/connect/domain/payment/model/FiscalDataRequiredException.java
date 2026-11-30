package br.com.urbana.connect.domain.payment.model;

/** The payment flow cannot create a charge before the fiscal profile is recorded. */
public final class FiscalDataRequiredException extends IllegalStateException {
    public FiscalDataRequiredException(String message) {
        super(message);
    }
}
