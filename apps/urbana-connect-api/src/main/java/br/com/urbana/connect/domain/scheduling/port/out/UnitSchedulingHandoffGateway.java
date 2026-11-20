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

    List<UnitSchedulingHandoff> findQueued();

    Optional<UnitSchedulingHandoff> markSent(String id, long expectedVersion, Instant now);

    Optional<UnitSchedulingHandoff> markHandoffReady(String id, long expectedVersion, Instant now);

    Optional<UnitSchedulingHandoff> recordBlocked(String id, long expectedVersion, String reason, Instant now);

    record InsertResult(UnitSchedulingHandoff handoff, boolean created) {
    }
}
