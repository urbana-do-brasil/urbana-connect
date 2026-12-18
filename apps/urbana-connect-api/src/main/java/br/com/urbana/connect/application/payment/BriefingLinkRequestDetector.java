package br.com.urbana.connect.application.payment;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic, narrow vocabulary for a customer asking to receive the
 * protected briefing locator again. It only routes the request; whether a
 * released link exists is decided by backend state.
 */
public final class BriefingLinkRequestDetector {
    private static final Set<String> BRIEFING_WORDS = Set.of("briefing", "questionario");
    private static final Pattern SCHEDULING_WORD = Pattern.compile("\\b(?:agenda|agendamento|agendar)\\b");
    private static final Pattern SCHEDULING_LINK = Pattern.compile(
            "\\b(?:link|url|endereco|acesso) (?:da|do|de|para|pra|pro) (?:a |o )?"
                    + "(?:agenda|agendamento|agendar)\\b");
    private static final Set<String> LINK_WORDS = Set.of("link", "url", "endereco", "acesso");
    private static final Set<String> RESEND_WORDS = Set.of(
            "reenviar", "reenvie", "manda", "mandar", "perdi", "recuperar", "receber");

    private BriefingLinkRequestDetector() {
    }

    public static boolean matches(String text) {
        String normalized = normalize(text);
        if (normalized.isEmpty()
                || normalized.contains("nao quero")
                || normalized.contains("nao preciso")
                || SCHEDULING_LINK.matcher(normalized).find()) {
            return false;
        }
        boolean briefing = containsAny(normalized, BRIEFING_WORDS);
        boolean link = containsAny(normalized, LINK_WORDS);
        boolean resend = containsAny(normalized, RESEND_WORDS);
        if (briefing) {
            return link || resend;
        }
        return resend && link && !SCHEDULING_WORD.matcher(normalized).find();
    }

    private static boolean containsAny(String text, Set<String> words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .trim();
    }
}
