package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataPaymentEventRepository extends MongoRepository<PaymentEventDocument, String> {
}
