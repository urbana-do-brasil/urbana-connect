package br.com.urbana.connect.application.operator;

import java.time.Instant;
import java.util.Optional;

/** Durable, retryable release job per deactivated operator account. */
public interface OperatorAccountReleaseStore {
    void startOrReset(String accountId, String actorId, Instant now);

    Optional<Job> find(String accountId);

    void recordAttempt(String accountId, Instant now);

    void recordOutcome(String accountId, Instant now, int examined, int released,
                       int skipped, boolean completed);

    record Job(String accountId, String actorId, String status, Instant requestedAt,
               Instant updatedAt, int attempts, int examined, int released, int skipped) {
        public boolean pending() {
            return "PENDING".equals(status);
        }

        public boolean completed() {
            return "COMPLETED".equals(status);
        }
    }
}
