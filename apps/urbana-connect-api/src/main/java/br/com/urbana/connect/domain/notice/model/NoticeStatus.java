package br.com.urbana.connect.domain.notice.model;

/** Delivery lifecycle kept in the durable outbox. */
public enum NoticeStatus {
    PENDING,
    CLAIMED,
    SENDING,
    SENT,
    UNKNOWN,
    CANCELLED
}
