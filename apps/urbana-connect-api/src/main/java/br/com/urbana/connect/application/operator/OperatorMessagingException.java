package br.com.urbana.connect.application.operator;

/** Domain failures of the session-authenticated operator messaging use cases. */
public final class OperatorMessagingException extends RuntimeException {
    public enum Code {
        NOT_FOUND,
        NOT_HUMAN,
        NOT_ASSUMED,
        ALREADY_ASSUMED,
        RECIPIENT_UNAVAILABLE,
        WINDOW_CLOSED,
        IDEMPOTENCY_CONFLICT,
        SEND_FAILED,
        SEND_PENDING,
        MESSAGE_PENDING,
        MESSAGE_NOT_FOUND,
        ALREADY_RESOLVED,
        CONVERSATION_BUSY
    }

    private final Code code;
    private final transient PendingMessage pending;

    public OperatorMessagingException(Code code, String message) {
        this(code, message, null, null);
    }

    public OperatorMessagingException(Code code, String message, Throwable cause) {
        this(code, message, cause, null);
    }

    private OperatorMessagingException(Code code, String message, Throwable cause, PendingMessage pending) {
        super(message, cause);
        this.code = code;
        this.pending = pending;
    }

    public static OperatorMessagingException pending(String idempotencyKey, String text) {
        return new OperatorMessagingException(Code.MESSAGE_PENDING,
                "Há uma mensagem pendente de confirmação. Concilie-a antes de novo envio manual.",
                null, new PendingMessage(idempotencyKey, text));
    }

    public PendingMessage pending() {
        return pending;
    }

    public Code code() {
        return code;
    }

    public record PendingMessage(String idempotencyKey, String text) { }
}
