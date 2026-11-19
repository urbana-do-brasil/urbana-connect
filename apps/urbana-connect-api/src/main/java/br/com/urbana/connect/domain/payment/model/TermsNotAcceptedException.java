package br.com.urbana.connect.domain.payment.model;

/** Terms were not accepted for the current unit, so a charge must never be requested. */
public class TermsNotAcceptedException extends IllegalArgumentException {
    public TermsNotAcceptedException(String message) {
        super(message);
    }
}
