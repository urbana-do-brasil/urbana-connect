package br.com.urbana.connect.application.payment;

/** Operator/demo projection; never exposes the briefing token or provider credentials. */
public record PixCheckoutStatus(
        String chargeId,
        String status,
        boolean released,
        boolean requiresHumanReview,
        long noticeCount,
        String billingType) {

    public PixCheckoutStatus(String chargeId, String status, boolean released,
                             boolean requiresHumanReview, long noticeCount) {
        this(chargeId, status, released, requiresHumanReview, noticeCount, null);
    }
}
