package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface SpringDataPaymentChargeRepository extends MongoRepository<PaymentChargeDocument, String> {
    Optional<PaymentChargeDocument> findByIdempotencyKey(String idempotencyKey);

    Optional<PaymentChargeDocument> findFirstByContractingUnitIdAndCurrentTrue(String contractingUnitId);

    Optional<PaymentChargeDocument> findByProviderChargeId(String providerChargeId);

    Optional<PaymentChargeDocument> findByBriefingTokenHash(String briefingTokenHash);

    java.util.List<PaymentChargeDocument> findByConversationId(String conversationId);
}
