package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.application.payment.OrderPaymentResult;
import br.com.urbana.connect.application.payment.OrderPaymentRouter;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ContractingOrderItem;
import br.com.urbana.connect.domain.reception.model.ContractingOrderRevision;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.CustomerFactGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable open-order workflow for the conversation. The model never receives
 * an identifier or a price it can choose: service names resolve through the
 * approved catalog, the environment is bound to the inbound evidence chosen by
 * the backend, and each item keeps its own acceptance evidence.
 */
public final class OpenOrderService {
    private static final String ORDER_PREFIX = "order-";

    private final CommercialPolicyService policy;
    private final ContractingOrderGateway orders;
    private final ReceptionConversationGateway conversations;
    private final TermsConsentAuditGateway audits;
    private final CustomerFactGateway facts;
    private final Clock clock;
    private OrderPaymentRouter payments;
    private PixCheckoutService pixCheckout;
    private FiscalDataService fiscalData;
    private ExclusiveOperation operations = ExclusiveOperation.unguarded();

    public OpenOrderService(CommercialPolicyService policy, ContractingOrderGateway orders,
                            ReceptionConversationGateway conversations,
                            TermsConsentAuditGateway audits, CustomerFactGateway facts, Clock clock) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.orders = Objects.requireNonNull(orders, "orders");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.audits = Objects.requireNonNull(audits, "audits");
        this.facts = Objects.requireNonNull(facts, "facts");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void setPaymentRouter(OrderPaymentRouter payments) {
        this.payments = payments;
    }

    public void setPixCheckoutService(PixCheckoutService pixCheckout) {
        this.pixCheckout = pixCheckout;
    }

    public void setFiscalDataService(FiscalDataService fiscalData) {
        this.fiscalData = fiscalData;
    }

    public void setOperations(ExclusiveOperation operations) {
        this.operations = operations;
    }

    public OrderView get(String contactId) {
        ReceptionConversation conversation = requireConversation(contactId);
        ContractingOrder order = currentOrder(conversation);
        boolean closed = isOrderClosed(conversation, order);
        return view(reconcile(order, conversation, clock.instant()), false, closed);
    }

    private ContractingOrder currentOrder(ReceptionConversation conversation) {
        return orders.findByConversationId(conversation.id())
                .orElseGet(() -> ContractingOrder.open(ORDER_PREFIX + conversation.id(),
                        conversation.id(), conversation.contactId(), clock.instant()));
    }

    public enum OrderState { OPEN, PAYMENT_PENDING, PAID }

    public record Consultation(OrderView order, OrderState state) { }

    public Consultation consult(String contactId) {
        ReceptionConversation conversation = requireConversation(contactId);
        ContractingOrder order = currentOrder(conversation);
        if (isOrderClosed(conversation, order)) {
            return new Consultation(view(order, false, true), OrderState.PAID);
        }
        if (payments != null && payments.hasActivePayment(order)) {
            return new Consultation(view(order), OrderState.PAYMENT_PENDING);
        }
        return new Consultation(view(reconcile(order, conversation, clock.instant())), OrderState.OPEN);
    }

    public OrderView addItem(String contactId, String serviceType, String serviceName,
                             String environmentLabel, String environmentSourceMessageId,
                             String contractingUnitId, Instant now) {
        return addItem(contactId, new ItemRequest(serviceType, serviceName, environmentLabel,
                environmentSourceMessageId, contractingUnitId), null, now);
    }

    public record ItemRequest(String serviceType, String serviceName, String environmentLabel,
                              String environmentSourceMessageId, String contractingUnitId) { }

    public OrderView addItem(String contactId, ItemRequest item, String orderIntent, Instant now) {
        return operations.run(ExclusiveOperation.paymentKey(contactId),
                () -> addItemLocked(contactId, item, orderIntent, now));
    }

    private OrderView addItemLocked(String contactId, ItemRequest item, String orderIntent, Instant now) {
        ReceptionConversation conversation = requireConversation(contactId);
        Optional<ContractingOrder> existing = orders.findByConversationId(conversation.id());
        String intent = normalizeIntent(orderIntent);
        boolean addToOpen = "ADD_TO_OPEN_ORDER".equals(intent);
        boolean newContract = "NEW_CONTRACT".equals(intent);
        boolean hasItems = existing.filter(order -> !order.empty()).isPresent();
        boolean closed = hasItems && isOrderClosed(conversation, existing.orElseThrow());
        boolean startNew = false;
        ContractingOrder order;
        if (closed) {
            if (addToOpen) {
                throw OrderToolException.orderAlreadyPaidChangeUnavailable();
            }
            order = ContractingOrder.open(nextOrderId(conversation), conversation.id(), contactId, now);
            startNew = true;
        } else {
            if (hasItems && newContract) {
                throw OrderToolException.openOrderExists();
            }
            order = existing.orElseGet(() -> ContractingOrder.open(
                    ORDER_PREFIX + conversation.id(), conversation.id(), contactId, now));
        }
        FacadeScope.requireUnit(item.serviceType(), item.environmentLabel());
        try {
            order = order.addItem(UUID.randomUUID().toString(), item.serviceType(), item.serviceName(),
                    item.environmentLabel(), item.environmentSourceMessageId(), item.contractingUnitId(),
                    price(item.serviceType()), now);
        } catch (IllegalArgumentException rejection) {
            throw new OrderToolException("ORDER_ITEM_ALREADY_EXISTS", "ASK_FOR_CLARIFICATION",
                    List.of("environment"),
                    "Esse ambiente já está na lista. Você quer alterar o item existente ou adicionar outro ambiente?");
        }
        if (!startNew) {
            closePaymentForRevision(conversation, existing.orElse(null), now);
        }
        boolean persisted = existing.isPresent() && !startNew;
        ContractingOrder saved = persisted
                ? orders.saveExpected(order, order.version() - 1)
                : orders.save(order);
        resetConversationForItem(conversation, item.contractingUnitId(), item.environmentLabel(),
                item.environmentSourceMessageId(), item.serviceType(), now);
        return view(saved, startNew);
    }

    private static String normalizeIntent(String orderIntent) {
        if (orderIntent == null || orderIntent.isBlank()) {
            return null;
        }
        String normalized = orderIntent.trim().toUpperCase(Locale.ROOT);
        if (!"ADD_TO_OPEN_ORDER".equals(normalized) && !"NEW_CONTRACT".equals(normalized)) {
            throw new OrderToolException("ORDER_INTENT_INVALID", "ASK_FOR_CLARIFICATION", List.of(),
                    "Você quer incluir este serviço no pedido em aberto ou abrir uma nova contratação?");
        }
        return normalized;
    }

    private String nextOrderId(ReceptionConversation conversation) {
        int next = orders.findAllByConversationId(conversation.id()).size() + 1;
        return ORDER_PREFIX + conversation.id() + "-" + next;
    }

    private boolean isOrderClosed(ReceptionConversation conversation, ContractingOrder order) {
        if (order == null || order.empty()) {
            return false;
        }
        if (payments != null) {
            return payments.isOrderClosed(conversation, order);
        }
        return conversation.paymentStatus() == PaymentStatus.CONFIRMED;
    }

    public OrderView changeItem(String contactId, int itemNumber, String serviceType,
                                String serviceName, String environmentLabel,
                                String environmentSourceMessageId, String contractingUnitId,
                                Instant now) {
        return operations.run(ExclusiveOperation.paymentKey(contactId), () -> changeItemLocked(contactId, itemNumber, serviceType,
                serviceName, environmentLabel, environmentSourceMessageId, contractingUnitId, now));
    }

    private OrderView changeItemLocked(String contactId, int itemNumber, String serviceType,
                                      String serviceName, String environmentLabel,
                                      String environmentSourceMessageId, String contractingUnitId, Instant now) {
        ReceptionConversation conversation = requireConversation(contactId);
        ContractingOrder order = requireOrderForMutation(conversation, now).order();
        requireEditable(conversation, order);
        if (itemNumber < 1 || itemNumber > order.items().size()) {
            throw OrderToolException.itemNotFound(itemNumber);
        }
        ContractingOrderItem previous = order.items().get(itemNumber - 1);
        String nextServiceType = serviceType == null ? previous.serviceType() : serviceType;
        String nextServiceName = serviceName == null ? previous.serviceName() : serviceName;
        String nextEnvironment = environmentLabel == null ? previous.environmentLabel() : environmentLabel;
        String nextSource = environmentSourceMessageId == null
                ? previous.environmentSourceMessageId() : environmentSourceMessageId;
        String nextUnit = contractingUnitId == null ? previous.contractingUnitId() : contractingUnitId;
        FacadeScope.requireUnit(nextServiceType, nextEnvironment);
        BigDecimal nextAmount = price(nextServiceType);
        try {
            order = order.changeItem(itemNumber, nextServiceType, nextServiceName,
                    nextEnvironment, nextSource, nextUnit, nextAmount, now);
        } catch (IllegalArgumentException rejection) {
            throw new OrderToolException("ORDER_CHANGE_CONFLICT", "ASK_FOR_CLARIFICATION",
                    List.of("itemNumber"),
                    "Não consegui aplicar essa alteração. Pode confirmar o número do item e o ambiente?");
        }
        closePaymentForRevision(conversation, orders.findById(order.id()).orElse(null), now);
        ContractingOrder saved = orders.saveExpected(order, order.version() - 1);
        resetConversationForItem(conversation, nextUnit, nextEnvironment, nextSource,
                nextServiceType, now);
        return view(saved);
    }

    public OrderView removeItem(String contactId, int itemNumber, Instant now) {
        return operations.run(ExclusiveOperation.paymentKey(contactId), () -> removeItemLocked(contactId, itemNumber, now));
    }

    private OrderView removeItemLocked(String contactId, int itemNumber, Instant now) {
        ReceptionConversation conversation = requireConversation(contactId);
        ContractingOrder order = requireOrderForMutation(conversation, now).order();
        requireEditable(conversation, order);
        if (itemNumber < 1 || itemNumber > order.items().size()) {
            throw OrderToolException.itemNotFound(itemNumber);
        }
        ContractingOrder beforeRemoval = order;
        order = order.removeItem(itemNumber, now);
        closePaymentForRevision(conversation, beforeRemoval, now);
        ContractingOrder saved = orders.saveExpected(order, order.version() - 1);
        resetConversation(conversation, now);
        return view(saved);
    }

    public PaymentOutcome preparePayment(String contactId, String method, Instant now) {
        return operations.run(ExclusiveOperation.paymentKey(contactId), () -> preparePaymentLocked(contactId, method, now));
    }

    public void prepareFiscalCheckout(String contactId, String conversationId, String orderId,
                                      long revision, Instant now) {
        ReceptionConversation conversation = requireConversation(contactId);
        ContractingOrder order = orders.findByConversationId(conversation.id())
                .orElseThrow(() -> new IllegalStateException("order checkout is unavailable"));
        if (orderId == null || orderId.isBlank()
                || !conversation.id().equals(conversationId)
                || !order.id().equals(orderId)
                || order.revision() != revision) {
            throw new IllegalStateException("order changed after the checkout link was issued");
        }
        order = reconcile(order, conversation, now);
        if (!order.allAccepted() || order.items().stream().anyMatch(item -> !hasCurrentTerms(item))) {
            throw new IllegalStateException("order changed after the checkout link was issued");
        }
        ContractingOrderItem item = order.items().stream()
                .filter(candidate -> candidate.contractingUnitId().equals(conversation.contractingUnitId()))
                .findFirst().orElse(order.items().getLast());
        if (conversation.termsStatus() != TermsStatus.ACCEPTED
                || !item.termsPresentationId().equals(conversation.activeTermsConsentId())) {
            projectAcceptedItem(conversation, item, now);
        }
    }

    private PaymentOutcome preparePaymentLocked(String contactId, String method, Instant now) {
        ReceptionConversation conversation = requireConversation(contactId);
        ContractingOrder order = requireOrderForMutation(conversation, now).order();
        if (order.empty()) {
            throw OrderToolException.emptyOrder();
        }
        if (isOrderClosed(conversation, order)) {
            throw OrderToolException.orderAlreadyPaid();
        }
        order.items().forEach(item -> FacadeScope.requireUnit(item.serviceType(), item.environmentLabel()));
        PaymentMethod paymentMethod = paymentMethod(method);
        ContractingOrder repriced = refreshPrices(order, conversation, now);
        boolean priceChanged = repriced != order;
        order = reconcile(refreshTerms(repriced, conversation, now), conversation, now);
        order.items().forEach(item -> policy.termsPolicy()
                .requireApprovedVersion(item.serviceType(), policy.termsUrl(item.serviceType())));

        if (!order.allAccepted()) {
            TermsPresentation presentation = presentNextTerms(conversation, order, now);
            String warning = priceChanged
                    ? "O preço do catálogo mudou. Atualizei o resumo; preciso de novo aceite por item. "
                    : "";
            return new PaymentOutcome("ACCEPTANCE_REQUIRED", view(order), presentation.itemNumber(),
                    presentation.termsUrl(), warning + presentation.customerMessage(), priceChanged, null);
        }

        if (payments == null || !payments.enabled()) {
            throw new PaymentProviderUnavailableException("order payment is disabled");
        }
        if (order.items().size() == 1) {
            conversation = projectAcceptedItem(conversation, order.items().getFirst(), now);
        }
        if (pixCheckout != null && pixCheckout.enabled() && fiscalData != null) {
            fiscalData.requireReady(conversation);
        }
        OrderPaymentResult result = payments.createOrResume(conversation, order,
                paymentMethod.providerBillingType(), now);
        return new PaymentOutcome(result.status(), view(order), null, null,
                paymentCustomerMessage(result), false, result);
    }

    private ReceptionConversation projectAcceptedItem(ReceptionConversation conversation,
                                                      ContractingOrderItem item, Instant now) {
        ReceptionConversation projected = conversation.projectAcceptedOrderItem(
                item.contractingUnitId(), item.environmentLabel(), item.environmentSourceMessageId(),
                item.serviceType(), item.termsPresentationId(), now);
        return projected == conversation ? conversation : conversations.saveExpected(projected, conversation.version());
    }

    private TermsPresentation presentNextTerms(ReceptionConversation conversation,
                                               ContractingOrder order, Instant now) {
        int number = order.nextAcceptanceNumber().orElseThrow();
        ContractingOrderItem item = order.items().get(number - 1);
        ReceptionConversation bound = conversation.resetForOrderItem(item.contractingUnitId(),
                item.environmentLabel(), item.environmentSourceMessageId(), item.serviceType(), now);
        bound = conversations.saveExpected(bound, conversation.version());
        ReceptionConversation presented = policy.presentTerms(bound,
                facts.findByContactId(order.contactId()), now);
        if (presented != bound) {
            presented = conversations.saveExpected(presented, bound.version());
        }
        String url = policy.termsUrl(item.serviceType());
        String message = "Antes de pagar, preciso do seu aceite dos termos do item " + number
                + " (" + item.serviceName() + " — " + item.environmentLabel() + "). "
                + "Leia em " + url + " e responda Aceito para este item.";
        if (order.items().stream().anyMatch(line -> FacadeScope.applies(line.serviceType()))) {
            message = order.summary() + "\n\n" + message;
        }
        return new TermsPresentation(number, url, message);
    }

    private ContractingOrder reconcile(ContractingOrder order, ReceptionConversation conversation,
                                       Instant now) {
        List<ContractingOrder.Acceptance> acceptances = new ArrayList<>();
        for (int index = 0; index < order.items().size(); index++) {
            ContractingOrderItem item = order.items().get(index);
            if (item.accepted()) {
                continue;
            }
            Optional<TermsConsentAudit> found = audits.findLatestAccepted(conversation.id(),
                    item.contractingUnitId());
            if (found.isEmpty()) {
                continue;
            }
            TermsConsentAudit audit = found.orElseThrow();
            if (audit.acceptedAt() == null || audit.acceptedAt().isAfter(now)
                    || audit.presentedAt() == null
                    || audit.presentedAt().isBefore(item.acceptanceRequiredSince())
                    || audit.acceptedAt().isBefore(item.acceptanceRequiredSince())
                    || !item.serviceType().equals(audit.serviceType())
                    || !item.matchesEnvironment(audit.environmentLabelSnapshot())
                    || !policy.termsUrl(item.serviceType()).equals(audit.termsResource())
                    || !policy.isCurrentTerms(audit.serviceType(), audit.termsResource(), audit.termsVersion())) {
                continue;
            }
            acceptances.add(new ContractingOrder.Acceptance(index + 1, audit.presentationId(),
                    audit.termsResource(), audit.acceptedAt()));
        }
        if (acceptances.isEmpty()) {
            return order;
        }
        ContractingOrder accepted = order.acceptAll(acceptances, now);
        return orders.saveExpected(accepted, order.version());
    }

    private boolean hasCurrentTerms(ContractingOrderItem item) {
        if (item.termsPresentationId() == null
                || !policy.termsUrl(item.serviceType()).equals(item.termsResource())) {
            return false;
        }
        return audits.findByPresentationId(item.termsPresentationId())
                .filter(audit -> audit.status() == TermsConsentStatus.ACCEPTED)
                .filter(audit -> item.serviceType().equals(audit.serviceType()))
                .filter(audit -> item.termsResource().equals(audit.termsResource()))
                .map(audit -> policy.isCurrentTerms(
                        item.serviceType(), audit.termsResource(), audit.termsVersion()))
                .orElse(false);
    }

    private ContractingOrder refreshTerms(ContractingOrder order, ReceptionConversation conversation, Instant now) {
        Map<String, String> resources = new LinkedHashMap<>();
        for (ContractingOrderItem item : order.items()) {
            resources.put(item.serviceType(), policy.termsUrl(item.serviceType()));
        }
        ContractingOrder refreshed = order.refreshTerms(resources, now);
        if (refreshed == order) {
            return order;
        }
        closePaymentForRevision(conversation, order, now);
        return orders.saveExpected(refreshed, order.version());
    }

    private ContractingOrder refreshPrices(ContractingOrder order, ReceptionConversation conversation, Instant now) {
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        for (ContractingOrderItem item : order.items()) {
            prices.put(item.serviceType(), price(item.serviceType()));
        }
        ContractingOrder refreshed = order.reprice(prices, now);
        if (refreshed == order) {
            return order;
        }
        closePaymentForRevision(conversation, order, now);
        return orders.saveExpected(refreshed, order.version());
    }

    private void closePaymentForRevision(ReceptionConversation conversation, ContractingOrder order, Instant now) {
        if (payments != null) {
            payments.closeForOrderRevision(conversation, order, now);
        }
    }

    private void requireEditable(ReceptionConversation conversation, ContractingOrder order) {
        if (isOrderClosed(conversation, order)) {
            throw OrderToolException.orderAlreadyPaidChangeUnavailable();
        }
    }

    private OrderDraft requireOrderForMutation(ReceptionConversation conversation, Instant now) {
        Optional<ContractingOrder> existing = orders.findByConversationId(conversation.id());
        ContractingOrder order = existing.orElseGet(() -> ContractingOrder.open(
                ORDER_PREFIX + conversation.id(), conversation.id(), conversation.contactId(), now));
        return new OrderDraft(order, existing.isPresent());
    }

    private void resetConversation(ReceptionConversation conversation, Instant now) {
        ReceptionConversation reset = conversation.resetForOrderReview(now);
        conversations.saveExpected(reset, conversation.version());
    }

    /**
     * Binds the single-unit projection to the item that was just added or
     * changed, so a later environment confirmation cannot move the terms
     * acceptance away from the order item.
     */
    private void resetConversationForItem(ReceptionConversation conversation, String unitId,
                                          String label, String source, String service, Instant now) {
        ReceptionConversation reset = conversation.resetForOrderItem(unitId, label, source, service, now);
        conversations.saveExpected(reset, conversation.version());
    }

    private ReceptionConversation requireConversation(String contactId) {
        return conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalStateException("conversation does not exist"));
    }

    private BigDecimal price(String serviceType) {
        BigDecimal price = policy.service(serviceType).price();
        if (price == null || price.signum() <= 0) {
            throw new IllegalStateException("approved service price is not configured");
        }
        return price.setScale(2, RoundingMode.HALF_UP);
    }

    private static PaymentMethod paymentMethod(String method) {
        try {
            return PaymentMethod.from(method);
        } catch (IllegalArgumentException invalid) {
            throw new OrderToolException("PAYMENT_METHOD_INVALID", "ASK_FOR_PAYMENT_METHOD",
                    method == null || method.isBlank() ? List.of("method") : List.of(),
                    "Para continuar, você prefere pagar via PIX ou cartão de crédito?");
        }
    }

    private static String paymentCustomerMessage(OrderPaymentResult result) {
        if (result.released()) {
            return "O pagamento já foi confirmado e as fichas do ambiente (briefing) estão liberadas.";
        }
        if (result.requiresHumanReview()) {
            return "O pagamento precisa de uma conferência antes de continuar.";
        }
        return "Pagamento gerado para o resumo aprovado. A confirmação é automática; "
                + "a ficha do ambiente (briefing) de cada item será liberada após o pagamento integral da cobrança.";
    }

    private OrderView view(ContractingOrder order) {
        return view(order, false, false);
    }

    private OrderView view(ContractingOrder order, boolean newPurchase) {
        return view(order, newPurchase, false);
    }

    private OrderView view(ContractingOrder order, boolean newPurchase,
                           boolean preserveHistoricalAcceptance) {
        List<OrderView.Item> items = new ArrayList<>();
        for (int index = 0; index < order.items().size(); index++) {
            ContractingOrderItem item = order.items().get(index);
            boolean accepted = item.accepted()
                    && (preserveHistoricalAcceptance || hasCurrentTerms(item));
            items.add(new OrderView.Item(index + 1, item.itemId(), item.serviceType(),
                    item.serviceName(), item.environmentLabel(), item.amount(), accepted,
                    accepted ? item.termsPresentationId() : null, accepted ? item.acceptedAt() : null));
        }
        List<OrderView.Revision> history = order.history().stream()
                .map(OpenOrderService::revision).toList();
        Integer nextAcceptance = items.stream().filter(item -> !item.accepted())
                .map(OrderView.Item::number).findFirst().orElse(null);
        return new OrderView(items, order.total(), order.summary(), !items.isEmpty() && nextAcceptance == null,
                nextAcceptance, order.revision(), history, newPurchase, order.id());
    }

    private static OrderView.Revision revision(ContractingOrderRevision revision) {
        return new OrderView.Revision(revision.revision(), revision.changeType(), revision.summary(),
                revision.total(), revision.recordedAt());
    }

    public static String contractingUnitId(String conversationId, String sourceMessageId, String label) {
        try {
            String canonicalLabel = label == null ? "" : label.trim().toLowerCase(Locale.ROOT)
                    .replaceAll("\\s+", " ");
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                    (conversationId + ":" + sourceMessageId + ":" + canonicalLabel)
                            .getBytes(StandardCharsets.UTF_8));
            return "unit_" + java.util.HexFormat.of().formatHex(hash, 0, 16);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public record OrderView(
            List<Item> items,
            BigDecimal total,
            String summary,
            boolean allAccepted,
            Integer nextAcceptanceItemNumber,
            long revision,
            List<Revision> history,
            boolean newPurchase,
            String orderId) {
        public OrderView(List<Item> items, BigDecimal total, String summary, boolean allAccepted,
                         Integer nextAcceptanceItemNumber, long revision, List<Revision> history) {
            this(items, total, summary, allAccepted, nextAcceptanceItemNumber, revision, history, false, null);
        }

        public OrderView(List<Item> items, BigDecimal total, String summary, boolean allAccepted,
                         Integer nextAcceptanceItemNumber, long revision, List<Revision> history,
                         boolean newPurchase) {
            this(items, total, summary, allAccepted, nextAcceptanceItemNumber, revision, history,
                    newPurchase, null);
        }

        public record Item(int number, String itemId, String serviceType, String serviceName,
                           String environmentLabel, BigDecimal amount, boolean accepted,
                           String termsPresentationId, Instant acceptedAt) { }

        public record Revision(long revision, String changeType, String summary, BigDecimal total,
                               Instant recordedAt) { }
    }

    public record PaymentOutcome(
            String status,
            OrderView order,
            Integer itemNumber,
            String termsUrl,
            String customerMessage,
            boolean priceChanged,
            OrderPaymentResult payment) { }

    private record TermsPresentation(int itemNumber, String termsUrl, String customerMessage) { }

    private record OrderDraft(ContractingOrder order, boolean persisted) { }
}
