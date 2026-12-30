package br.com.urbana.connect.domain.scheduling.port.out;

import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Durable unit-scoped scheduling handoffs. Conditional updates keep a repeated
 * approval or a concurrent dispatch from sending the same link twice.
 */
public interface UnitSchedulingHandoffGateway {

    InsertResult insertIfAbsent(UnitSchedulingHandoff handoff);

    Optional<UnitSchedulingHandoff> findById(String id);

    Optional<UnitSchedulingHandoff> findByBriefingRevision(String briefingId, long briefingRevision);

    List<UnitSchedulingHandoff> findByArchitectId(String architectId);

    default List<UnitSchedulingHandoff> findByContactId(String contactId) {
        return List.of();
    }

    List<UnitSchedulingHandoff> findQueued();

    default List<UnitSchedulingHandoff> findSent() {
        return List.of();
    }

    /**
     * One atomic transition after the provider accepted the message. It records
     * the accepted time and the ready time together, so a crash cannot leave a
     * queued handoff with a sent notice and no recovery path.
     */
    default Optional<UnitSchedulingHandoff> markHandoffAccepted(String id, long expectedVersion,
                                                                Instant now) {
        return markSent(id, expectedVersion, now)
                .flatMap(sent -> markHandoffReady(sent.id(), sent.version(), now));
    }

    Optional<UnitSchedulingHandoff> markSent(String id, long expectedVersion, Instant now);

    Optional<UnitSchedulingHandoff> markHandoffReady(String id, long expectedVersion, Instant now);

    Optional<UnitSchedulingHandoff> recordBlocked(String id, long expectedVersion, String reason, Instant now);

    record InsertResult(UnitSchedulingHandoff handoff, boolean created) {
    }
}
