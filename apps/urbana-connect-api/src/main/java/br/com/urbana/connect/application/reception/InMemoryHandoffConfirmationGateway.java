package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;

/** Isolated-test fallback; production wiring uses the Mongo gateway. */
public final class InMemoryHandoffConfirmationGateway implements HandoffConfirmationGateway {
    private final ConcurrentMap<String, HandoffConfirmation> values = new ConcurrentHashMap<>();

    @Override
    public Optional<HandoffConfirmation> findById(String id) {
        return Optional.ofNullable(values.get(id));
    }

    @Override
    public Optional<HandoffConfirmation> latestForConversation(String conversationId) {
        return values.values().stream().filter(value -> value.conversationId().equals(conversationId))
                .max(java.util.Comparator.comparing(HandoffConfirmation::createdAt));
    }

    @Override
    public HandoffConfirmation createIfAbsent(HandoffConfirmation confirmation) {
        return values.computeIfAbsent(confirmation.id(), ignored -> confirmation);
    }

    @Override
    public Optional<HandoffConfirmation> claimIfPending(String id, Instant now) {
        AtomicReference<HandoffConfirmation> claimed = new AtomicReference<>();
        values.computeIfPresent(id, (ignored, current) -> {
            if (current.delivered() || current.claimed()) {
                return current;
            }
            HandoffConfirmation reserved = current.claim(now);
            claimed.set(reserved);
            return reserved;
        });
        return Optional.ofNullable(claimed.get());
    }

    @Override
    public Optional<HandoffConfirmation> markSentIfClaimed(String id, Instant now) {
        AtomicReference<HandoffConfirmation> updated = new AtomicReference<>();
        values.computeIfPresent(id, (ignored, current) -> {
            if (current.delivered()) {
                updated.set(current);
                return current;
            }
            if (!current.claimed()) {
                return current;
            }
            HandoffConfirmation sent = current.sent(now);
            updated.set(sent);
            return sent;
        });
        return Optional.ofNullable(updated.get());
    }

    @Override
    public Optional<HandoffConfirmation> markAttemptFailedIfClaimed(String id, Instant now) {
        AtomicReference<HandoffConfirmation> updated = new AtomicReference<>();
        values.computeIfPresent(id, (ignored, current) -> {
            if (current.delivered() || !current.claimed()) {
                return current;
            }
            HandoffConfirmation failed = current.attemptFailed(now);
            updated.set(failed);
            return failed;
        });
        return Optional.ofNullable(updated.get());
    }
}
