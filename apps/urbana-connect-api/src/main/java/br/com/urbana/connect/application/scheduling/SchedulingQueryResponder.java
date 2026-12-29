package br.com.urbana.connect.application.scheduling;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Renders the customer-facing answer to an agenda query from durable handoff
 * state. A booking link is returned only for a unit whose channel accepted the
 * send; pending or failed units receive an honest state and a safe recovery
 * path. The stored transcript version never contains the raw link.
 */
public final class SchedulingQueryResponder {
    public static final String NO_HANDOFF_MESSAGE =
            "A escolha de horário fica disponível depois da confirmação do pagamento e da aprovação da ficha. "
                    + "Ainda não há link da agenda confirmado para esta contratação.";

    private SchedulingQueryResponder() {
    }

    public static SchedulingQueryResponse respond(
            List<SchedulingHandoffService.SchedulingHandoffView> handoffs) {
        Map<String, SchedulingHandoffService.SchedulingHandoffView> latestByUnit = new LinkedHashMap<>();
        if (handoffs != null) {
            handoffs.stream()
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparing(
                            (SchedulingHandoffService.SchedulingHandoffView view) ->
                                    view.queuedAt() == null ? Instant.EPOCH : view.queuedAt())
                            .thenComparing(SchedulingHandoffService.SchedulingHandoffView::id))
                    .forEach(view -> latestByUnit.put(view.contractingUnitId(), view));
        }
        if (latestByUnit.isEmpty()) {
            return new SchedulingQueryResponse(NO_HANDOFF_MESSAGE, NO_HANDOFF_MESSAGE);
        }
        List<String> stored = new ArrayList<>();
        List<String> channel = new ArrayList<>();
        for (SchedulingHandoffService.SchedulingHandoffView view : latestByUnit.values()) {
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
        Map<String, SchedulingHandoffService.SchedulingHandoffView> latestByUnit = new LinkedHashMap<>();
        if (handoffs != null) {
            handoffs.stream()
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparing(
                            (SchedulingHandoffService.SchedulingHandoffView view) ->
                                    view.queuedAt() == null ? Instant.EPOCH : view.queuedAt())
                            .thenComparing(SchedulingHandoffService.SchedulingHandoffView::id))
                    .forEach(view -> latestByUnit.put(view.contractingUnitId(), view));
        }
        return latestByUnit.values().stream()
                .filter(view -> view.handoffReady() || view.sentAt() != null)
                .map(view -> new ConfirmedLink(unitLabel(view), view.bookingUrl()))
                .toList();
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
