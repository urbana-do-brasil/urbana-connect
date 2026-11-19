package br.com.urbana.connect.infrastructure.persistence.mongodb.funds;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataAiFundsStateRepository extends MongoRepository<AiFundsStateDocument, String> {
}
