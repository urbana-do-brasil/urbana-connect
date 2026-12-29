package br.com.urbana.connect.application.reception;

import java.util.List;

/**
 * Safe, customer-facing business rejection raised by the open-order tools. The
 * tool boundary translates it into the existing structured domain rejection;
 * technical details never reach Hermes or the customer.
 */
public final class OrderToolException extends IllegalArgumentException {
    private static final String CLARIFY = "ASK_FOR_CLARIFICATION";

    private final String code;
    private final String nextAction;
    private final List<String> missingFields;
    private final String customerMessage;

    public OrderToolException(String code, String nextAction, List<String> missingFields,
                              String customerMessage) {
        super(customerMessage);
        this.code = require(code, "ORDER_REJECTED");
        this.nextAction = require(nextAction, CLARIFY);
        this.missingFields = missingFields == null ? List.of() : List.copyOf(missingFields);
        this.customerMessage = require(customerMessage,
                "Preciso confirmar uma informação do pedido antes de continuar.");
    }

    public String code() { return code; }
    public String nextAction() { return nextAction; }
    public List<String> missingFields() { return missingFields; }
    public String customerMessage() { return customerMessage; }

    public static OrderToolException itemNumberRequired() {
        return new OrderToolException("ORDER_ITEM_REQUIRED", "ASK_FOR_ITEM_NUMBER",
                List.of("itemNumber"),
                "Qual item da lista você quer alterar ou remover? Responda pelo número.");
    }

    public static OrderToolException itemNotFound(int number) {
        return new OrderToolException("ORDER_ITEM_NOT_FOUND", "ASK_FOR_ITEM_NUMBER",
                List.of("itemNumber"),
                "Não encontrei o item " + number + " na lista atual. Pode me dizer o número correto?");
    }

    public static OrderToolException emptyOrder() {
        return new OrderToolException("ORDER_EMPTY", "ASK_FOR_ITEM", List.of(),
                "O pedido ainda não tem itens. Me diga o serviço e o ambiente que você quer adicionar.");
    }

    public static OrderToolException serviceRequired() {
        return new OrderToolException("SERVICE_NOT_CONFIRMED", "CONFIRM_SERVICE",
                List.of("serviceType"),
                "Qual serviço você quer incluir neste ambiente?");
    }

    public static OrderToolException environmentRequired() {
        return new OrderToolException("ENVIRONMENT_NOT_CONFIRMED", "ASK_FOR_ENVIRONMENT",
                List.of("environment"),
                "Qual ambiente você quer incluir no pedido?");
    }

    public static OrderToolException changeAmbiguous() {
        return new OrderToolException("ORDER_CHANGE_AMBIGUOUS", CLARIFY,
                List.of("itemNumber", "serviceType", "environment"),
                "O que você quer alterar nesse item: o serviço, o ambiente ou os dois?");
    }

    public static OrderToolException paymentMethodInvalid(boolean missing) {
        return new OrderToolException("PAYMENT_METHOD_INVALID", "ASK_FOR_PAYMENT_METHOD",
                missing ? List.of("method") : List.of(),
                "Para continuar, você prefere pagar via PIX ou cartão de crédito?");
    }

    public static OrderToolException orderAlreadyPaidChangeUnavailable() {
        return new OrderToolException("ORDER_ALREADY_PAID", "ASK_FOR_NEW_PURCHASE", List.of(),
                "Este pedido já foi pago e não pode ser alterado. Se quiser contratar outro ambiente, "
                        + "diga qual serviço e ambiente para abrir uma nova contratação.");
    }

    public static OrderToolException orderAlreadyPaid() {
        return new OrderToolException("ORDER_ALREADY_PAID", "ASK_FOR_NEW_PURCHASE", List.of(),
                "O pagamento deste pedido já foi confirmado e a ficha do ambiente (briefing) está liberada. "
                        + "Se quiser contratar outro ambiente, diga qual serviço e ambiente para abrir uma nova contratação.");
    }

    public static OrderToolException openOrderExists() {
        return new OrderToolException("OPEN_ORDER_EXISTS", CLARIFY, List.of(),
                "Você tem um pedido em aberto. Para não gerar outra cobrança, posso incluir este item "
                        + "nesse pedido ou você pode concluir o pedido atual antes de abrir outro.");
    }

    private static String require(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
