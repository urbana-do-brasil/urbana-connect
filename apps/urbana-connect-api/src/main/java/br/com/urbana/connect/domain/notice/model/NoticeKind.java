package br.com.urbana.connect.domain.notice.model;

/**
 * The three transactional paths authorized by MVP 1.0. No campaign, reminder
 * or operational warning is a notice kind.
 */
public enum NoticeKind {
    PAYMENT_APPROVED("payment-approved"),
    CORRECTION_REQUESTED("correction-requested"),
    BRIEFING_APPROVED("briefing-approved");

    private final String wireName;

    NoticeKind(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }
}
