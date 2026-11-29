package br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface SpringDataMinorConsentRequestRepository
        extends MongoRepository<MinorConsentRequestDocument, String> {

    Optional<MinorConsentRequestDocument> findByTokenHash(String tokenHash);

    Optional<MinorConsentRequestDocument> findByContractingUnitIdAndOrderRevision(
            String contractingUnitId, long orderRevision);

    Optional<MinorConsentRequestDocument> findFirstByContractingUnitIdOrderByOrderRevisionDesc(
            String contractingUnitId);
}
