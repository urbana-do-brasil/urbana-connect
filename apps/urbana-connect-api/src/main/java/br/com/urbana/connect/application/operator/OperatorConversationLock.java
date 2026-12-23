package br.com.urbana.connect.application.operator;

import java.util.function.Supplier;

/**
 * Durable per-conversation lock shared by ownership release, deactivation and
 * outbound operator mutations (reservation/send). Serializes operations that
 * would otherwise race on the attendance record.
 */
public interface OperatorConversationLock {
    <T> T withLock(String conversationId, Supplier<T> action);

    default void runLocked(String conversationId, Runnable action) {
        withLock(conversationId, () -> {
            action.run();
            return null;
        });
    }

    final class BusyException extends IllegalStateException {
        public BusyException() {
            super("conversation lock busy");
        }
    }
}
