package br.com.urbana.connect.application.briefing;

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
        PRINCIPAL_REQUIRED
    }

    private final Code code;

    public BriefingException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public BriefingException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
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
}
