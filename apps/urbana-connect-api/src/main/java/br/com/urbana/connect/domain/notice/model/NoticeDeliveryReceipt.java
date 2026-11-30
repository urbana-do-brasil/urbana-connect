package br.com.urbana.connect.domain.notice.model;

/**
 * Provider response. ACCEPTED means the transport took responsibility for the
 * message. UNKNOWN is an honest uncertain outcome and forbids a blind resend.
 */
public record NoticeDeliveryReceipt(NoticeDeliveryOutcome outcome,
                                    String providerMessageId,
                                    String failureCode) {

    public NoticeDeliveryReceipt {
        if (outcome == null) {
            throw new IllegalArgumentException("outcome is required");
        }
        if (outcome == NoticeDeliveryOutcome.ACCEPTED
                && failureCode != null && !failureCode.isBlank()) {
            throw new IllegalArgumentException("an accepted receipt cannot carry a failure code");
        }
        if (outcome != NoticeDeliveryOutcome.ACCEPTED
                && (failureCode == null || failureCode.isBlank())) {
            throw new IllegalArgumentException("a non-accepted receipt requires a failure code");
        }
    }

    public static NoticeDeliveryReceipt accepted(String providerMessageId) {
        return new NoticeDeliveryReceipt(NoticeDeliveryOutcome.ACCEPTED, providerMessageId, null);
    }

    public static NoticeDeliveryReceipt rejected(String failureCode) {
        return new NoticeDeliveryReceipt(NoticeDeliveryOutcome.REJECTED, null, failureCode);
    }

    public static NoticeDeliveryReceipt unknown(String failureCode) {
        return new NoticeDeliveryReceipt(NoticeDeliveryOutcome.UNKNOWN, null, failureCode);
    }
}
