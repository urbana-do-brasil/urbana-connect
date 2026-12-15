package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.JointCharge;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Durable boundary for itemized charges that aggregate contracting units. */
public interface JointChargeGateway {
    Optional<JointCharge> findById(String id);

    Optional<JointCharge> findByIdempotencyKey(String idempotencyKey);

    Optional<JointCharge> findCurrentByContactId(String contactId);

    /**
     * Resolves the current joint charge that belongs to a specific order scope.
     * Prefers the newest non-released current charge and keeps the legacy
     * fallback for an older current document of the same contracting units.
     */
    default Optional<JointCharge> findCurrentForOrder(String contactId, Set<String> contractingUnitIds) {
        if (contactId == null || contractingUnitIds == null || contractingUnitIds.isEmpty()) {
            return Optional.empty();
        }
        Optional<JointCharge> newest = findCurrentByContactId(contactId)
                .filter(charge -> overlaps(charge, contractingUnitIds));
        if (newest.isPresent()) {
            return newest;
        }
        return findByContactId(contactId).stream()
                .filter(JointCharge::current)
                .filter(charge -> overlaps(charge, contractingUnitIds))
                .findFirst();
    }

    private static boolean overlaps(JointCharge charge, Set<String> contractingUnitIds) {
        return charge.items().stream()
                .anyMatch(item -> contractingUnitIds.contains(item.contractingUnitId()));
    }

    Optional<JointCharge> findByProviderChargeId(String providerChargeId);

    Optional<JointCharge> findByBriefingTokenHash(String briefingTokenHash);

    List<JointCharge> findByContactId(String contactId);

    JointCharge create(JointCharge charge);

    JointCharge save(JointCharge charge);

    /** Atomic first-writer release of the current charge and every one of its units. */
    boolean markReleased(String chargeId, String providerStatus, Instant now);
}
