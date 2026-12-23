package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.identity.OperatorAccountException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

final class OperatorHttpErrors {
    private OperatorHttpErrors() {
    }

    static ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Map.of("error", code));
    }

    static ResponseEntity<Map<String, String>> rejected(OperatorAccountException failure) {
        return switch (failure.code()) {
            case INVALID_INPUT -> error(HttpStatus.BAD_REQUEST, "invalid_request");
            case ORIGIN_NOT_ALLOWED -> error(HttpStatus.FORBIDDEN, "origin_not_allowed");
            case INVALID_PASSWORD -> error(HttpStatus.BAD_REQUEST, "invalid_password");
            case INVALID_CURRENT_PASSWORD -> error(HttpStatus.BAD_REQUEST, "invalid_current_password");
            case INVALID_ACCESS_CODE -> error(HttpStatus.UNAUTHORIZED, "invalid_access_code");
            case UNAUTHORIZED -> error(HttpStatus.UNAUTHORIZED, "session_required");
            case FORBIDDEN -> error(HttpStatus.FORBIDDEN, "forbidden");
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "account_not_found");
            case DUPLICATE_EMAIL -> error(HttpStatus.CONFLICT, "email_in_use");
            case CEO_PROTECTED -> error(HttpStatus.CONFLICT, "ceo_protected");
            case ACCOUNT_INACTIVE -> error(HttpStatus.CONFLICT, "account_inactive");
            case ACCOUNT_ALREADY_INACTIVE -> error(HttpStatus.CONFLICT, "account_already_inactive");
            case ACCOUNT_ALREADY_ACTIVE -> error(HttpStatus.CONFLICT, "account_already_active");
            case CONFLICT -> error(HttpStatus.CONFLICT, "conflict");
        };
    }
}
