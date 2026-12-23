package br.com.urbana.connect.application.operator;

public final class OperatorPanelException extends RuntimeException {
    public enum Code {
        NOT_FOUND,
        NOT_HUMAN,
        ALREADY_ASSUMED,
        NOT_ASSUMED,
        RECIPIENT_UNAVAILABLE,
        WINDOW_CLOSED,
        SEND_FAILED,
        CONFLICT
    }

    private final Code code;

    public OperatorPanelException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public OperatorPanelException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
