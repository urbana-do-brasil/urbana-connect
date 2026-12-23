package br.com.urbana.connect.domain.conversation.port.out;

/**
 * Signals that the channel definitively refused a message before accepting
 * it. Any other failure from the adapter is treated as an uncertain outcome
 * and never retried automatically.
 */
public class ProviderMessageRejectedException extends RuntimeException {
    public ProviderMessageRejectedException(String message) {
        super(message);
    }

    public ProviderMessageRejectedException(String message, Throwable cause) {
        super(message, cause);
    }
}
