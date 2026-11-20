package br.com.urbana.connect.application.briefing;

import java.util.List;

/** One small exception vocabulary shared by the customer and architect APIs. */
public class BriefingException extends RuntimeException {
    public enum Code {
        ACCESS_REQUIRED,
        NOT_FOUND,
        PAYMENT_NOT_RELEASED,
        VERIFICATION_UNAVAILABLE,
        FORM_NOT_AVAILABLE,
        INVALID,
        UNSUPPORTED_FILE_TYPE,
        FILE_TOO_LARGE,
        ATTACHMENT_LIMIT_REACHED,
        STORAGE_UNAVAILABLE,
        PRINCIPAL_REQUIRED,
        BRIEFING_INCOMPLETE,
        BRIEFING_LOCKED,
        BRIEFING_FIELD_NOT_REQUESTED,
        BRIEFING_CORRECTION_NOT_AVAILABLE,
        BRIEFING_FILE_CHANGED,
        REVIEW_NOT_PENDING,
        REVIEW_ALREADY_DECIDED,
        INVALID_REVIEW,
        RETENTION_PRINCIPAL_REQUIRED,
        RETENTION_INVALID,
        RETENTION_DELIVERY_CONFLICT,
        RETENTION_NOT_ELIGIBLE,
        RETENTION_INCOMPLETE
    }

    private final Code code;
    private final List<String> details;

    public BriefingException(Code code, String message) {
        this(code, message, List.of(), null);
    }

    public BriefingException(Code code, String message, Throwable cause) {
        this(code, message, List.of(), cause);
    }

    public BriefingException(Code code, String message, List<String> details, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.details = details == null ? List.of() : List.copyOf(details);
    }

    public Code code() {
        return code;
    }

    public List<String> details() {
        return details;
    }

    public static BriefingException accessRequired() {
        return new BriefingException(Code.ACCESS_REQUIRED,
                "WhatsApp verification is required for this browser");
    }

    public static BriefingException notFound() {
        return new BriefingException(Code.NOT_FOUND, "Briefing was not found");
    }

    public static BriefingException paymentNotReleased() {
        return new BriefingException(Code.PAYMENT_NOT_RELEASED,
                "The briefing is not released until the full payment is approved");
    }

    public static BriefingException verificationUnavailable() {
        return new BriefingException(Code.VERIFICATION_UNAVAILABLE,
                "WhatsApp verification is temporarily unavailable");
    }

    public static BriefingException formNotAvailable() {
        return new BriefingException(Code.FORM_NOT_AVAILABLE,
                "This service does not have an approved briefing form in this slice");
    }

    public static BriefingException invalid(String message) {
        return new BriefingException(Code.INVALID, message);
    }

    public static BriefingException unsupportedFileType() {
        return new BriefingException(Code.UNSUPPORTED_FILE_TYPE, "Unsupported file type");
    }

    public static BriefingException fileTooLarge() {
        return new BriefingException(Code.FILE_TOO_LARGE, "File exceeds the allowed size");
    }

    public static BriefingException attachmentLimit() {
        return new BriefingException(Code.ATTACHMENT_LIMIT_REACHED, "Attachment limit reached");
    }

    public static BriefingException storageUnavailable() {
        return new BriefingException(Code.STORAGE_UNAVAILABLE, "Private attachment storage is unavailable");
    }

    public static BriefingException principalRequired() {
        return new BriefingException(Code.PRINCIPAL_REQUIRED, "A briefing architect principal is required");
    }

    public static BriefingException incomplete(List<String> missingItems) {
        return new BriefingException(Code.BRIEFING_INCOMPLETE,
                "Required briefing materials are missing", missingItems, null);
    }

    public static BriefingException locked() {
        return new BriefingException(Code.BRIEFING_LOCKED,
                "The briefing is locked while it is under review or already reviewed");
    }

    /** A correction may only touch fields the architect explicitly released. */
    public static BriefingException fieldNotRequested(List<String> fields) {
        return new BriefingException(Code.BRIEFING_FIELD_NOT_REQUESTED,
                "Only the fields requested by the architect can be changed", fields, null);
    }

    /** Legacy free-text guidance did not name any safely editable field. */
    public static BriefingException correctionUnavailable() {
        return new BriefingException(Code.BRIEFING_CORRECTION_NOT_AVAILABLE,
                "The correction cannot be edited because no field was explicitly released");
    }

    /** The identified attachment slot changed since the customer read it. */
    public static BriefingException fileChanged() {
        return new BriefingException(Code.BRIEFING_FILE_CHANGED,
                "The attachment changed; reload the briefing before replacing it");
    }

    public static BriefingException reviewNotPending() {
        return new BriefingException(Code.REVIEW_NOT_PENDING,
                "The briefing is not waiting for review");
    }

    public static BriefingException reviewAlreadyDecided() {
        return new BriefingException(Code.REVIEW_ALREADY_DECIDED,
                "The briefing already has a human review decision");
    }

    public static BriefingException invalidReview(String message) {
        return new BriefingException(Code.INVALID_REVIEW, message);
    }

    public static BriefingException retentionPrincipalRequired() {
        return new BriefingException(Code.RETENTION_PRINCIPAL_REQUIRED,
                "A retention operations principal is required");
    }

    public static BriefingException retentionInvalid(String message) {
        return new BriefingException(Code.RETENTION_INVALID, message);
    }

    public static BriefingException retentionDeliveryConflict() {
        return new BriefingException(Code.RETENTION_DELIVERY_CONFLICT,
                "A different actual delivery date is already recorded");
    }

    public static BriefingException retentionNotEligible(List<String> reasons) {
        return new BriefingException(Code.RETENTION_NOT_ELIGIBLE,
                "The briefing retention operation is not eligible", reasons, null);
    }

    public static BriefingException retentionIncomplete(String message, Throwable cause) {
        return new BriefingException(Code.RETENTION_INCOMPLETE, message, cause);
    }
}
