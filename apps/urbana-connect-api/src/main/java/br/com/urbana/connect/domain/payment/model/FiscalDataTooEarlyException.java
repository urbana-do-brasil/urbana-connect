package br.com.urbana.connect.domain.payment.model;

/** Fiscal data is collected only after the applicable terms were accepted. */
public final class FiscalDataTooEarlyException extends IllegalStateException {
    public FiscalDataTooEarlyException(String message) {
        super(message);
    }
}
