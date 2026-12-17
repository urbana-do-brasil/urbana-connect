package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;

import java.time.Instant;
import java.util.Optional;

/** Durable delivery state for the single customer-facing handoff confirmation. */
public interface HandoffConfirmationGateway {
    Optional<HandoffConfirmation> findById(String id);

    Optional<HandoffConfirmation> latestForConversation(String conversationId);

    HandoffConfirmation createIfAbsent(HandoffConfirmation confirmation);

    /** Atomically reserves an unclaimed, undelivered confirmation for one sender. */
    Optional<HandoffConfirmation> claimIfPending(String id, Instant now);

    /** Records channel success; the claim stays held until this write succeeds. */
    Optional<HandoffConfirmation> markSentIfClaimed(String id, Instant now);

    /** Releases only a failed channel attempt so a later webhook can retry it. */
    Optional<HandoffConfirmation> markAttemptFailedIfClaimed(String id, Instant now);
}
