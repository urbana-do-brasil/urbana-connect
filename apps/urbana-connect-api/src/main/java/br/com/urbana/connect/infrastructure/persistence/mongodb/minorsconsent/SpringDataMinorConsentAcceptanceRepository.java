package br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface SpringDataMinorConsentAcceptanceRepository
        extends MongoRepository<MinorConsentAcceptanceDocument, String> {

    Optional<MinorConsentAcceptanceDocument> findByRequestId(String requestId);

    Optional<MinorConsentAcceptanceDocument> findByContractingUnitIdAndOrderRevision(
            String contractingUnitId, long orderRevision);

    Optional<MinorConsentAcceptanceDocument> findFirstByContractingUnitIdOrderByAcceptedAtDesc(
            String contractingUnitId);
}
