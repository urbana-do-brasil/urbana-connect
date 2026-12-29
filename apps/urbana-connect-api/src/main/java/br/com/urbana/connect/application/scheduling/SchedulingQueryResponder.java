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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    private static final Pattern UNIT_PREFIX = Pattern.compile(
            "\\b(?:unidade|ambiente|item)\\s+([a-z0-9]+)\\b");
    private static final Pattern AGENDA_QUALIFIER = Pattern.compile(
            "\\b(?:agenda|agendamento)\\s+(?:da|do|de)\\s+([a-z0-9]+)\\b");
    private static final Set<String> GENERIC_QUALIFIERS = Set.of(
            "agenda", "agendamento", "link", "url", "endereco", "acesso", "status", "consulta",
            "convite", "contratacao", "compra", "pedido", "servico", "decor", "voce", "aqui",
            "hoje", "agora", "novo", "novamente", "minha", "meu", "meus", "minhas", "nossa",
            "nosso", "nossos", "nossas", "sua", "seu", "seus", "suas", "esta", "este", "esse",
            "essa", "dessa", "desse", "para", "pra", "pro", "da", "do", "de", "e", "ou", "que",
            "qual", "quais", "quando", "como", "onde", "por", "favor", "unidade", "ambiente", "item");
    private static final Set<String> STOP_WORDS = Set.of(
            "de", "da", "do", "das", "dos", "e", "ou", "a", "o", "as", "os", "para", "pra",
            "pro", "com", "sem", "em", "no", "na", "nos", "nas", "um", "uma");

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
        List<SchedulingHandoffService.SchedulingHandoffView> byEnvironment = latest.stream()
                .filter(view -> matchesEnvironment(view, query))
                .toList();
        if (!byEnvironment.isEmpty()) {
            return byEnvironment.size() == 1 ? byEnvironment : List.of();
        }
        if (referencesPartialEnvironment(latest, query)) {
            return List.of();
        }
        List<SchedulingHandoffService.SchedulingHandoffView> byService = latest.stream()
                .filter(view -> matchesService(view, query))
                .toList();
        if (!byService.isEmpty()) {
            return byService.size() == 1 ? byService : List.of();
        }
        return mentionsSpecificUnit(query) ? List.of() : latest;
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

    private static boolean matchesEnvironment(
            SchedulingHandoffService.SchedulingHandoffView view, String query) {
        String environment = SchedulingQueryDetector.normalize(view.environmentName());
        if (environment.isEmpty()) {
            return false;
        }
        if (containsPhrase(query, environment)) {
            return true;
        }
        List<String> tokens = distinctiveTokens(environment);
        return !tokens.isEmpty() && tokens.stream().allMatch(token -> containsToken(query, token));
    }

    /**
     * A query that names only part of a multi-word environment ("da sala" or
     * "sala de jantar" when only "sala de estar" exists) is ambiguous or names
     * another unit; it must not fall through to a sibling unit by a shared
     * word.
     */
    private static boolean referencesPartialEnvironment(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs, String query) {
        for (SchedulingHandoffService.SchedulingHandoffView view : handoffs) {
            List<String> tokens = distinctiveTokens(
                    SchedulingQueryDetector.normalize(view.environmentName()));
            if (tokens.size() <= 1) {
                continue;
            }
            boolean mentionsPart = tokens.stream().anyMatch(token -> containsToken(query, token));
            boolean mentionsAll = tokens.stream().allMatch(token -> containsToken(query, token));
            if (mentionsPart && !mentionsAll) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesService(
            SchedulingHandoffService.SchedulingHandoffView view, String query) {
        for (String raw : List.of(nullToEmpty(view.serviceName()), nullToEmpty(view.serviceType()))) {
            String service = SchedulingQueryDetector.normalize(raw.replace('_', ' '));
            if (service.isEmpty()) {
                continue;
            }
            if (containsPhrase(query, service)) {
                return true;
            }
            String withoutDecor = service.startsWith("decor ")
                    ? service.substring("decor ".length()).trim() : "";
            if (!withoutDecor.isEmpty() && containsPhrase(query, withoutDecor)) {
                return true;
            }
            List<String> tokens = distinctiveTokens(service).stream()
                    .filter(token -> !"decor".equals(token))
                    .toList();
            if (!tokens.isEmpty() && tokens.stream().allMatch(token -> containsToken(query, token))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> distinctiveTokens(String normalized) {
        return java.util.Arrays.stream(normalized.split(" "))
                .filter(token -> token.length() >= 3 && !STOP_WORDS.contains(token))
                .toList();
    }

    private static boolean containsPhrase(String query, String phrase) {
        return (" " + query + " ").contains(" " + phrase + " ");
    }

    private static boolean containsToken(String query, String token) {
        return Pattern.compile("(?<![a-z0-9])" + Pattern.quote(token) + "s?(?![a-z0-9])")
                .matcher(query).find();
    }

    private static boolean mentionsSpecificUnit(String query) {
        Matcher unit = UNIT_PREFIX.matcher(query);
        while (unit.find()) {
            if (!GENERIC_QUALIFIERS.contains(unit.group(1))) {
                return true;
            }
        }
        Matcher agenda = AGENDA_QUALIFIER.matcher(query);
        while (agenda.find()) {
            if (!GENERIC_QUALIFIERS.contains(agenda.group(1))) {
                return true;
            }
        }
        return false;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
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
