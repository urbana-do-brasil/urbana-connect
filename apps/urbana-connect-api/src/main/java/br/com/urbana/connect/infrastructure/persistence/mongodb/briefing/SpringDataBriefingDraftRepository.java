package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataBriefingDraftRepository extends MongoRepository<BriefingDraftDocument, String> {
    java.util.Optional<BriefingDraftDocument> findByContractingUnitId(String contractingUnitId);
}
