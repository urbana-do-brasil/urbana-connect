package br.com.urbana.connect.application.operator;

import java.util.Optional;

/** Durable idempotency ledger for operator return-to-Urba attempts. */
public interface OperatorConversationReturnStore {
    Optional<OperatorConversationReturnRecord> find(String keyHash);

    /** Atomically inserts the reservation; returns false when the key already exists. */
    boolean reserve(OperatorConversationReturnRecord record);

    /** Completes a still-reserved key with the final outcome of the single attempt. */
    OperatorConversationReturnRecord complete(String keyHash,
                                              OperatorConversationReturnRecord completed);
}
