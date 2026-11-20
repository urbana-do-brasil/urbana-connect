package br.com.urbana.connect.domain.notice.model;

/** Transport outcome. UNKNOWN means acceptance cannot be proven. */
public enum NoticeDeliveryOutcome {
    ACCEPTED,
    REJECTED,
    UNKNOWN
}
