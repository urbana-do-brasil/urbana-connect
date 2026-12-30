package br.com.urbana.connect.application.scheduling;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Renders the customer-facing answer to an agenda query from durable handoff
 * state. A booking link is returned only for a unit whose channel accepted the
 * send; pending or failed units receive an honest state and a safe recovery
 * path. A query that names a unit is answered only for that unit, and a named
 * unit without a handoff never falls back to another unit's link. The stored
 * transcript version never contains the raw link.
 */
public final class SchedulingQueryResponder {
    public static final String NO_HANDOFF_MESSAGE =
            "A escolha de horário fica disponível depois da confirmação do pagamento e da aprovação da ficha. "
                    + "Ainda não há link da agenda confirmado para esta contratação.";

    private static final Set<String> GREETINGS = Set.of(
            "oi", "ola", "bom dia", "boa tarde", "boa noite", "tudo bem", "tudo bom");
    private static final Set<String> CONNECTORS = Set.of(
            "de", "da", "do", "das", "dos", "e", "ou", "a", "o", "as", "os", "para", "pra",
            "pro", "com", "sem", "em", "no", "na", "nos", "nas", "um", "uma", "sobre");
    private static final Set<String> REQUEST_WORDS = Set.of(
            "agendar", "links", "contratacao", "compra", "pedido", "servico", "voce", "aqui",
            "hoje", "agora", "novo", "novamente", "minha", "meu", "meus", "minhas", "nossa",
            "nosso", "nossos", "nossas", "sua", "seu", "seus", "suas", "esta", "este", "esse",
            "essa", "dessa", "desse", "que", "qual", "quais", "quando", "como", "onde", "cade",
            "por", "favor", "gentileza", "obrigado", "obrigada", "agradeco", "please", "rapido",
            "logo", "se", "possivel", "puder", "pode", "poderia", "consegue", "envie", "mande",
            "me", "mim", "eu", "quero", "queria", "gostaria", "preciso", "saber", "ja", "foi",
            "nao", "ainda", "ai", "envio", "reenvio", "reenvia", "encaminhe");

    private SchedulingQueryResponder() {
    }

    public static SchedulingQueryResponse respond(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs) {
        return respond(handoffs, null);
    }

    public static SchedulingQueryResponse respond(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs, String queryText) {
        List<SchedulingHandoffService.SchedulingHandoffView> selected = selected(handoffs, queryText);
        if (selected.isEmpty()) {
            return new SchedulingQueryResponse(NO_HANDOFF_MESSAGE, NO_HANDOFF_MESSAGE);
        }
        List<String> stored = new ArrayList<>();
        List<String> channel = new ArrayList<>();
        for (SchedulingHandoffService.SchedulingHandoffView view : selected) {
            String unit = unitLabel(view);
            boolean confirmed = view.handoffReady() || view.sentAt() != null;
            if (confirmed) {
                stored.add("Link da agenda de " + unit + " já encaminhado por aqui.");
                channel.add("O link da agenda de " + unit
                        + " já foi encaminhado por aqui. Para escolher um horário: "
                        + view.bookingUrl());
            } else {
                String message = blockedMessage(unit, view.deliveryBlockedReason());
                stored.add(message);
                channel.add(message);
            }
        }
        return new SchedulingQueryResponse(String.join("\n", stored), String.join("\n", channel));
    }

    /** Returns the confirmed booking links for simulator display only. */
    public static List<ConfirmedLink> confirmedLinks(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs) {
        return confirmedLinks(handoffs, null);
    }

    public static List<ConfirmedLink> confirmedLinks(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs, String queryText) {
        return selected(handoffs, queryText).stream()
                .filter(view -> view.handoffReady() || view.sentAt() != null)
                .map(view -> new ConfirmedLink(unitLabel(view), view.bookingUrl()))
                .toList();
    }

    /**
     * Channel answer and simulator links share this single selection: latest
     * handoff revision per unit, current-purchase view supplied by the caller,
     * and the unit named by the query when present.
     */
    private static List<SchedulingHandoffService.SchedulingHandoffView> selected(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs, String queryText) {
        List<SchedulingHandoffService.SchedulingHandoffView> latest = latestByUnit(handoffs);
        if (latest.isEmpty()) {
            return List.of();
        }
        String query = SchedulingQueryDetector.normalize(queryText);
        if (query.isEmpty()) {
            return latest;
        }
        // Only a request made entirely of known generic words can list every unit.
        // Keep qualifiers from the entire message, including unknown or conflicting ones.
        List<String> target = targetTokens(queryText);
        if (target.isEmpty()) {
            return latest;
        }
        var environments = latest.stream()
                .filter(view -> labelTokens(view.environmentName()).equals(target))
                .toList();
        if (!environments.isEmpty()) {
            return environments.size() == 1 ? environments : List.of();
        }
        return latest.stream()
                .filter(view -> matchesService(view.serviceName(), target)
                        || matchesService(view.serviceType(), target))
                .toList();
    }

    private static List<SchedulingHandoffService.SchedulingHandoffView> latestByUnit(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs) {
        Map<String, SchedulingHandoffService.SchedulingHandoffView> latestByUnit = new LinkedHashMap<>();
        if (handoffs != null) {
            handoffs.stream()
                    .filter(Objects::nonNull)
                    .filter(view -> view.contractingUnitId() != null)
                    .sorted(Comparator.comparingLong(
                                    SchedulingHandoffService.SchedulingHandoffView::briefingRevision)
                            .thenComparing(view -> view.queuedAt() == null ? Instant.EPOCH : view.queuedAt())
                            .thenComparing(view -> view.id() == null ? "" : view.id()))
                    .forEach(view -> latestByUnit.put(view.contractingUnitId(), view));
        }
        return List.copyOf(latestByUnit.values());
    }

    private static List<String> labelTokens(String text) {
        String normalized = SchedulingQueryDetector.normalize(text);
        return normalized.isEmpty() ? List.of() : List.of(normalized.split(" "));
    }

    private static List<String> targetTokens(String text) {
        List<String> target = new ArrayList<>();
        boolean opening = true;
        for (String clause : text.split("[,;:.!?\\n]+")) {
            String normalized = SchedulingQueryDetector.normalize(clause);
            if (normalized.isEmpty() || (opening && GREETINGS.contains(normalized))) {
                continue;
            }
            opening = false;
            List<String> words = List.of(normalized.split(" "));
            int start = -1;
            int end = 0;
            for (int i = 0; i < words.size(); i++) {
                String word = words.get(i);
                // A trailing letter belongs to the name ("Sala A"), except for
                // an article introducing the request itself ("Sala 2 o link").
                boolean article = word.equals("o") && i > 0 && words.get(i - 1).chars().allMatch(Character::isDigit)
                        && i + 1 < words.size()
                        && words.get(i + 1).equals("link");
                boolean identifier = word.length() == 1 && !article && i > 0
                        && (i == end || words.get(i - 1).equals("da") || words.get(i - 1).equals("do"));
                if (!identifier && (CONNECTORS.contains(word) || REQUEST_WORDS.contains(word)
                        || SchedulingQueryDetector.isSchedulingWord(word))) {
                    continue;
                }
                if (start < 0) {
                    start = i;
                }
                end = i + 1;
            }
            if (start >= 0) {
                // Preserve every interior word, including connectors in compound names.
                target.addAll(words.subList(start, end));
            }
        }
        return target;
    }

    private static boolean matchesService(String service, List<String> target) {
        List<String> name = labelTokens(service);
        return sameTokens(name, target)
                || (name.size() > 1 && name.getFirst().equals("decor")
                        && sameTokens(name.subList(1, name.size()), target));
    }

    private static boolean sameTokens(List<String> left, List<String> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int index = 0; index < left.size(); index++) {
            if (!sameToken(left.get(index), right.get(index))) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameToken(String left, String right) {
        if (left.equals(right)) {
            return true;
        }
        if (!isAlphabetic(left) || !isAlphabetic(right)) {
            return false;
        }
        return left.equals(right + "s") || right.equals(left + "s")
                || left.equals(right + "es") || right.equals(left + "es");
    }

    private static boolean isAlphabetic(String token) {
        return !token.isEmpty() && token.chars().allMatch(Character::isLetter);
    }

    private static String blockedMessage(String unit, String rawReason) {
        String reason = rawReason == null ? "" : rawReason.trim().toUpperCase(Locale.ROOT);
        return switch (reason) {
            case "RECIPIENT_UNAVAILABLE", "WAITING_RECIPIENT" ->
                    "O link da agenda de " + unit + " ainda não foi enviado: o canal não tem um número "
                            + "apto a receber mensagens desta contratação. Para recuperar com segurança, "
                            + "confira o número no WhatsApp ou peça ajuda à arquiteta por aqui.";
            case "WINDOW_CLOSED", "WAITING_WINDOW" ->
                    "O link da agenda de " + unit + " ainda não foi enviado porque a janela de mensagens "
                            + "está fechada. O envio pode ser retomado com segurança quando a janela reabrir; "
                            + "se preferir, fale com a arquiteta por aqui.";
            case "DELIVERY_REJECTED" ->
                    "O canal recusou o envio do link da agenda de " + unit
                            + "; o link ainda não foi entregue. Vou tentar novamente com segurança após o "
                            + "intervalo de reenvio. Se o problema continuar, peça ajuda à arquiteta por aqui.";
            case "DELIVERY_UNKNOWN", "DELIVERY_UNCERTAIN" ->
                    "Não tenho confirmação do envio do link da agenda de " + unit
                            + ". Para evitar duplicidade, não vou reenviar automaticamente; a arquiteta pode "
                            + "conferir o canal e orientar a recuperação por aqui.";
            case "HUMAN_PAUSE", "WAITING_HUMAN" ->
                    "A conversa está com a arquiteta; o envio do link da agenda de " + unit
                            + " fica com ela, que continua o atendimento por aqui.";
            case "OPERATOR_CANCELLED" ->
                    "O envio anterior do link da agenda de " + unit + " foi cancelado após conferência. "
                            + "A arquiteta pode orientar uma nova tentativa com segurança por aqui.";
            case "FUNDS_PAUSE", "WAITING_FUNDS" ->
                    "O link da agenda de " + unit + " ainda não foi confirmado pelo canal. "
                            + "A arquiteta pode ajudar a recuperar esse envio por aqui.";
            default ->
                    "O link da agenda de " + unit + " ainda não foi confirmado pelo canal. "
                            + "A arquiteta pode ajudar a recuperar esse envio por aqui.";
        };
    }

    private static String unitLabel(SchedulingHandoffService.SchedulingHandoffView view) {
        String environment = view.environmentName();
        if (environment == null || environment.isBlank()) {
            return view.serviceName();
        }
        return view.serviceName() + " (" + environment + ")";
    }

    public record SchedulingQueryResponse(String storedMessage, String channelMessage) {
        public SchedulingQueryResponse {
            Objects.requireNonNull(storedMessage, "storedMessage");
            Objects.requireNonNull(channelMessage, "channelMessage");
        }
    }

    public record ConfirmedLink(String unitLabel, String bookingUrl) {
    }
}
