package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Explicit, unit-scoped notice opt-in and withdrawal. The offer is independent
 * from the terms: accepting terms never calls this service, and an absent or
 * withdrawn choice is never treated as permission. Only an unambiguous reply
 * or dedicated button id can change the decision.
 */
public final class NoticePreferenceService {
    public static final String OFFER_TEXT =
            "Quer receber os avisos desta contratação no WhatsApp? "
                    + "Essa escolha é separada dos termos e não muda a compra. "
                    + "Responda AVISOS SIM ou AVISOS NÃO.";
    public static final String OPT_IN_REPLY_ID = "NOTICE_OPT_IN";
    public static final String OPT_OUT_REPLY_ID = "NOTICE_OPT_OUT";

    private static final Set<String> GRANT_PHRASES = Set.of(
            "AVISOS SIM", "SIM AVISOS", "QUERO RECEBER AVISOS", "QUERO OS AVISOS",
            "ACEITO RECEBER AVISOS");
    private static final Set<String> WITHDRAW_PHRASES = Set.of(
            "AVISOS NAO", "NAO AVISOS", "NAO QUERO RECEBER AVISOS", "NAO QUERO OS AVISOS",
            "RETIRAR AVISOS", "CANCELAR AVISOS");

    private final NoticePreferenceGateway preferences;
    private final ReceptionConversationGateway conversations;

    public NoticePreferenceService(NoticePreferenceGateway preferences,
                                   ReceptionConversationGateway conversations) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
    }

    /**
     * Records that the choice was presented. Repeating the offer never
     * overwrites a decision the customer already made.
     */
    public NoticePreference offer(String contactId, String contractingUnitId,
                                  String conversationId, String termsPresentationId,
                                  String offerMessageId, Instant now) {
        require(contactId, "contactId");
        require(contractingUnitId, "contractingUnitId");
        require(conversationId, "conversationId");
        require(offerMessageId, "offerMessageId");
        return preferences.offerIfAbsent(NoticePreference.offered(contactId, contractingUnitId,
                conversationId, termsPresentationId, offerMessageId, now));
    }

    public NoticePreference recordChoice(String contactId, String contractingUnitId,
                                         NoticePreferenceStatus decision, String messageId,
                                         String eventId, String exactText, Instant now) {
        require(contactId, "contactId");
        require(contractingUnitId, "contractingUnitId");
        require(messageId, "messageId");
        require(eventId, "eventId");
        require(exactText, "exactText");
        if (decision != NoticePreferenceStatus.GRANTED
                && decision != NoticePreferenceStatus.WITHDRAWN) {
            throw new IllegalArgumentException("a notice choice must grant or withdraw permission");
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            NoticePreference current = preferences.find(contactId, contractingUnitId)
                    .orElseThrow(() -> new IllegalStateException(
                            "notice permission was offered before a choice can be recorded"));
            if (current.status() == decision && messageId.equals(current.choiceMessageId())) {
                return current;
            }
            NoticePreference decided = current.decide(decision, messageId, eventId, exactText, now);
            Optional<NoticePreference> saved = preferences.applyChoice(current.id(), current.version(),
                    decided, now);
            if (saved.isPresent()) {
                return saved.orElseThrow();
            }
        }
        throw new IllegalStateException("notice permission changed while recording the choice");
    }

    public Optional<NoticePreference> find(String contactId, String contractingUnitId) {
        return preferences.find(contactId, contractingUnitId);
    }

    /**
     * Safety boundary for a withdrawal that must be durable even when the
     * conversation is paused or paid inference is unavailable. It records only
     * an unambiguous withdrawal; an opt-in still follows the normal flow.
     */
    public boolean withdrawIfExplicit(String contactId, String replyId, String text,
                                      String messageId, String eventId, Instant now) {
        Optional<NoticePreferenceStatus> decision = decisionFor(replyId, text);
        if (decision.isEmpty() || decision.orElseThrow() != NoticePreferenceStatus.WITHDRAWN) {
            return false;
        }
        return handleReply(contactId, replyId, text, messageId, eventId, now);
    }

    public boolean isGranted(String contactId, String contractingUnitId) {
        return preferences.find(contactId, contractingUnitId)
                .filter(NoticePreference::isGranted)
                .isPresent();
    }

    /**
     * Handles only the dedicated reply vocabulary. Returns false when this is
     * not a notice choice so the normal conversation path remains untouched.
     */
    public boolean handleReply(String contactId, String replyId, String text,
                               String messageId, String eventId, Instant now) {
        Optional<NoticePreferenceStatus> decision = decisionFor(replyId, text);
        if (decision.isEmpty()) {
            return false;
        }
        ReceptionConversation conversation = conversations.findByContactId(contactId).orElse(null);
        if (conversation == null || conversation.contractingUnitId() == null) {
            return false;
        }
        recordChoice(contactId, conversation.contractingUnitId(), decision.orElseThrow(),
                messageId, eventId, text == null ? replyId : text, now);
        return true;
    }

    public static boolean isNoticeReply(String replyId, String text) {
        return decisionFor(replyId, text).isPresent();
    }

    public static Optional<NoticePreferenceStatus> decisionFor(String replyId, String text) {
        String normalizedId = replyId == null ? "" : replyId.trim().toUpperCase(Locale.ROOT);
        if (OPT_IN_REPLY_ID.equals(normalizedId)) {
            return Optional.of(NoticePreferenceStatus.GRANTED);
        }
        if (OPT_OUT_REPLY_ID.equals(normalizedId)) {
            return Optional.of(NoticePreferenceStatus.WITHDRAWN);
        }
        String normalizedText = normalize(text);
        if (GRANT_PHRASES.contains(normalizedText)) {
            return Optional.of(NoticePreferenceStatus.GRANTED);
        }
        if (WITHDRAW_PHRASES.contains(normalizedText)) {
            return Optional.of(NoticePreferenceStatus.WITHDRAWN);
        }
        return Optional.empty();
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", " ")
                .trim();
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
