package br.com.urbana.connect.domain.minorsconsent.port.out;

import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentAcceptance;

import java.util.Optional;

public interface MinorConsentAcceptanceGateway {
    Optional<MinorConsentAcceptance> findByRequestId(String requestId);

    Optional<MinorConsentAcceptance> findByContractingUnitIdAndOrderRevision(String contractingUnitId,
                                                                              long orderRevision);

    Optional<MinorConsentAcceptance> findLatestByContractingUnitId(String contractingUnitId);

    MinorConsentAcceptance create(MinorConsentAcceptance acceptance);
}
