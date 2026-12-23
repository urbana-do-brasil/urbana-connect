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

    public OperatorMessagingException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public OperatorMessagingException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
