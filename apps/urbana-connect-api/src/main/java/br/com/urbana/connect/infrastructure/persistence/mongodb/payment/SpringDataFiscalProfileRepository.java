package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import org.springframework.data.mongodb.repository.MongoRepository;

import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.Update;

import java.util.List;
import java.util.Optional;

public interface SpringDataFiscalProfileRepository extends MongoRepository<FiscalProfileDocument, String> {
    Optional<FiscalProfileDocument> findByIdAndReviewPendingTrue(String id);

    boolean existsByIdAndReviewPendingTrue(String id);

    boolean existsByIdAndReviewedAtNotNull(String id);

    Optional<FiscalProfileDocument> findByIdAndReviewedAtNotNull(String id);

    List<FiscalProfileDocument> findByReviewPendingTrueOrderByCreatedAtAsc();

    @Query("{'_id': ?0, 'asaasCustomerId': null}")
    @Update("{'$set': {'reviewPending': true}}")
    long flagReview(String id);

    @Query("{'_id': ?0, 'asaasCustomerId': ?1, 'reviewedAt': null}")
    @Update("{'$set': {'asaasCustomerId': null, 'reviewPending': true, 'updatedAt': ?2}}")
    long reopenReview(String id, String expectedCustomerId, java.time.Instant now);

    @Query("{'_id': ?0}")
    @Update("{'$set': {'phone': ?1, 'updatedAt': ?2}}")
    long updatePhone(String id, String phone, java.time.Instant now);

    @Query("{'_id': ?0, 'asaasCustomerId': null, 'reviewPending': true}")
    @Update("{'$set': {'asaasCustomerId': ?1, 'reviewPending': false, 'updatedAt': ?2, 'reviewedAt': ?2}}")
    long release(String id, String customerId, java.time.Instant now);

    @Query("{'_id': ?0, 'asaasCustomerId': null, 'reviewPending': {'$ne': true}}")
    @Update("{'$set': {'asaasCustomerId': ?1, 'updatedAt': ?2}}")
    long link(String id, String customerId, java.time.Instant now);

    Optional<FiscalProfileDocument> findByConversationId(String conversationId);
}
