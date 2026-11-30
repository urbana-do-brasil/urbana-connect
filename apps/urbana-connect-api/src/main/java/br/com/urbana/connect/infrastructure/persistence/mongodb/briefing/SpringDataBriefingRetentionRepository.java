package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface SpringDataBriefingRetentionRepository
        extends MongoRepository<BriefingRetentionDocument, String> {

    Optional<BriefingRetentionDocument> findByBriefingId(String briefingId);

    Optional<BriefingRetentionDocument> findByContractingUnitId(String contractingUnitId);

    List<BriefingRetentionDocument> findAllByOrderByUpdatedAtDesc();
}
