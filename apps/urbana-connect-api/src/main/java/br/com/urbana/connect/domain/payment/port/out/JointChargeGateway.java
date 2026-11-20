package br.com.urbana.connect.domain.payment.port.out;

import br.com.urbana.connect.domain.payment.model.JointCharge;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Durable boundary for itemized charges that aggregate contracting units. */
public interface JointChargeGateway {
    Optional<JointCharge> findById(String id);

    Optional<JointCharge> findByIdempotencyKey(String idempotencyKey);

    Optional<JointCharge> findCurrentByContactId(String contactId);

    Optional<JointCharge> findByProviderChargeId(String providerChargeId);

    Optional<JointCharge> findByBriefingTokenHash(String briefingTokenHash);

    List<JointCharge> findByContactId(String contactId);

    JointCharge create(JointCharge charge);

    JointCharge save(JointCharge charge);

    /** Atomic first-writer release of the current charge and every one of its units. */
    boolean markReleased(String chargeId, String providerStatus, Instant now);
}
