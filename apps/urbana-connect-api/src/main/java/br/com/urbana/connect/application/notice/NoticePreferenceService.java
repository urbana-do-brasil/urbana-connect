package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ContractingOrderItem;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Explicit, unit-scoped notice opt-in and withdrawal. The offer is independent
 * from the terms: accepting terms never calls this service, and an absent or
 * withdrawn choice is never treated as permission. Only an unambiguous reply
 * or dedicated button id can change the decision.
 *
 * <p>A joint order presents the offer once for the whole purchase. When the
 * customer answers it, the same decision is recorded for every unit that
 * already existed when the offer was presented, so one consent covers the
 * order without silently extending it to units added later or to another
 * purchase.
 */
public final class NoticePreferenceService {
    public static final String OFFER_TEXT =
            "Quer receber avisos opcionais desta contratação no WhatsApp? "
                    + "A escolha é opcional e não impede a contratação: você pode seguir sem responder. "
                    + "O link de agendamento faz parte da contratação. "
                    + "Se quiser, envie AVISOS SIM ou AVISOS NÃO em outra mensagem, antes ou depois de Aceito.";
    public static final String OPT_IN_REPLY_ID = "NOTICE_OPT_IN";
    public static final String OPT_OUT_REPLY_ID = "NOTICE_OPT_OUT";

    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");
    private static final Pattern URL_PLACEHOLDER = Pattern.compile("@@URL\\d+@@");
    private static final Pattern CLAUSE_DELIMITER = Pattern.compile(
            "(?iu)(\\s+(?:e|ou|mas)(?=\\s|[,;])\\s*,?\\s*|\\s*,\\s*(?!\\d)|\\s*;\\s*)");

    private static final Set<String> GRANT_PHRASES = Set.of(
            "AVISOS SIM", "SIM AVISOS", "QUERO RECEBER AVISOS", "QUERO OS AVISOS",
            "ACEITO RECEBER AVISOS");
    private static final Set<String> WITHDRAW_PHRASES = Set.of(
            "AVISOS NAO", "NAO AVISOS", "NAO QUERO RECEBER AVISOS", "NAO QUERO OS AVISOS",
            "RETIRAR AVISOS", "CANCELAR AVISOS");

    private final NoticePreferenceGateway preferences;
    private final ReceptionConversationGateway conversations;
    private final ContractingOrderGateway orders;

    public NoticePreferenceService(NoticePreferenceGateway preferences,
                                   ReceptionConversationGateway conversations) {
        this(preferences, conversations, null);
    }

    public NoticePreferenceService(NoticePreferenceGateway preferences,
                                   ReceptionConversationGateway conversations,
                                   ContractingOrderGateway orders) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.orders = orders;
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
        NoticePreference offer = preferences.offerIfAbsent(NoticePreference.offered(contactId, contractingUnitId,
                conversationId, termsPresentationId, offerMessageId, now));
        for (ContractingOrderItem item : otherUnitsAtOffer(offer)) {
            offerForUnit(offer, item);
        }
        return offer;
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
        String exactText = text == null ? replyId : text;
        NoticePreference recorded = recordChoice(contactId, conversation.contractingUnitId(),
                decision.orElseThrow(), messageId, eventId, exactText, now);
        recordForEveryUnitOfTheOrder(recorded, decision.orElseThrow(), messageId, eventId,
                exactText, now);
        return true;
    }

    /**
     * The offer is presented once per purchase. Units that already existed when
     * it was presented inherit the customer's answer; units added after the
     * offer, and any other purchase, keep their own missing permission until a
     * new offer is shown.
     */
    private void recordForEveryUnitOfTheOrder(NoticePreference source,
                                              NoticePreferenceStatus decision, String messageId,
                                              String eventId, String exactText, Instant now) {
        for (ContractingOrderItem item : otherUnitsAtOffer(source)) {
            // Offers recorded before joint coverage was persisted may only exist on the first unit.
            offerForUnit(source, item);
            recordChoice(source.contactId(), item.contractingUnitId(), decision, messageId,
                    eventId, exactText, now);
        }
    }

    private List<ContractingOrderItem> otherUnitsAtOffer(NoticePreference source) {
        if (orders == null) {
            return List.of();
        }
        ContractingOrder order = orders.findByConversationId(source.conversationId()).orElse(null);
        if (order == null || !order.contactId().equals(source.contactId())
                || order.items().stream().noneMatch(item -> item.contractingUnitId().equals(source.contractingUnitId()))) {
            return List.of();
        }
        return order.items().stream()
                .filter(item -> !item.contractingUnitId().equals(source.contractingUnitId()))
                .filter(item -> !item.addedAt().isAfter(source.offeredAt()))
                .toList();
    }

    private void offerForUnit(NoticePreference source, ContractingOrderItem item) {
        preferences.offerIfAbsent(NoticePreference.offered(source.contactId(),
                item.contractingUnitId(), source.conversationId(),
                item.termsPresentationId(), source.offerMessageId(), source.offeredAt()));
    }

    public static boolean containsOffer(String text) {
        String normalized = normalize(text);
        return normalized.contains("AVISOS SIM") && normalized.contains("AVISOS NAO");
    }

    /**
     * Backend-owned offer. Any notice question written by the model is
     * removed before appending the single canonical offer, so the customer
     * reads the optionality and response order once and only once.
     */
    public static String withOffer(String text) {
        String base = withoutOffer(text);
        return base.isBlank() ? OFFER_TEXT : base + "\n\n" + OFFER_TEXT;
    }

    /**
     * Removes a notice offer from model wording while preserving terms links,
     * the acceptance instruction and unrelated sentences.
     */
    public static String withoutOffer(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        if (text.contains(OFFER_TEXT)) {
            text = text.replace(OFFER_TEXT, " ").trim();
            if (text.isEmpty()) {
                return "";
            }
        }
        List<String> urls = new ArrayList<>();
        Matcher urlMatcher = URL_PATTERN.matcher(text);
        StringBuffer protectedText = new StringBuffer();
        while (urlMatcher.find()) {
            urls.add(urlMatcher.group());
            urlMatcher.appendReplacement(protectedText,
                    Matcher.quoteReplacement("@@URL" + (urls.size() - 1) + "@@"));
        }
        urlMatcher.appendTail(protectedText);
        String value = protectedText.toString();
        StringBuilder kept = new StringBuilder();
        int start = 0;
        int length = value.length();
        for (int i = 0; i < length; i++) {
            char current = value.charAt(i);
            boolean newline = current == '\n';
            boolean terminator = (current == '.' || current == '!' || current == '?')
                    && (i + 1 == length || Character.isWhitespace(value.charAt(i + 1)));
            if (!newline && !terminator) {
                continue;
            }
            int end = newline ? i : i + 1;
            appendWithoutOfferSentence(kept, value.substring(start, end));
            if (newline) {
                kept.append('\n');
            } else if (i + 1 < length) {
                kept.append(' ');
            }
            start = i + 1;
        }
        if (start < length) {
            appendWithoutOfferSentence(kept, value.substring(start));
        }
        String result = kept.toString()
                .replaceAll("[ \\t]+", " ")
                .replaceAll(" *\\n *", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .replaceAll("\\s+([.,!?])", "$1")
                .trim();
        for (int i = 0; i < urls.size(); i++) {
            result = result.replace("@@URL" + i + "@@", urls.get(i));
        }
        return result;
    }

    private static void appendWithoutOfferSentence(StringBuilder kept, String sentence) {
        if (!mentionsOffer(sentence)) {
            kept.append(sentence);
            return;
        }
        String trimmed = sentence.strip();
        if (trimmed.isEmpty()) {
            return;
        }
        String terminator = "";
        char last = trimmed.charAt(trimmed.length() - 1);
        String body = trimmed;
        if (last == '.' || last == '!' || last == '?') {
            terminator = String.valueOf(last);
            body = trimmed.substring(0, trimmed.length() - 1).stripTrailing();
        }
        List<Clause> keptClauses = new ArrayList<>();
        List<String> orphanUrls = new ArrayList<>();
        for (Clause clause : splitClauses(body)) {
            String part = clause.text();
            if (part.isBlank()) {
                continue;
            }
            boolean offerPart = mentionsOffer(part) || isOfferFragment(part);
            if (offerPart) {
                Matcher url = URL_PLACEHOLDER.matcher(part);
                while (url.find()) {
                    if (!orphanUrls.contains(url.group())) {
                        orphanUrls.add(url.group());
                    }
                }
                continue;
            }
            keptClauses.add(new Clause(part.strip(),
                    keptClauses.isEmpty() ? "" : clause.delimiter()));
        }
        String rebuilt = joinClauses(keptClauses);
        for (String url : orphanUrls) {
            if (!rebuilt.contains(url)) {
                rebuilt = rebuilt.isBlank() ? url : rebuilt + " " + url;
            }
        }
        if (rebuilt.isBlank()) {
            return;
        }
        if (!terminator.isEmpty() && !rebuilt.matches(".*[.!?]$")) {
            rebuilt = rebuilt + terminator;
        }
        kept.append(capitalizeFirst(rebuilt));
    }

    private static List<Clause> splitClauses(String sentence) {
        List<Clause> clauses = new ArrayList<>();
        Matcher matcher = CLAUSE_DELIMITER.matcher(sentence);
        String delimiter = "";
        int start = 0;
        while (matcher.find()) {
            clauses.add(new Clause(sentence.substring(start, matcher.start()), delimiter));
            delimiter = matcher.group(1);
            start = matcher.end();
        }
        clauses.add(new Clause(sentence.substring(start), delimiter));
        return clauses;
    }

    private static String joinClauses(List<Clause> clauses) {
        StringBuilder joined = new StringBuilder();
        for (int index = 0; index < clauses.size(); index++) {
            Clause clause = clauses.get(index);
            if (index > 0) {
                String delimiter = clause.delimiter();
                joined.append(delimiter == null || delimiter.isBlank() ? " " : delimiter);
            }
            joined.append(clause.text());
        }
        return joined.toString().strip();
    }

    private static boolean isOfferFragment(String clause) {
        String normalized = normalize(clause);
        if (normalized.isEmpty()) {
            return true;
        }
        return normalized.matches("(?:E )?(?:SE (?:QUISER|DESEJAR)|CASO (?:QUEIRA|DESEJE)|SE PREFERIR|SO SE QUISER)")
                || normalized.matches("(?:E )?(?:OPCIONAL|OPCIONALMENTE)")
                || normalized.matches("(?:E )?(?:PARA|SOBRE|QUANTO A|REFERENTE A) (?:OS )?AVISOS(?: OPCIONAIS)?")
                || normalized.matches("(?:E )?(?:AVISO|AVISOS)(?: OPCIONAIS)?");
    }

    private static String capitalizeFirst(String value) {
        if (value.isEmpty()) {
            return value;
        }
        int index = 0;
        while (index < value.length() && !Character.isLetter(value.charAt(index))) {
            index++;
        }
        if (index >= value.length()) {
            return value;
        }
        return value.substring(0, index)
                + Character.toUpperCase(value.charAt(index))
                + value.substring(index + 1);
    }

    private record Clause(String text, String delimiter) {
    }

    private static boolean mentionsOffer(String sentence) {
        String normalized = normalize(sentence);
        if (normalized.contains("AVISOS SIM") || normalized.contains("AVISOS NAO")) {
            return true;
        }
        return normalized.contains("AVISO")
                && (normalized.contains("QUER") || normalized.contains("QUISER")
                || normalized.contains("RECEBER") || normalized.contains("OPCIONA")
                || normalized.contains("SIM") || normalized.contains("NAO"));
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
