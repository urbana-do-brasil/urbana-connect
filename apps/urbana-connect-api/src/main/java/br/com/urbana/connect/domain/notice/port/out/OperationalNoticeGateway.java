package br.com.urbana.connect.domain.notice.port.out;

import br.com.urbana.connect.domain.notice.model.OperationalNotice;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Durable outbox with conditional claims. A claim always precedes the provider
 * call; an uncertain send stays UNKNOWN until an operator resolves it.
 */
public interface OperationalNoticeGateway {

    InsertResult insertIfAbsent(OperationalNotice notice);

    Optional<OperationalNotice> findById(String id);

    List<OperationalNotice> findPending();

    /**
     * Open notices for one exact charge and unit. SENDING/UNKNOWN are
     * intentionally excluded because their provider outcome cannot be
     * cancelled locally.
     */
    default List<OperationalNotice> findOpenByChargeAndUnit(String chargeId,
                                                            String contractingUnitId) {
        return List.of();
    }

    List<OperationalNotice> findClaimedExpired(Instant now);

    List<OperationalNotice> findSendingOlderThan(Instant cutoff);

    Optional<OperationalNotice> claim(String id, long expectedVersion, String claimId,
                                      Instant now, Instant leaseUntil);

    Optional<OperationalNotice> markSending(String id, String claimId,
                                            String deliveryMode, Instant now);

    Optional<OperationalNotice> markSent(String id, String claimId, String providerMessageId,
                                         Instant now);

    Optional<OperationalNotice> markRejected(String id, String claimId, String failureCode,
                                             Instant now);

    Optional<OperationalNotice> markUnknown(String id, String claimId, String failureCode,
                                            Instant now);

    /** Keeps a pending notice in the queue with a machine-readable wait reason. */
    Optional<OperationalNotice> suppress(String id, long expectedVersion, String reason, Instant now);

    /** Abandons a claim before any provider call, returning it to PENDING. */
    Optional<OperationalNotice> abandonClaim(String id, String claimId, String reason, Instant now);

    Optional<OperationalNotice> cancel(String id, long expectedVersion, String reason, Instant now);

    Optional<OperationalNotice> releaseExpiredClaim(String id, Instant now);

    Optional<OperationalNotice> expireUncertainSending(String id, Instant now);

    Optional<OperationalNotice> resolveUnknown(String id, long expectedVersion,
                                               boolean accepted, String reference, Instant now);

    /**
     * Reopens only an approval notice cancelled by the old notice-consent
     * rule. Other cancellations stay terminal and untouched.
     */
    default Optional<OperationalNotice> rearmCancelledBriefingApproval(String id, long expectedVersion,
                                                                       Instant now) {
        return Optional.empty();
    }

    record InsertResult(OperationalNotice notice, boolean created) {
    }
}
