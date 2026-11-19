package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface SpringDataBriefingReleaseNoticeRepository
        extends MongoRepository<BriefingReleaseNoticeDocument, String> {
    Optional<BriefingReleaseNoticeDocument> findByChargeId(String chargeId);

    long countByChargeId(String chargeId);
}
