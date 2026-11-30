package br.com.urbana.connect.domain.minorsconsent.port.out;

import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentRequest;

import java.util.Optional;

public interface MinorConsentRequestGateway {
    Optional<MinorConsentRequest> findByTokenHash(String tokenHash);

    Optional<MinorConsentRequest> findByContractingUnitIdAndOrderRevision(String contractingUnitId,
                                                                           long orderRevision);

    Optional<MinorConsentRequest> findLatestByContractingUnitId(String contractingUnitId);

    MinorConsentRequest create(MinorConsentRequest request);

    Optional<MinorConsentRequest> update(MinorConsentRequest request, long expectedVersion);
}
