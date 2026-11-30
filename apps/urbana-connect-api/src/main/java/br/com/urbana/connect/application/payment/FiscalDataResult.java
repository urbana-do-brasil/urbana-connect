package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.FiscalProfile;

/** Result of the one-block fiscal collection; duplicate means idempotent replay. */
public record FiscalDataResult(FiscalProfile profile, boolean duplicate) {
}
