package br.com.urbana.connect.domain.operator.port.out;

import br.com.urbana.connect.domain.operator.model.OperatorMessageOperation;
import br.com.urbana.connect.domain.operator.model.OperatorMessageOperationState;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Durable store for operator message idempotency reservations. */
public interface OperatorMessageOperationGateway {
    Optional<OperatorMessageOperation> findByIdempotencyKey(String idempotencyKey);

    /** Inserts only when the key does not exist yet; false means a key conflict. */
    boolean insertIfAbsent(OperatorMessageOperation operation);

    /**
     * Atomically moves the operation from one of the expected states to the
     * target state. An empty result means another caller changed it first.
     */
    Optional<OperatorMessageOperation> transition(String idempotencyKey,
                                                   Set<OperatorMessageOperationState> expectedStates,
                                                   OperatorMessageOperationState targetState,
                                                   String failureCode,
                                                   Instant attemptedAt,
                                                   Instant completedAt,
                                                   Instant reconciledAt,
                                                   Instant updatedAt);

    List<OperatorMessageOperation> findOpenByConversationId(String conversationId);
}
