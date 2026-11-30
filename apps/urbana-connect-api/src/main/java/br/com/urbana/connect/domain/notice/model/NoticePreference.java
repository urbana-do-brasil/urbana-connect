package br.com.urbana.connect.domain.notice.model;

import java.time.Instant;
import java.util.Objects;

/**
 * One durable offer and one explicit decision per contracting unit. A decision
 * always carries the inbound message that produced it; an offer, a terms
 * acceptance or silence never grants permission.
 */
public record NoticePreference(
        String id,
        String contactId,
        String contractingUnitId,
        String conversationId,
        String termsPresentationId,
        NoticePreferenceStatus status,
        Instant offeredAt,
        String offerMessageId,
        String choiceMessageId,
        String choiceEventId,
        String choiceTextExact,
        Instant decidedAt,
        long version) {

    public NoticePreference {
        id = require(id, "id");
        contactId = require(contactId, "contactId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        conversationId = require(conversationId, "conversationId");
        status = Objects.requireNonNull(status, "status");
        offeredAt = Objects.requireNonNull(offeredAt, "offeredAt");
        offerMessageId = require(offerMessageId, "offerMessageId");
        if (version < 0) {
            throw new IllegalArgumentException("version must be non-negative");
        }
        if (status == NoticePreferenceStatus.OFFERED) {
            if (choiceMessageId != null || choiceEventId != null || choiceTextExact != null
                    || decidedAt != null) {
                throw new IllegalArgumentException("an offer cannot contain a choice");
            }
        } else {
            require(choiceMessageId, "choiceMessageId");
            require(choiceEventId, "choiceEventId");
            require(choiceTextExact, "choiceTextExact");
            Objects.requireNonNull(decidedAt, "decidedAt");
            if (decidedAt.isBefore(offeredAt)) {
                throw new IllegalArgumentException("a notice choice cannot precede its offer");
            }
        }
    }

    public static String idFor(String contactId, String contractingUnitId) {
        return "notice-pref:" + require(contactId, "contactId") + ":"
                + require(contractingUnitId, "contractingUnitId");
    }

    public static NoticePreference offered(String contactId, String contractingUnitId,
                                           String conversationId, String termsPresentationId,
                                           String offerMessageId, Instant now) {
        return new NoticePreference(idFor(contactId, contractingUnitId), contactId,
                contractingUnitId, conversationId, blankToNull(termsPresentationId),
                NoticePreferenceStatus.OFFERED, Objects.requireNonNull(now, "now"),
                require(offerMessageId, "offerMessageId"), null, null, null, null, 0);
    }

    public NoticePreference decide(NoticePreferenceStatus decision, String messageId,
                                   String eventId, String exactText, Instant now) {
        Objects.requireNonNull(decision, "decision");
        if (decision != NoticePreferenceStatus.GRANTED && decision != NoticePreferenceStatus.WITHDRAWN) {
            throw new IllegalArgumentException("a notice choice must grant or withdraw permission");
        }
        return new NoticePreference(id, contactId, contractingUnitId, conversationId,
                termsPresentationId, decision, offeredAt, offerMessageId,
                require(messageId, "choiceMessageId"), require(eventId, "choiceEventId"),
                require(exactText, "choiceTextExact"), Objects.requireNonNull(now, "now"),
                version + 1);
    }

    public boolean isGranted() {
        return status == NoticePreferenceStatus.GRANTED;
    }

    public boolean isWithdrawn() {
        return status == NoticePreferenceStatus.WITHDRAWN;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
