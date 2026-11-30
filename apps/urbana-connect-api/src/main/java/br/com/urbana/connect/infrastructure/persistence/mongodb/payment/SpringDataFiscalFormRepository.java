package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface SpringDataFiscalFormRepository
        extends MongoRepository<FiscalFormRequestDocument, String> {
    Optional<FiscalFormRequestDocument> findByTokenHash(String tokenHash);
}
