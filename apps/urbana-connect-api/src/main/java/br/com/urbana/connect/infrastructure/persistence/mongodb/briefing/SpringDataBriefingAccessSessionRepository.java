package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataBriefingAccessSessionRepository
        extends MongoRepository<BriefingAccessSessionDocument, String> {
    java.util.Optional<BriefingAccessSessionDocument> findByChargeIdAndBrowserHash(String chargeId,
                                                                                   String browserHash);
}
