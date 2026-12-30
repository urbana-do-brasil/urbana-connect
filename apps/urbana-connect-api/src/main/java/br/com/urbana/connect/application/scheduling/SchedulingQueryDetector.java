package br.com.urbana.connect.application.scheduling;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Narrow deterministic vocabulary for customer questions about the agenda.
 * It routes only explicit agenda link, delivery or status questions; general
 * service hours, pre-purchase timing questions and messages that also carry
 * purchase or human-transfer intent stay with the conversational agent. The
 * release, ownership and delivery state still come from the durable scheduling
 * handoff.
 */
public final class SchedulingQueryDetector {
    private static final Set<String> SCHEDULING_SUBJECTS = Set.of("agenda", "agendamento");
    private static final Set<String> QUERY_OR_DELIVERY_WORDS = Set.of(
            "link", "url", "endereco", "acesso", "status", "consultar", "consulta",
            "recuperar", "recupera", "reenviar", "reenvie", "mandar", "manda",
            "mandou", "enviar", "envia", "enviou", "chegou", "chega", "recebi",
            "receber", "liberado", "liberada", "libera", "liberou", "disponivel",
            "disponiveis", "previsao", "convite", "confirmado", "confirmada",
            "enviado", "enviada", "encaminhado", "encaminhada", "encaminhou",
            "mandado", "mandada", "ver", "acessar", "abrir", "horario", "horarios");
    private static final Pattern SCHEDULING_LINK = Pattern.compile(
            "\\b(?:link|url|endereco|acesso|convite) "
                    + "(?:(?:da|do|de|para|pra|pro|a|o) )?"
                    + "(?:(?:a|o|minha|sua|nossa) )?"
                    + "(?:agenda|agendamento|agendar)\\b");
    private static final Pattern PURCHASE_INTENT = Pattern.compile(
            "\\b(?:quero|queria|gostaria|vou|preciso|posso|como)\\s+"
                    + "(?:de\\s+)?(?:comprar|contratar|pagar|fechar|iniciar|comecar|"
                    + "fazer\\s+(?:um\\s+)?pedido|pedir|adicionar|incluir)\\b"
                    + "|\\b(?:comprar|contratar)\\b"
                    + "|\\b(?:quanto\\s+custa|qual\\s+(?:e\\s+)?o\\s+(?:preco|valor)|"
                    + "formas?\\s+de\\s+pagamento|link\\s+de\\s+pagamento|"
                    + "gerar\\s+(?:pix|boleto|cobranca)|checkout|orcamento)\\b");
    private static final Pattern HUMAN_TRANSFER_INTENT = Pattern.compile(
            "\\b(?:falar|chamar|chama|transferir|transfere|encaminhar|encaminha|passar|passa)\\s+"
                    + "(?:(?:com|para|pra|pro)\\s+)?(?:(?:a|o|um|uma)\\s+)?"
                    + "(?:arquiteta|human[oa]|pessoa|equipe|atendente|alguem)\\b"
                    + "|\\b(?:quero|queria|gostaria|preciso|vou)\\s+"
                    + "(?:(?:de|do|um|uma)\\s+)?(?:atendimento\\s+humano|suporte\\s+humano|"
                    + "pessoa|humano|arquiteta|falar\\s+com\\s+(?:a\\s+|uma\\s+|alguem)|"
                    + "ser\\s+atendid[oa]\\s+por\\s+(?:uma?\\s+)?pessoa)\\b"
                    + "|\\b(?:atendimento\\s+humano|falar\\s+com\\s+a\\s+arquiteta)\\b");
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
        if (PURCHASE_INTENT.matcher(normalized).find()
                || HUMAN_TRANSFER_INTENT.matcher(normalized).find()) {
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
        if (!containsAny(normalized, SCHEDULING_SUBJECTS)) {
            return false;
        }
        return containsAny(normalized, QUERY_OR_DELIVERY_WORDS);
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

    static boolean isSchedulingWord(String token) {
        return SCHEDULING_SUBJECTS.contains(token) || QUERY_OR_DELIVERY_WORDS.contains(token);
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

    static String normalize(String value) {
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
