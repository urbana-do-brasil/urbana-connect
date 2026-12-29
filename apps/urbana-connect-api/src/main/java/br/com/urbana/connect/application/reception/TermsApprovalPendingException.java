package br.com.urbana.connect.application.reception;

/**
 * Raised when a terms document is still an editorial draft or has no recorded
 * approval for definitive contracting. Callers must keep the customer away
 * from acceptance and payment until the responsible approval exists.
 */
public final class TermsApprovalPendingException extends IllegalStateException {
    public TermsApprovalPendingException(String message) {
        super(message);
    }
}
