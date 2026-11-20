package br.com.urbana.connect.domain.briefing.port.out;

import br.com.urbana.connect.domain.briefing.model.BriefingRetention;

import java.util.List;
import java.util.Optional;

/** Durable tombstone and lifecycle boundary for briefing expunge. */
public interface BriefingRetentionGateway {
    Optional<BriefingRetention> findById(String id);

    Optional<BriefingRetention> findByBriefingId(String briefingId);

    Optional<BriefingRetention> findByContractingUnitId(String contractingUnitId);

    List<BriefingRetention> findAll();

    BriefingRetention create(BriefingRetention retention);

    /**
     * Conditional update by identifier and expected version. Returns empty
     * when another operation already changed the tombstone, so disposal,
     * hold and cancellation races never overwrite each other.
     */
    Optional<BriefingRetention> update(BriefingRetention retention, long expectedVersion);
}
