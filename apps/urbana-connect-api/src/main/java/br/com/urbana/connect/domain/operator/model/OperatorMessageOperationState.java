package br.com.urbana.connect.domain.operator.model;

/** Durable lifecycle of an operator-authored outbound message operation. */
public enum OperatorMessageOperationState {
    /** Reservation inserted before any channel call. */
    RESERVED,
    /** Reservation was claimed for the single channel attempt. */
    SENDING,
    /** Channel accepted the message and the canonical transcript was updated. */
    SENT,
    /** Channel definitively refused before accepting the message. */
    FAILED,
    /**
     * Outcome is uncertain (network failure, interrupted attempt or local
     * persistence failure after the channel boundary). It blocks new manual
     * sends until reconciled and is never resent automatically.
     */
    PENDING;

    public boolean isOpen() {
        return this == RESERVED || this == SENDING || this == PENDING;
    }
}
