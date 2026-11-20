package br.com.urbana.connect.interfaces.rest.briefing;

import br.com.urbana.connect.application.briefing.BriefingException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.LinkedHashMap;
import java.util.Map;

/** Maps the small briefing error vocabulary without leaking internal detail. */
@RestControllerAdvice(basePackages = "br.com.urbana.connect.interfaces.rest.briefing")
public class BriefingApiExceptionHandler {

    @ExceptionHandler(BriefingException.class)
    public ResponseEntity<Map<String, Object>> briefing(BriefingException failure) {
        HttpStatus status = switch (failure.code()) {
            case ACCESS_REQUIRED, PRINCIPAL_REQUIRED, RETENTION_PRINCIPAL_REQUIRED ->
                    HttpStatus.UNAUTHORIZED;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case PAYMENT_NOT_RELEASED -> HttpStatus.LOCKED;
            case VERIFICATION_UNAVAILABLE, STORAGE_UNAVAILABLE, RETENTION_INCOMPLETE ->
                    HttpStatus.SERVICE_UNAVAILABLE;
            case FORM_NOT_AVAILABLE, ATTACHMENT_LIMIT_REACHED, BRIEFING_INCOMPLETE, BRIEFING_LOCKED,
                 BRIEFING_FIELD_NOT_REQUESTED, BRIEFING_CORRECTION_NOT_AVAILABLE,
                 BRIEFING_FILE_CHANGED, REVIEW_NOT_PENDING, REVIEW_ALREADY_DECIDED,
                 RETENTION_DELIVERY_CONFLICT, RETENTION_NOT_ELIGIBLE -> HttpStatus.CONFLICT;
            case INVALID, INVALID_REVIEW, RETENTION_INVALID -> HttpStatus.BAD_REQUEST;
            case UNSUPPORTED_FILE_TYPE -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case FILE_TOO_LARGE -> HttpStatus.PAYLOAD_TOO_LARGE;
        };
        ResponseEntity.BodyBuilder response = ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff");
        if (status == HttpStatus.UNAUTHORIZED) {
            response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", failure.code() == BriefingException.Code.ACCESS_REQUIRED
                ? "WHATSAPP_VERIFICATION_REQUIRED" : failure.code().name());
        if (!failure.details().isEmpty()) {
            String detailKey = switch (failure.code()) {
                case BRIEFING_FIELD_NOT_REQUESTED -> "fields";
                case RETENTION_NOT_ELIGIBLE -> "blockingReasons";
                default -> "missingItems";
            };
            body.put(detailKey, failure.details());
        }
        return response.body(body);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> tooLarge(MaxUploadSizeExceededException failure) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .cacheControl(CacheControl.noStore())
                .body(Map.of("error", BriefingException.Code.FILE_TOO_LARGE.name()));
    }

    @ExceptionHandler({IllegalArgumentException.class, org.springframework.web.method.annotation
            .MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Map<String, Object>> invalid(RuntimeException failure) {
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(Map.of("error", BriefingException.Code.INVALID.name()));
    }
}
