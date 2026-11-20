package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.Instant;
import java.util.List;

public interface SpringDataOperationalNoticeRepository
        extends MongoRepository<OperationalNoticeDocument, String> {

    List<OperationalNoticeDocument> findByStatusOrderByCreatedAtAscIdAsc(String status);

    List<OperationalNoticeDocument> findByChargeIdAndContractingUnitIdAndStatusInOrderByCreatedAtAscIdAsc(
            String chargeId, String contractingUnitId, List<String> statuses);

    List<OperationalNoticeDocument> findByStatusAndClaimExpiresAtLessThanEqualOrderByCreatedAtAscIdAsc(
            String status, Instant now);

    List<OperationalNoticeDocument> findByStatusAndLastAttemptAtLessThanEqualOrderByCreatedAtAscIdAsc(
            String status, Instant cutoff);
}
