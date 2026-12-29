package br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface SpringDataUnitSchedulingHandoffRepository
        extends MongoRepository<UnitSchedulingHandoffDocument, String> {

    Optional<UnitSchedulingHandoffDocument> findByBriefingRevisionKey(String briefingRevisionKey);

    List<UnitSchedulingHandoffDocument> findByArchitectIdOrderByQueuedAtAscIdAsc(String architectId);

    List<UnitSchedulingHandoffDocument> findByContactIdOrderByQueuedAtAscIdAsc(String contactId);

    List<UnitSchedulingHandoffDocument> findByStatusOrderByQueuedAtAscIdAsc(String status);

    List<UnitSchedulingHandoffDocument> findByStatusOrderBySentAtAscIdAsc(String status);
}
