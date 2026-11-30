package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;

import java.util.Optional;

/** Durable private link storage; only the token hash is persisted. */
public interface FiscalFormGateway {
    FiscalFormRequest save(FiscalFormRequest request);

    Optional<FiscalFormRequest> findByTokenHash(String tokenHash);

    FiscalFormRequest markUsed(FiscalFormRequest request);
}
