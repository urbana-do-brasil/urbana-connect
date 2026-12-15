package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

import java.util.List;
import java.util.Optional;

public interface SpringDataContractingOrderRepository extends MongoRepository<ContractingOrderDocument, String> {
    Optional<ContractingOrderDocument> findFirstByConversationIdOrderByCreatedAtDescIdDesc(String conversationId);

    Optional<ContractingOrderDocument> findFirstByContactIdOrderByCreatedAtDescIdDesc(String contactId);

    List<ContractingOrderDocument> findByConversationIdOrderByCreatedAtAscIdAsc(String conversationId);

    @Query("{ 'items.contractingUnitId': ?0 }")
    List<ContractingOrderDocument> findByContractingUnitId(String contractingUnitId);
}
