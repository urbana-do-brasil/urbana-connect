package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

import java.util.List;
import java.util.Optional;

public interface SpringDataJointChargeRepository extends MongoRepository<JointChargeDocument, String> {
    Optional<JointChargeDocument> findByIdempotencyKey(String idempotencyKey);

    Optional<JointChargeDocument> findFirstByContactIdAndCurrentTrue(String contactId);

    Optional<JointChargeDocument> findFirstByProviderChargeId(String providerChargeId);

    @Query("{ 'items.briefingTokenHash': ?0 }")
    Optional<JointChargeDocument> findFirstByItemsBriefingTokenHash(String briefingTokenHash);

    List<JointChargeDocument> findByContactIdOrderByCreatedAtDesc(String contactId);
}
