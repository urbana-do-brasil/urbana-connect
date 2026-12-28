package br.com.urbana.connect.domain.reception.model;

/**
 * Signals that an optimistic compare-and-set transition lost a race with a
 * concurrent conversation change. Callers must re-read the current state and
 * never overwrite the concurrent winner.
 */
public final class ConversationVersionConflictException extends IllegalStateException {
    public ConversationVersionConflictException() {
        super("reception conversation changed concurrently");
    }
}
