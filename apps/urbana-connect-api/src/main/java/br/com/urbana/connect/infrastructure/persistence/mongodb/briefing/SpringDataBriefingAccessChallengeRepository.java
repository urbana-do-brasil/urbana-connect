package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataBriefingAccessChallengeRepository
        extends MongoRepository<BriefingAccessChallengeDocument, String> {
    java.util.Optional<BriefingAccessChallengeDocument> findByPublicRef(String publicRef);
}
