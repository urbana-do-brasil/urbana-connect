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
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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
        JointCharge joint = jointCharges.findCurrentByContactId(conversation.contactId())
                .filter(charge -> conversation.id().equals(charge.conversationId()))
                .orElse(null);
        requireJointCanBeReplaced(joint);
        List<PaymentCharge> units = charges.findByConversationId(conversation.id()).stream()
                .filter(PaymentCharge::current)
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
        cancelJointForSingle(joint, null, now);
        for (PaymentCharge charge : payable) {
            closeUnitForMethodSwitch(charge, now);
        }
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
        PaymentMethod paymentMethod = PaymentMethod.from(method);
        if (order.items().size() == 1) {
            return singleUnit(conversation, order, order.items().getFirst(), paymentMethod, now);
        }
        return joint(conversation, order, paymentMethod, now);
    }

    private OrderPaymentResult singleUnit(ReceptionConversation conversation, ContractingOrder order,
                                          ContractingOrderItem item, PaymentMethod method, Instant now) {
        JointCharge currentJoint = jointCharges.findCurrentByContactId(order.contactId()).orElse(null);
        requireJointCanBeReplaced(currentJoint);
        PaymentCharge currentUnit = charges.findCurrentByContractingUnitId(item.contractingUnitId())
                .orElse(null);
        if (currentUnit != null && currentUnit.status() == PaymentChargeStatus.RELEASED) {
            throw new IllegalStateException("briefing is already released for this order");
        }

        ReceptionConversation projection = projectUnit(conversation, item, now);
        PaymentCharge methodSwitchPrevious = null;
        if (currentUnit != null && !currentUnit.uses(method)) {
            methodSwitchPrevious = closeUnitForMethodSwitch(currentUnit, now);
        }
        PixCheckoutResult result = pixCheckout.createOrResume(projection,
                method.providerBillingType(), now);
        PaymentCharge replacement = charges.findByProviderChargeId(result.providerChargeId())
                .orElse(null);
        PaymentCharge previous = currentUnit == null ? null
                : charges.findById(currentUnit.id()).orElse(currentUnit);

        if (methodSwitchPrevious != null) {
            charges.save(methodSwitchPrevious.supersede(result.chargeId(), now));
        } else if (previous != null && !previous.id().equals(result.chargeId())) {
            closeSupersededUnit(previous, replacement, now);
        }
        cancelJointForSingle(currentJoint, replacement, now);
        cancelOtherUnitCharges(order.conversationId(), item.contractingUnitId(), result.chargeId(),
                replacement, now);
        return singleResult(result, order, item, now);
    }

    private OrderPaymentResult joint(ReceptionConversation conversation, ContractingOrder order,
                                     PaymentMethod method, Instant now) {
        JointCharge currentJoint = jointCharges.findCurrentByContactId(order.contactId()).orElse(null);
        if (currentJoint != null && currentJoint.released()) {
            throw new IllegalStateException("briefing is already released for this joint charge");
        }
        List<String> presentationIds = order.items().stream()
                .map(ContractingOrderItem::termsPresentationId)
                .toList();
        JointChargeResult result = jointChargesService.createOrResume(conversation, presentationIds,
                method.providerBillingType(), now);
        JointCharge replacement = jointCharges.findById(result.chargeId()).orElse(null);
        cancelUnitChargesForJoint(order.conversationId(), result.chargeId(), replacement, now);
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

    private void closeSupersededUnit(PaymentCharge previous, PaymentCharge replacement, Instant now) {
        if (previous.status() == PaymentChargeStatus.SUPERSEDED) {
            try {
                ProviderChargeCancellation.cancel(asaas, previous.providerChargeId(), previous.billingType());
            } catch (RuntimeException failure) {
                charges.save(previous.markReview("SUPERSEDED_CHARGE_CANCELLATION_FAILED",
                        previous.providerStatus(), now));
                compensateUnit(replacement, failure, now);
                throw new JointChargeCancellationRequiresReviewException(
                        "the superseded unit charge could not be deactivated", failure);
            }
            return;
        }
        if (previous.status() != PaymentChargeStatus.AWAITING_PAYMENT) {
            throw new IllegalStateException(
                    "the previous unit charge requires human review before a new charge");
        }
        try {
            ProviderChargeCancellation.cancel(asaas, previous.providerChargeId(), previous.billingType());
            charges.save(previous.supersede(replacement == null ? previous.id() : replacement.id(), now));
        } catch (RuntimeException failure) {
            charges.save(previous.markReview("SUPERSEDED_CHARGE_CANCELLATION_FAILED",
                    previous.providerStatus(), now));
            compensateUnit(replacement, failure, now);
            throw new JointChargeCancellationRequiresReviewException(
                    "the superseded unit charge could not be deactivated", failure);
        }
    }

    private void cancelJointForSingle(JointCharge previous, PaymentCharge replacement, Instant now) {
        if (previous == null) {
            return;
        }
        try {
            ProviderChargeCancellation.cancel(asaas, previous.providerChargeId(), previous.billingType());
        } catch (RuntimeException failure) {
            jointCharges.save(previous.markReview("SUPERSEDED_CHARGE_CANCELLATION_FAILED",
                    previous.providerStatus(), now));
            compensateUnit(replacement, failure, now);
            throw new JointChargeCancellationRequiresReviewException(
                    "the superseded joint charge could not be deactivated", failure);
        }
        jointCharges.save(previous.supersede(replacement == null ? previous.id() : replacement.id(), now));
    }

    private void cancelOtherUnitCharges(String conversationId, String keptUnitId, String keptChargeId,
                                        PaymentCharge replacement, Instant now) {
        List<PaymentCharge> previous = new ArrayList<>();
        for (PaymentCharge charge : charges.findByConversationId(conversationId)) {
            if (!charge.current() || charge.id().equals(keptChargeId)
                    || Objects.equals(charge.contractingUnitId(), keptUnitId)) {
                continue;
            }
            if (charge.status() == PaymentChargeStatus.RELEASED) {
                throw new IllegalStateException("briefing is already released for this order");
            }
            if (charge.status() == PaymentChargeStatus.PENDING_CREATION) {
                throw new IllegalStateException("a previous unit charge is still being created");
            }
            if (charge.status() == PaymentChargeStatus.AWAITING_PAYMENT) {
                previous.add(charge);
            }
        }
        cancelUnitList(previous, keptChargeId, replacement, now);
    }

    private void cancelUnitChargesForJoint(String conversationId, String keptChargeId,
                                           JointCharge replacement, Instant now) {
        List<PaymentCharge> previous = new ArrayList<>();
        for (PaymentCharge charge : charges.findByConversationId(conversationId)) {
            if (!charge.current() || charge.id().equals(keptChargeId)) {
                continue;
            }
            if (charge.status() == PaymentChargeStatus.RELEASED) {
                throw new IllegalStateException("briefing is already released for this order");
            }
            if (charge.status() == PaymentChargeStatus.PENDING_CREATION) {
                throw new IllegalStateException("a previous unit charge is still being created");
            }
            if (charge.status() == PaymentChargeStatus.AWAITING_PAYMENT) {
                previous.add(charge);
            }
        }
        if (!previous.isEmpty() && !asaas.supportsCancellation()) {
            compensateJoint(replacement, new PaymentProviderUnavailableException(
                    "the payment provider cannot deactivate the previous unit charge"), now);
            throw new PaymentProviderUnavailableException(
                    "the payment provider cannot replace the previous unit charge");
        }
        for (int index = 0; index < previous.size(); index++) {
            PaymentCharge charge = previous.get(index);
            try {
                ProviderChargeCancellation.cancel(asaas, charge.providerChargeId(), charge.billingType());
                charges.save(charge.supersede(keptChargeId, now));
            } catch (RuntimeException failure) {
                charges.save(charge.markReview("ORDER_COMPOSITION_CHANGE_CANCELLATION_FAILED",
                        charge.providerStatus(), now));
                for (int remaining = index + 1; remaining < previous.size(); remaining++) {
                    PaymentCharge blocked = previous.get(remaining);
                    charges.save(blocked.markReview("ORDER_COMPOSITION_CHANGE_CANCELLATION_FAILED",
                            blocked.providerStatus(), now));
                }
                compensateJoint(replacement, failure, now);
                throw new JointChargeCancellationRequiresReviewException(
                        "a previous unit charge could not be deactivated", failure);
            }
        }
    }

    private void cancelUnitList(List<PaymentCharge> previous, String keptChargeId,
                                PaymentCharge replacement, Instant now) {
        if (!previous.isEmpty() && !asaas.supportsCancellation()) {
            compensateUnit(replacement, new PaymentProviderUnavailableException(
                    "the payment provider cannot deactivate the previous unit charge"), now);
            throw new PaymentProviderUnavailableException(
                    "the payment provider cannot replace the previous unit charge");
        }
        for (int index = 0; index < previous.size(); index++) {
            PaymentCharge charge = previous.get(index);
            try {
                ProviderChargeCancellation.cancel(asaas, charge.providerChargeId(), charge.billingType());
                charges.save(charge.supersede(keptChargeId, now));
            } catch (RuntimeException failure) {
                charges.save(charge.markReview("ORDER_COMPOSITION_CHANGE_CANCELLATION_FAILED",
                        charge.providerStatus(), now));
                for (int remaining = index + 1; remaining < previous.size(); remaining++) {
                    PaymentCharge blocked = previous.get(remaining);
                    charges.save(blocked.markReview("ORDER_COMPOSITION_CHANGE_CANCELLATION_FAILED",
                            blocked.providerStatus(), now));
                }
                compensateUnit(replacement, failure, now);
                throw new JointChargeCancellationRequiresReviewException(
                        "a previous unit charge could not be deactivated", failure);
            }
        }
    }

    private void compensateUnit(PaymentCharge replacement, RuntimeException cause, Instant now) {
        if (replacement == null || replacement.providerChargeId() == null) {
            return;
        }
        try {
            ProviderChargeCancellation.cancel(asaas, replacement.providerChargeId(), replacement.billingType());
            charges.save(replacement.abandon("ORDER_REPLACEMENT_CHARGE_CANCELLED", now));
        } catch (RuntimeException compensationFailure) {
            cause.addSuppressed(compensationFailure);
            charges.save(replacement.markReview("ORDER_REPLACEMENT_CHARGE_REQUIRES_REVIEW",
                    replacement.providerStatus(), now));
        }
    }

    private void compensateJoint(JointCharge replacement, RuntimeException cause, Instant now) {
        if (replacement == null || replacement.providerChargeId() == null) {
            return;
        }
        try {
            ProviderChargeCancellation.cancel(asaas, replacement.providerChargeId(), replacement.billingType());
            jointCharges.save(replacement.abandon("ORDER_REPLACEMENT_JOINT_CANCELLED", now));
        } catch (RuntimeException compensationFailure) {
            cause.addSuppressed(compensationFailure);
            jointCharges.save(replacement.markReview("ORDER_REPLACEMENT_JOINT_REQUIRES_REVIEW",
                    replacement.providerStatus(), now));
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
