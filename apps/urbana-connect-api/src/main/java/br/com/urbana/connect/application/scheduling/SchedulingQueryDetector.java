package br.com.urbana.connect.application.scheduling;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Narrow deterministic vocabulary for customer questions about the agenda.
 * It routes only scheduling questions; release, ownership and delivery state
 * still come from the durable scheduling handoff.
 */
public final class SchedulingQueryDetector {
    private static final Set<String> SCHEDULING_WORDS = Set.of(
            "agenda", "agendamento", "agendar", "horario", "horarios");
    private static final Set<String> QUERY_WORDS = Set.of(
            "link", "url", "endereco", "acesso", "status", "consultar", "consulta",
            "recuperar", "recupera", "reenviar", "reenvie", "mandar", "manda",
            "enviar", "envia", "chegou", "recebi", "receber", "liberado", "liberada",
            "disponivel", "disponiveis", "previsao", "convite", "quando", "como",
            "qual", "quais", "onde", "ver", "acessar", "abrir", "escolher", "marcar");
    private static final Pattern SCHEDULING_LINK = Pattern.compile(
            "\\b(?:link|url|endereco|acesso) (?:da|do|de|para|pra|pro) (?:a |o )?"
                    + "(?:agenda|agendamento|agendar)\\b");
    private static final Pattern SCHEDULING_REQUEST = Pattern.compile(
            "\\b(?:quero|posso|podemos|consigo|gostaria|como|para|onde|quando|vou) agendar\\b");
    private static final Pattern SENT_CLAIM = Pattern.compile(
            "(?:enviei|mandei|encaminhei|disparei|reenviei) (?:o |a |seu |sua |para voce )?"
                    + "(?:link|convite|agenda|agendamento)"
                    + "|(?:link|convite) (?:da |do |de )?(?:agenda|agendamento) "
                    + "(?:foi |ja foi |esta |ja esta )?(?:enviado|encaminhado|mandado)"
                    + "|(?:agenda|agendamento) (?:foi |ja foi |esta |ja esta )?"
                    + "(?:enviad|encaminhad)\\w*");
    private static final Pattern NOT_SENT = Pattern.compile(
            "\\b(?:nao enviei|nao mandei|nao encaminhei|nao foi enviado|nao foi encaminhado"
                    + "|ainda nao|sem confirmacao|nao tenho confirmacao|nao confirmei"
                    + "|nao consegui enviar|nao vou enviar|nao vou reenviar|nao esta confirmado"
                    + "|nao foi entregue|pendente)\\b");

    private SchedulingQueryDetector() {
    }

    public static boolean matches(String text) {
        String normalized = normalize(text);
        if (normalized.isEmpty()
                || normalized.contains("nao quero")
                || normalized.contains("nao preciso")) {
            return false;
        }
        boolean briefing = normalized.contains("briefing") || normalized.contains("questionario");
        boolean directLink = SCHEDULING_LINK.matcher(normalized).find();
        if (briefing && !directLink) {
            return false;
        }
        if (directLink) {
            return true;
        }
        boolean scheduling = containsAny(normalized, SCHEDULING_WORDS)
                || SCHEDULING_REQUEST.matcher(normalized).find();
        if (!scheduling) {
            return false;
        }
        return containsAny(normalized, QUERY_WORDS)
                || SCHEDULING_REQUEST.matcher(normalized).find();
    }

    /** Detects a positive claim that the agenda link was already sent. */
    public static boolean claimsLinkSent(String message) {
        String normalized = normalize(message);
        if (normalized.isEmpty()
                || NOT_SENT.matcher(normalized).find()
                || !(normalized.contains("agenda") || normalized.contains("agendamento"))) {
            return false;
        }
        return SENT_CLAIM.matcher(normalized).find();
    }

    private static boolean containsAny(String normalized, Set<String> words) {
        for (String word : words) {
            if (Pattern.compile("\\b" + Pattern.quote(word) + "\\b")
                    .matcher(normalized).find()) {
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
                .trim()
                .replaceAll("\\s+", " ");
    }
}
