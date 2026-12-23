package br.com.urbana.connect.application.operator.identity;

public class OperatorAccountException extends RuntimeException {
    private final Code code;

    public OperatorAccountException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code code() {
        return code;
    }

    public enum Code {
        INVALID_INPUT,
        ORIGIN_NOT_ALLOWED,
        INVALID_PASSWORD,
        INVALID_CURRENT_PASSWORD,
        INVALID_ACCESS_CODE,
        UNAUTHORIZED,
        FORBIDDEN,
        NOT_FOUND,
        DUPLICATE_EMAIL,
        CEO_PROTECTED,
        ACCOUNT_INACTIVE,
        ACCOUNT_ALREADY_INACTIVE,
        ACCOUNT_ALREADY_ACTIVE,
        CONFLICT
    }
}
