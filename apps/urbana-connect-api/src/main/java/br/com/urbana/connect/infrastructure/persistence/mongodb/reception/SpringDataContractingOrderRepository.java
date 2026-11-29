package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface SpringDataContractingOrderRepository extends MongoRepository<ContractingOrderDocument, String> {
    Optional<ContractingOrderDocument> findByConversationId(String conversationId);

    Optional<ContractingOrderDocument> findByContactId(String contactId);
}
