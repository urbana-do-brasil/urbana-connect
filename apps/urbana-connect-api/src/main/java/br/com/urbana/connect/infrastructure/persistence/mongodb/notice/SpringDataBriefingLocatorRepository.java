package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataBriefingLocatorRepository
        extends MongoRepository<BriefingLocatorDocument, String> {
}
