package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataHandoffConfirmationRepository
        extends MongoRepository<HandoffConfirmationDocument, String> {
    java.util.Optional<HandoffConfirmationDocument> findFirstByConversationIdOrderByCreatedAtDesc(String conversationId);
}
