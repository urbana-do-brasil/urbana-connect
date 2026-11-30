package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface SpringDataFiscalProfileRepository extends MongoRepository<FiscalProfileDocument, String> {
    Optional<FiscalProfileDocument> findByConversationId(String conversationId);
}
