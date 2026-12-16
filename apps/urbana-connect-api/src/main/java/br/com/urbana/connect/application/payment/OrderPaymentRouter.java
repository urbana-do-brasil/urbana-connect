package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeCancellationRequiresReviewException;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ContractingOrderItem;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Routes one durable open order to exactly one active provider charge.
 *
 * <p>One item keeps the existing single-unit checkout; two or more items use
 * the itemized joint charge. A route change first creates the replacement and
 * then removes or supersedes every payable charge from the previous route. If
 * a previous charge cannot be deactivated, the replacement is compensated and
 * the old charge is blocked for human review instead of leaving two payable
 * charges for the same order.</p>
 */
public class OrderPaymentRouter {
    private final PixCheckoutService pixCheckout;
    private final JointChargeService jointChargesService;
    private final PaymentChargeGateway charges;
    private final JointChargeGateway jointCharges;
    private final AsaasPaymentGateway asaas;
    private final ReceptionConversationGateway conversations;
    private final Clock clock;

    public OrderPaymentRouter(PixCheckoutService pixCheckout, JointChargeService jointChargesService,
                              PaymentChargeGateway charges, JointChargeGateway jointCharges,
                              AsaasPaymentGateway asaas, ReceptionConversationGateway conversations,
                              Clock clock) {
        this.pixCheckout = Objects.requireNonNull(pixCheckout, "pixCheckout");
        this.jointChargesService = Objects.requireNonNull(jointChargesService, "jointChargesService");
        this.charges = Objects.requireNonNull(charges, "charges");
        this.jointCharges = Objects.requireNonNull(jointCharges, "jointCharges");
        this.asaas = Objects.requireNonNull(asaas, "asaas");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public boolean enabled() {
        return pixCheckout.enabled() || jointChargesService.enabled();
    }

    /** Cancels the previous payable order before a new scope is persisted. */
    public void closeForOrderRevision(ReceptionConversation conversation, Instant now) {
        closeForOrderRevision(conversation, null, now);
    }

    /**
     * Cancels only the payable charges that belong to this order. Paid units of
     * an earlier purchase in the same conversation are historical evidence and
     * must stay untouched.
     */
    public void closeForOrderRevision(ReceptionConversation conversation, ContractingOrder order, Instant now) {
        requireResolvedCheckouts(conversation);
        Set<String> orderUnits = order == null ? null : unitIds(order);
        JointCharge joint = order == null
                ? jointCharges.findCurrentByContactId(conversation.contactId())
                    .filter(charge -> conversation.id().equals(charge.conversationId()))
                    .orElse(null)
                : currentJointForOrder(order)
                    .filter(charge -> conversation.id().equals(charge.conversationId()))
                    .orElse(null);
        requireJointCanBeReplaced(joint);
        List<PaymentCharge> units = charges.findByConversationId(conversation.id()).stream()
                .filter(PaymentCharge::current)
                .filter(charge -> orderUnits == null || orderUnits.contains(charge.contractingUnitId()))
                .toList();
        if (units.stream().anyMatch(charge -> charge.status() == PaymentChargeStatus.RELEASED
                || charge.status() == PaymentChargeStatus.PENDING_CREATION
                || charge.requiresHumanReview())) {
            throw new IllegalStateException("the previous unit charge requires review before changing the order");
        }
        List<PaymentCharge> payable = units.stream().filter(PaymentCharge::awaitingPayment).toList();
        if (!payable.isEmpty() && !asaas.supportsCancellation()) {
            throw new PaymentProviderUnavailableException("the payment provider cannot deactivate the previous unit charge");
        }
        closeJoint(joint, now);
        for (PaymentCharge charge : payable) {
            closeUnitForMethodSwitch(charge, now);
        }
    }

    /**
     * True when an order already has a released provider charge (or a legacy
     * confirmed payment). Such an order cannot be edited or charged again; a
     * new purchase needs its own order and charge documents.
     */
    public boolean isOrderClosed(ReceptionConversation conversation, ContractingOrder order) {
        if (order == null || order.empty()) {
            return false;
        }
        if (conversation.paymentStatus() == PaymentStatus.CONFIRMED) {
            return true;
        }
        Set<String> units = unitIds(order);
        boolean singleReleased = charges.findByConversationId(conversation.id()).stream()
                .anyMatch(charge -> units.contains(charge.contractingUnitId())
                        && charge.status() == PaymentChargeStatus.RELEASED);
        if (singleReleased) {
            return true;
        }
        return currentJointForOrder(order).filter(JointCharge::released).isPresent()
                || jointCharges.findByContactId(conversation.contactId()).stream()
                    .anyMatch(charge -> charge.released() && overlaps(charge, units));
    }

    private static Set<String> unitIds(ContractingOrder order) {
        Set<String> units = new LinkedHashSet<>();
        for (ContractingOrderItem item : order.items()) {
            units.add(item.contractingUnitId());
        }
        return units;
    }

    public boolean hasActivePayment(ContractingOrder order) {
        if (currentJointForOrder(order).filter(charge ->
                charge.status() != JointChargeStatus.CREATION_FAILED).isPresent()) {
            return true;
        }
        Set<String> units = unitIds(order);
        return charges.findByConversationId(order.conversationId()).stream()
                .filter(PaymentCharge::current)
                .filter(charge -> units.contains(charge.contractingUnitId()))
                .anyMatch(charge -> charge.status() != PaymentChargeStatus.CREATION_FAILED);
    }

    private static boolean overlaps(JointCharge charge, Set<String> units) {
        return charge.items().stream().anyMatch(item -> units.contains(item.contractingUnitId()));
    }

    private java.util.Optional<JointCharge> currentJointForOrder(ContractingOrder order) {
        return jointCharges.findCurrentForOrder(order.contactId(), unitIds(order));
    }

    public OrderPaymentResult createOrResume(ReceptionConversation conversation, ContractingOrder order,
                                             String method, Instant now) {
        Objects.requireNonNull(conversation, "conversation");
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(now, "now");
        if (order.empty()) {
            throw new IllegalStateException("an empty order cannot be charged");
        }
        if (!order.allAccepted()) {
            throw new IllegalStateException("every order item requires current accepted terms");
        }
        requireResolvedCheckouts(conversation);
        PaymentMethod paymentMethod = PaymentMethod.from(method);
        if (order.items().size() == 1) {
            return singleUnit(conversation, order, order.items().getFirst(), paymentMethod, now);
        }
        return joint(conversation, order, paymentMethod, now);
    }

    private void requireResolvedCheckouts(ReceptionConversation conversation) {
        CheckoutReconciliation.requireResolved(charges.findByConversationId(conversation.id()),
                jointCharges.findByContactId(conversation.contactId()));
    }

    private OrderPaymentResult singleUnit(ReceptionConversation conversation, ContractingOrder order,
                                          ContractingOrderItem item, PaymentMethod method, Instant now) {
        JointCharge currentJoint = currentJointForOrder(order).orElse(null);
        requireJointCanBeReplaced(currentJoint);
        PaymentCharge currentUnit = charges.findCurrentByContractingUnitId(item.contractingUnitId())
                .orElse(null);
        if (currentUnit != null && currentUnit.status() == PaymentChargeStatus.RELEASED) {
            throw new IllegalStateException("briefing is already released for this order");
        }

        closeJoint(currentJoint, now);
        closeOtherUnits(order, item.contractingUnitId(), now);
        ReceptionConversation projection = projectUnit(conversation, item, now);
        PaymentCharge methodSwitchPrevious = null;
        if (currentUnit != null && !currentUnit.uses(method)) {
            methodSwitchPrevious = closeUnitForMethodSwitch(currentUnit, now);
        }
        PixCheckoutResult result = pixCheckout.createOrResume(projection,
                method.providerBillingType(), now);
        if (methodSwitchPrevious != null) {
            charges.save(methodSwitchPrevious.supersede(result.chargeId(), now));
        }
        return singleResult(result, order, item, now);
    }

    private OrderPaymentResult joint(ReceptionConversation conversation, ContractingOrder order,
                                     PaymentMethod method, Instant now) {
        JointCharge currentJoint = currentJointForOrder(order).orElse(null);
        if (currentJoint != null && currentJoint.released()) {
            throw new IllegalStateException("briefing is already released for this joint charge");
        }
        List<String> presentationIds = order.items().stream()
                .map(ContractingOrderItem::termsPresentationId)
                .toList();
        closeOtherUnits(order, null, now);
        JointChargeResult result = jointChargesService.createOrResume(conversation, presentationIds,
                method.providerBillingType(), now);
        return jointResult(result, order, method.providerBillingType());
    }

    private ReceptionConversation projectUnit(ReceptionConversation conversation,
                                              ContractingOrderItem item, Instant now) {
        ReceptionConversation projected = conversation.projectAcceptedOrderItem(
                item.contractingUnitId(), item.environmentLabel(),
                item.environmentSourceMessageId(), item.serviceType(),
                item.termsPresentationId(), now);
        return projected == conversation ? conversation
                : conversations.saveExpected(projected, conversation.version());
    }

    private void requireJointCanBeReplaced(JointCharge joint) {
        if (joint == null) {
            return;
        }
        if (joint.status() == JointChargeStatus.RELEASED) {
            throw new IllegalStateException("briefing is already released for this order");
        }
        if (joint.status() != JointChargeStatus.AWAITING_PAYMENT) {
            throw new IllegalStateException(
                    "the previous joint charge requires human review before a new charge");
        }
        if (!asaas.supportsCancellation()) {
            throw new PaymentProviderUnavailableException(
                    "the payment provider cannot deactivate the superseded joint charge");
        }
    }

    private PaymentCharge closeUnitForMethodSwitch(PaymentCharge previous, Instant now) {
        if (previous.status() == PaymentChargeStatus.RELEASED) {
            throw new IllegalStateException("briefing is already released for this order");
        }
        if (previous.status() != PaymentChargeStatus.AWAITING_PAYMENT) {
            throw new IllegalStateException(
                    "the previous unit charge requires human review before a new charge");
        }
        if (!asaas.supportsCancellation()) {
            throw new PaymentProviderUnavailableException(
                    "the payment provider cannot deactivate the previous payment method");
        }
        try {
            ProviderChargeCancellation.cancel(asaas, previous.providerChargeId(), previous.billingType());
        } catch (RuntimeException failure) {
            charges.save(previous.markReview("PAYMENT_METHOD_CHANGE_CANCELLATION_FAILED",
                    previous.providerStatus(), now));
            throw new JointChargeCancellationRequiresReviewException(
                    "the previous payment method could not be deactivated", failure);
        }
        return charges.save(previous.supersede(previous.id(), now));
    }

    private void closeJoint(JointCharge previous, Instant now) {
        if (previous == null) {
            return;
        }
        try {
            ProviderChargeCancellation.cancel(asaas, previous.providerChargeId(), previous.billingType());
        } catch (RuntimeException failure) {
            jointCharges.save(previous.markReview("SUPERSEDED_CHARGE_CANCELLATION_FAILED",
                    previous.providerStatus(), now));
            throw new JointChargeCancellationRequiresReviewException(
                    "the superseded joint charge could not be deactivated", failure);
        }
        jointCharges.save(previous.supersede(previous.id(), now));
    }

    private void closeOtherUnits(ContractingOrder order, String keptUnitId, Instant now) {
        Set<String> orderUnits = unitIds(order);
        List<PaymentCharge> previous = new ArrayList<>();
        for (PaymentCharge charge : charges.findByConversationId(order.conversationId())) {
            if (!charge.current() || Objects.equals(charge.contractingUnitId(), keptUnitId)
                    || !orderUnits.contains(charge.contractingUnitId())) {
                continue;
            }
            if (charge.status() == PaymentChargeStatus.RELEASED) {
                throw new IllegalStateException("briefing is already released for this order");
            }
            if (charge.status() == PaymentChargeStatus.PENDING_CREATION || charge.requiresHumanReview()) {
                throw new IllegalStateException("a previous unit charge must be resolved before continuing");
            }
            if (charge.status() == PaymentChargeStatus.AWAITING_PAYMENT) {
                previous.add(charge);
            }
        }
        if (!previous.isEmpty() && !asaas.supportsCancellation()) {
            throw new PaymentProviderUnavailableException(
                    "the payment provider cannot replace the previous unit charge");
        }
        for (PaymentCharge charge : previous) {
            closeUnitForMethodSwitch(charge, now);
        }
    }

    private OrderPaymentResult singleResult(PixCheckoutResult result, ContractingOrder order,
                                            ContractingOrderItem item, Instant now) {
        String status = result.requiresHumanReview() ? "REVIEW_REQUIRED"
                : result.status() == null ? "AWAITING_PAYMENT" : result.status();
        boolean released = "RELEASED".equals(status);
        return new OrderPaymentResult("SINGLE_UNIT", status, result.chargeId(),
                result.providerChargeId(), result.amount(), result.billingType(), result.invoiceUrl(),
                result.pixPayload(), result.pixExpiresAt(), order.summary(), result.duplicate(),
                released, result.requiresHumanReview(), null,
                List.of(new OrderPaymentResult.Item(1, item.serviceType(), item.serviceName(),
                        item.environmentLabel(), item.amount(), result.briefingUrl(), released)));
    }

    private OrderPaymentResult jointResult(JointChargeResult result, ContractingOrder order,
                                           String billingType) {
        List<OrderPaymentResult.Item> items = new ArrayList<>();
        for (int index = 0; index < result.items().size(); index++) {
            JointChargeResult.Item item = result.items().get(index);
            items.add(new OrderPaymentResult.Item(index + 1, item.serviceType(), item.serviceName(),
                    item.environmentLabel(), item.amount(), item.briefingUrl(), item.released()));
        }
        return new OrderPaymentResult("JOINT", result.status(), result.chargeId(),
                result.providerChargeId(), result.totalAmount(), billingType, result.invoiceUrl(),
                result.pixPayload(), result.pixExpiresAt(), order.summary(), result.duplicate(),
                result.released(), result.requiresHumanReview(), result.reviewReason(), items);
    }
}
