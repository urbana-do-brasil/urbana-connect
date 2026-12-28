package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.ReceptionConversation;

/** Safe, domain-level failures of the session-authenticated return to Urba. */
public final class OperatorConversationReturnException extends RuntimeException {
    public enum Code {
        NOT_FOUND,
        NOT_HUMAN,
        NOT_ASSUMED,
        ALREADY_ASSUMED,
        VERSION_CONFLICT,
        IDEMPOTENCY_CONFLICT,
        IDEMPOTENCY_IN_PROGRESS,
        CONFLICT,
        RESULT_UNCERTAIN
    }

    private final Code code;
    private final Long currentVersion;
    private final ReceptionConversation conversation;

    public OperatorConversationReturnException(Code code, String message) {
        this(code, message, null, null);
    }

    public OperatorConversationReturnException(Code code, String message, Long currentVersion,
                                               ReceptionConversation conversation) {
        super(message);
        this.code = code;
        this.currentVersion = currentVersion;
        this.conversation = conversation;
    }

    public Code code() {
        return code;
    }

    public Long currentVersion() {
        return currentVersion;
    }

    public ReceptionConversation conversation() {
        return conversation;
    }
}
