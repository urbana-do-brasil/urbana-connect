package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.BriefingReleaseNotice;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentEventRecord;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentEventGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Applies Asaas webhook events. Pix releases only on the terminal RECEIVED
 * event. Hosted credit-card checkouts release only after the linked payment is
 * read back from the provider and confirmed as captured or received with the
 * exact expected amount, reference and billing type. An authorization, a
 * pending charge, a browser redirect or the checkout-level PAID flag alone
 * never releases the briefing.
 */
public class AsaasWebhookService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AsaasWebhookService.class);
    private static final String PAID_EVENT = "PAYMENT_RECEIVED";
    private static final String CONFIRMED_EVENT = "PAYMENT_CONFIRMED";
    private static final String PAID_STATUS = "RECEIVED";
    private static final String CONFIRMED_STATUS = "CONFIRMED";
    private static final String PIX = "PIX";
    private static final String CREDIT_CARD = "CREDIT_CARD";
    private static final String CHECKOUT_PAID = "CHECKOUT_PAID";

    private final PaymentEventGateway events;
    private ContractingOrderGateway orders;
    private final PaymentChargeGateway charges;
    private final ReceptionConversationGateway conversations;
    private final CommercialPolicyService policy;
    private final BriefingReleaseNoticeGateway notices;
    private final JointChargeGateway jointCharges;
    private final AsaasPaymentGateway asaas;
    private final Clock clock;
    private OperationalNoticeService operationalNotices;

    public AsaasWebhookService(PaymentEventGateway events, PaymentChargeGateway charges,
                               ReceptionConversationGateway conversations, CommercialPolicyService policy,
                               BriefingReleaseNoticeGateway notices, Clock clock) {
        this(events, charges, conversations, policy, notices, clock, null, null);
    }

    public AsaasWebhookService(PaymentEventGateway events, PaymentChargeGateway charges,
                               ReceptionConversationGateway conversations, CommercialPolicyService policy,
                               BriefingReleaseNoticeGateway notices, Clock clock,
                               JointChargeGateway jointCharges) {
        this(events, charges, conversations, policy, notices, clock, jointCharges, null);
    }

    public AsaasWebhookService(PaymentEventGateway events, PaymentChargeGateway charges,
                               ReceptionConversationGateway conversations, CommercialPolicyService policy,
                               BriefingReleaseNoticeGateway notices, Clock clock,
                               JointChargeGateway jointCharges, AsaasPaymentGateway asaas) {
        this.events = Objects.requireNonNull(events, "events");
        this.charges = Objects.requireNonNull(charges, "charges");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.notices = Objects.requireNonNull(notices, "notices");
        this.jointCharges = jointCharges;
        this.asaas = asaas;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Additive T09 wiring: a missing service preserves the previous release behavior. */
    public void setOperationalNotices(OperationalNoticeService operationalNotices) {
        this.operationalNotices = operationalNotices;
    }

    public void setContractingOrders(ContractingOrderGateway orders) {
        this.orders = orders;
    }

    public Result process(AsaasWebhookEvent event, String payloadHash) {
        Objects.requireNonNull(event, "event");
        if (event.id() == null || event.id().isBlank()
                || event.event() == null || event.event().isBlank()) {
            throw new IllegalArgumentException("provider event is incomplete");
        }
        if (event.checkoutEvent()) {
            return processCheckoutEvent(event, payloadHash);
        }
        if (event.payment() == null || event.payment().id() == null
                || event.payment().id().isBlank()) {
            throw new IllegalArgumentException("provider event is incomplete");
        }
        Instant now = clock.instant();
        AsaasWebhookEvent.Payment payment = event.payment();
        boolean firstDelivery = events.recordIfAbsent(new PaymentEventRecord(event.id(), "ASAAS",
                payment.id(), event.event(), payment.status(), payment.value(),
                payment.externalReference(), payloadHash, now));
        if (!firstDelivery) {
            Result duplicate = reconcileDuplicate(payment, now);
            if (duplicate != Result.DUPLICATE || (!isPaidPix(event, payment) && !isPaidCard(event, payment))) {
                return duplicate;
            }
            // Recording receipt is not proof of release: the first attempt may
            // have failed or arrived before the provider ID was persisted.
        }

        Optional<PaymentCharge> found = findSingleCharge(payment);
        if (found.isPresent()) {
            return processSingle(event, payment, found.orElseThrow(), now);
        }
        if (jointCharges != null) {
            Optional<JointCharge> joint = findJointCharge(payment);
            if (joint.isPresent()) {
                JointCharge charge = joint.orElseThrow();
                if (charge.uses(PaymentMethod.CREDIT_CARD)) {
                    return isPaidCard(event, payment)
                            ? verifyJointCheckout(charge, charge.providerChargeId(), now) : Result.NOT_APPROVED;
                }
                return processJoint(event, payment, charge, now);
            }
        }
        return unresolvedCharge(payment.externalReference());
    }

    private Result processCheckoutEvent(AsaasWebhookEvent event, String payloadHash) {
        AsaasWebhookEvent.Checkout checkout = event.checkout();
        if (checkout == null || checkout.id() == null || checkout.id().isBlank()) {
            throw new IllegalArgumentException("provider checkout event is incomplete");
        }
        Instant now = clock.instant();
        boolean firstDelivery = events.recordIfAbsent(new PaymentEventRecord(event.id(), "ASAAS",
                checkout.id(), event.event(), checkout.status(), null,
                checkout.externalReference(), payloadHash, now));
        if (!firstDelivery) {
            return reconcileDuplicateCheckout(event, checkout, now);
        }
        Optional<PaymentCharge> found = charges.findByProviderChargeId(checkout.id());
        if (found.isEmpty()) {
            return processJointCheckout(event, checkout, now);
        }
        return processCheckout(event, checkout, found.orElseThrow(), now);
    }

    private Result processJointCheckout(AsaasWebhookEvent event, AsaasWebhookEvent.Checkout checkout, Instant now) {
        if (jointCharges == null) {
            return unresolvedCharge(checkout.externalReference());
        }
        Optional<JointCharge> found = jointCharges.findByProviderChargeId(checkout.id());
        if (found.isEmpty()) {
            return unresolvedCharge(checkout.externalReference());
        }
        JointCharge charge = found.orElseThrow();
        if (charge.released()) {
            confirmJointConversation(charge, now);
            enqueueJointPaymentNotices(charge);
            return Result.ALREADY_RELEASED;
        }
        if (!CHECKOUT_PAID.equals(event.event()) || !charge.uses(PaymentMethod.CREDIT_CARD)) {
            return Result.NOT_APPROVED;
        }
        return verifyJointCheckout(charge, checkout.id(), now);
    }

    private Result verifyJointCheckout(JointCharge charge, String checkoutId, Instant now) {
        if (charge.released()) {
            return Result.ALREADY_RELEASED;
        }
        if (charge.status() == JointChargeStatus.PAID_ON_SUPERSEDED) {
            return Result.SUPERSEDED_REVIEW;
        }
        if (asaas == null) {
            return Result.REVIEW_REQUIRED;
        }
        List<AsaasProviderPayment> payments = asaas.findCheckoutPayments(checkoutId);
        if (payments == null || payments.isEmpty()) {
            return Result.RETRY_VERIFICATION;
        }
        if (payments.size() != 1) {
            return reviewJointCheckout(charge, "AMBIGUOUS_CHECKOUT_PAYMENTS", CHECKOUT_PAID, now);
        }
        AsaasProviderPayment payment = payments.getFirst();
        if (payment.deleted() || !isCapturedCardStatus(payment.providerStatus())) {
            return Result.NOT_APPROVED;
        }
        String status = payment.providerStatus();
        if (!PaymentMethod.CREDIT_CARD.matchesProviderBillingType(payment.billingType())) {
            return reviewJointCheckout(charge, "PAYMENT_METHOD_MISMATCH", status, now);
        }
        if (payment.checkoutSessionId() != null && !checkoutId.equals(payment.checkoutSessionId())) {
            return reviewJointCheckout(charge, "CHECKOUT_SESSION_MISMATCH", status, now);
        }
        if (!charge.externalReference().equals(payment.externalReference())) {
            return reviewJointCheckout(charge, "EXTERNAL_REFERENCE_MISMATCH", status, now);
        }
        if (!charge.matchesAcceptedAmount(payment.value())) {
            return reviewJointCheckout(charge, "AMOUNT_MISMATCH", status, now);
        }
        if (charge.status() == JointChargeStatus.SUPERSEDED || charge.status() == JointChargeStatus.REVIEW_REQUIRED) {
            jointCharges.save(charge.markPaidOnSuperseded(payment.value(), status, now));
            return Result.SUPERSEDED_REVIEW;
        }
        if (!charge.awaitingPayment()) {
            return reviewJointCheckout(charge, "CHARGE_NOT_AWAITING_PAYMENT", status, now);
        }
        return releaseJoint(charge, status, now);
    }

    private Result unresolvedCharge(String externalReference) {
        if (externalReference == null || externalReference.isBlank()) {
            return Result.UNKNOWN_CHARGE;
        }
        if (charges.findById(externalReference)
                .filter(charge -> charge.status() == PaymentChargeStatus.PENDING_CREATION).isPresent()
                || (jointCharges != null && jointCharges.findById(externalReference)
                .filter(charge -> charge.status() == JointChargeStatus.PENDING_CREATION).isPresent())) {
            return Result.RETRY_ASSOCIATION;
        }
        return Result.UNKNOWN_CHARGE;
    }

    private Result reviewJointCheckout(JointCharge charge, String reason, String status, Instant now) {
        if (charge.awaitingPayment()) {
            jointCharges.save(charge.markReview(reason, status, now));
        }
        return Result.REVIEW_REQUIRED;
    }

    private Result processCheckout(AsaasWebhookEvent event, AsaasWebhookEvent.Checkout checkout,
                                   PaymentCharge charge, Instant now) {
        if (charge.status() == PaymentChargeStatus.RELEASED) {
            return Result.ALREADY_RELEASED;
        }
        if (!charge.uses(PaymentMethod.CREDIT_CARD)) {
            charges.save(charge.markReview("CHECKOUT_EVENT_FOR_NON_CARD_CHARGE",
                    checkout.status(), now));
            return Result.REVIEW_REQUIRED;
        }
        if (charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED
                || charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED) {
            return Result.REVIEW_REQUIRED;
        }
        if (charge.status() == PaymentChargeStatus.SUPERSEDED) {
            if (CHECKOUT_PAID.equals(event.event())) {
                charges.save(charge.markPaidOnSuperseded(checkout.status(), now));
                return Result.SUPERSEDED_REVIEW;
            }
            return Result.NOT_APPROVED;
        }
        if (!CHECKOUT_PAID.equals(event.event())) {
            if (charge.status() == PaymentChargeStatus.AWAITING_PAYMENT) {
                charges.save(charge.recordProviderStatus(checkout.status(), now));
            }
            return Result.NOT_APPROVED;
        }
        if (charge.status() != PaymentChargeStatus.AWAITING_PAYMENT || !charge.current()) {
            charges.save(charge.markReview("CHARGE_NOT_AWAITING_PAYMENT", checkout.status(), now));
            return Result.REVIEW_REQUIRED;
        }
        return releaseVerifiedCard(charge, checkout.id(), now);
    }

    /**
     * A checkout-level PAID event is only a trigger. The linked payment must be
     * read back from Asaas and must be captured/received with the exact amount,
     * internal reference and card billing type before the page is released.
     */
    private Result releaseVerifiedCard(PaymentCharge charge, String checkoutId, Instant now) {
        if (asaas == null) {
            charges.save(charge.markReview("CHECKOUT_VERIFICATION_UNAVAILABLE",
                    "CHECKOUT_PAID", now));
            return Result.REVIEW_REQUIRED;
        }
        List<AsaasProviderPayment> payments = asaas.findCheckoutPayments(checkoutId);
        if (payments == null || payments.isEmpty()) {
            charges.save(charge.recordProviderStatus("CHECKOUT_PAID_UNVERIFIED", now));
            return Result.RETRY_VERIFICATION;
        }
        if (payments.size() > 1) {
            charges.save(charge.markReview("AMBIGUOUS_CHECKOUT_PAYMENTS", "CHECKOUT_PAID", now));
            return Result.REVIEW_REQUIRED;
        }
        AsaasProviderPayment payment = payments.getFirst();
        if (payment.deleted()) {
            charges.save(charge.recordProviderStatus(payment.providerStatus(), now));
            return Result.NOT_APPROVED;
        }
        if (!PaymentMethod.CREDIT_CARD.matchesProviderBillingType(payment.billingType())) {
            charges.save(charge.markReview("PAYMENT_METHOD_MISMATCH",
                    payment.providerStatus(), now));
            return Result.REVIEW_REQUIRED;
        }
        if (payment.checkoutSessionId() != null && !checkoutId.equals(payment.checkoutSessionId())) {
            charges.save(charge.markReview("CHECKOUT_SESSION_MISMATCH",
                    payment.providerStatus(), now));
            return Result.REVIEW_REQUIRED;
        }
        boolean sameReference = charge.externalReference().equals(payment.externalReference());
        boolean sameAmount = charge.matchesAcceptedAmount(payment.value());
        if (!sameReference || !sameAmount) {
            charges.save(charge.markReview(!sameReference
                    ? "EXTERNAL_REFERENCE_MISMATCH" : "AMOUNT_MISMATCH",
                    payment.providerStatus(), now));
            return Result.REVIEW_REQUIRED;
        }
        if (!isCapturedCardStatus(payment.providerStatus())) {
            // PENDING, AWAITING_RISK_ANALYSIS, AUTHORIZED-only and declined
            // cards stay blocked; the checkout may still be retried.
            charges.save(charge.recordProviderStatus(payment.providerStatus(), now));
            return Result.NOT_APPROVED;
        }
        return release(charge, payment.providerStatus(), now);
    }

    private Result processSingle(AsaasWebhookEvent event, AsaasWebhookEvent.Payment payment,
                                 PaymentCharge charge, Instant now) {
        if (charge.status() == PaymentChargeStatus.RELEASED) {
            return Result.ALREADY_RELEASED;
        }
        if (charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED
                || charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED) {
            return Result.REVIEW_REQUIRED;
        }
        if (charge.uses(PaymentMethod.CREDIT_CARD)) {
            return processCard(event, payment, charge, now);
        }
        return processPix(event, payment, charge, now);
    }

    private Result processPix(AsaasWebhookEvent event, AsaasWebhookEvent.Payment payment,
                              PaymentCharge charge, Instant now) {
        if (charge.status() == PaymentChargeStatus.SUPERSEDED) {
            if (isPaidPix(event, payment)) {
                charges.save(charge.markPaidOnSuperseded(payment.status(), now));
                return Result.SUPERSEDED_REVIEW;
            }
            return Result.NOT_APPROVED;
        }
        if (charge.status() != PaymentChargeStatus.AWAITING_PAYMENT || !charge.current()) {
            charges.save(charge.markReview("CHARGE_NOT_AWAITING_PAYMENT", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }

        if (!isPaidPix(event, payment)) {
            if (PIX.equals(payment.billingType()) && CONFIRMED_STATUS.equals(payment.status())) {
                // Asaas documents CONFIRMED as temporary for Pix on some
                // accounts. Keep the charge awaiting the terminal RECEIVED
                // event instead of treating the precautionary state as proof.
                charges.save(charge.recordProviderStatus(payment.status(), now));
                return Result.NOT_APPROVED;
            }
            if (isPaidLike(payment)) {
                charges.save(charge.markReview("PAYMENT_NOT_APPROVED_PIX", payment.status(), now));
                return Result.REVIEW_REQUIRED;
            }
            charges.save(charge.recordProviderStatus(payment.status(), now));
            return Result.NOT_APPROVED;
        }

        boolean sameReference = charge.externalReference().equals(payment.externalReference());
        boolean sameAmount = charge.matchesAcceptedAmount(payment.value());
        if (!sameReference || !sameAmount) {
            charges.save(charge.markReview(!sameReference
                    ? "EXTERNAL_REFERENCE_MISMATCH" : "AMOUNT_MISMATCH", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }

        return release(charge, payment.status(), now);
    }

    private Result processCard(AsaasWebhookEvent event, AsaasWebhookEvent.Payment payment,
                               PaymentCharge charge, Instant now) {
        if (charge.status() == PaymentChargeStatus.SUPERSEDED) {
            if (isPaidCard(event, payment)) {
                charges.save(charge.markPaidOnSuperseded(payment.status(), now));
                return Result.SUPERSEDED_REVIEW;
            }
            return Result.NOT_APPROVED;
        }
        if (charge.status() != PaymentChargeStatus.AWAITING_PAYMENT || !charge.current()) {
            charges.save(charge.markReview("CHARGE_NOT_AWAITING_PAYMENT", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }
        if (!isPaidCard(event, payment)) {
            if (isPaidLike(payment)) {
                charges.save(charge.markReview("PAYMENT_NOT_APPROVED_CREDIT_CARD",
                        payment.status(), now));
                return Result.REVIEW_REQUIRED;
            }
            // PAYMENT_AUTHORIZED (authorization only), await-risk, pending and
            // capture-refused events keep the page blocked.
            charges.save(charge.recordProviderStatus(payment.status(), now));
            return Result.NOT_APPROVED;
        }

        boolean sameReference = charge.externalReference().equals(payment.externalReference());
        boolean sameAmount = charge.matchesAcceptedAmount(payment.value());
        if (!sameReference || !sameAmount) {
            charges.save(charge.markReview(!sameReference
                    ? "EXTERNAL_REFERENCE_MISMATCH" : "AMOUNT_MISMATCH", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }
        return release(charge, payment.status(), now);
    }

    private Result release(PaymentCharge charge, String providerStatus, Instant now) {
        if (orders != null && orders.findByConversationId(charge.conversationId())
                .filter(order -> order.items().size() != 1 || order.items().stream().noneMatch(item ->
                        item.accepted() && item.contractingUnitId().equals(charge.contractingUnitId())
                                && item.termsPresentationId().equals(charge.termsPresentationId())))
                .isPresent()) {
            charges.save(charge.markReview("ORDER_SCOPE_CHANGED", providerStatus, now));
            return Result.REVIEW_REQUIRED;
        }
        if (!charges.markReleased(charge.id(), providerStatus, now)) {
            PaymentCharge latest = charges.findById(charge.id()).orElse(charge);
            return latest.status() == PaymentChargeStatus.RELEASED
                    ? Result.ALREADY_RELEASED : Result.REVIEW_REQUIRED;
        }
        confirmConversation(charge, now);
        notices.recordIfAbsent(BriefingReleaseNotice.queued(charge, now));
        enqueuePaymentNotice(charge);
        return Result.RELEASED;
    }

    private Result processJoint(AsaasWebhookEvent event, AsaasWebhookEvent.Payment payment,
                                JointCharge charge, Instant now) {
        if (charge.status() == JointChargeStatus.RELEASED) {
            return Result.ALREADY_RELEASED;
        }
        if (charge.status() == JointChargeStatus.PAID_ON_SUPERSEDED) {
            return Result.SUPERSEDED_REVIEW;
        }
        if (charge.status() == JointChargeStatus.REVIEW_REQUIRED) {
            if (isPaidPix(event, payment)) {
                return recordLateJointPayment(charge, payment, now);
            }
            return Result.REVIEW_REQUIRED;
        }
        if (charge.status() == JointChargeStatus.SUPERSEDED) {
            if (isPaidPix(event, payment)) {
                return recordLateJointPayment(charge, payment, now);
            }
            return Result.NOT_APPROVED;
        }
        if (charge.status() != JointChargeStatus.AWAITING_PAYMENT || !charge.current()) {
            jointCharges.save(charge.markReview("CHARGE_NOT_AWAITING_PAYMENT", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }
        if (!isPaidPix(event, payment)) {
            if (PIX.equals(payment.billingType()) && CONFIRMED_STATUS.equals(payment.status())) {
                jointCharges.save(charge.recordProviderStatus(payment.status(), now));
                return Result.NOT_APPROVED;
            }
            if (isPaidLike(payment)) {
                jointCharges.save(charge.markReview("PAYMENT_NOT_APPROVED_PIX", payment.status(), now));
                return Result.REVIEW_REQUIRED;
            }
            jointCharges.save(charge.recordProviderStatus(payment.status(), now));
            return Result.NOT_APPROVED;
        }

        boolean sameReference = charge.externalReference().equals(payment.externalReference());
        boolean sameAmount = charge.matchesAcceptedAmount(payment.value());
        if (!sameReference || !sameAmount) {
            jointCharges.save(charge.markReview(!sameReference
                    ? "EXTERNAL_REFERENCE_MISMATCH" : "AMOUNT_MISMATCH", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }

        return releaseJoint(charge, payment.status(), now);
    }

    private Result releaseJoint(JointCharge charge, String status, Instant now) {
        if (orders != null && orders.findByConversationId(charge.conversationId())
                .filter(order -> order.items().size() != charge.items().size()
                        || order.items().stream().anyMatch(item -> !item.accepted()
                                || charge.itemByContractingUnitId(item.contractingUnitId())
                                .filter(paid -> paid.termsPresentationId().equals(item.termsPresentationId()))
                                .isEmpty()))
                .isPresent()) {
            jointCharges.save(charge.markReview("ORDER_SCOPE_CHANGED", status, now));
            return Result.REVIEW_REQUIRED;
        }
        if (!jointCharges.markReleased(charge.id(), status, now)) {
            JointCharge latest = jointCharges.findById(charge.id()).orElse(charge);
            return latest.released() ? Result.ALREADY_RELEASED : Result.REVIEW_REQUIRED;
        }

        confirmJointConversation(charge, now);
        enqueueJointPaymentNotices(charge);
        return Result.RELEASED;
    }

    private Result recordLateJointPayment(JointCharge charge, AsaasWebhookEvent.Payment payment,
                                          Instant now) {
        if (payment.value() == null) {
            jointCharges.save(charge.markReview("PAYMENT_VALUE_MISSING", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }
        jointCharges.save(charge.markPaidOnSuperseded(payment.value(), payment.status(), now));
        return Result.SUPERSEDED_REVIEW;
    }

    /**
     * A Pix charge is keyed by the payment id. A hosted card charge is keyed by
     * the checkout id, so payment events also resolve through checkoutSession.
     */
    private Optional<PaymentCharge> findSingleCharge(AsaasWebhookEvent.Payment payment) {
        Optional<PaymentCharge> found = charges.findByProviderChargeId(payment.id());
        if (found.isEmpty() && payment.checkoutSession() != null
                && !payment.checkoutSession().isBlank()) {
            found = charges.findByProviderChargeId(payment.checkoutSession());
        }
        return found;
    }

    private Optional<JointCharge> findJointCharge(AsaasWebhookEvent.Payment payment) {
        Optional<JointCharge> found = jointCharges.findByProviderChargeId(payment.id());
        if (found.isEmpty() && payment.checkoutSession() != null && !payment.checkoutSession().isBlank()) {
            found = jointCharges.findByProviderChargeId(payment.checkoutSession());
        }
        return found;
    }

    private Result reconcileDuplicate(AsaasWebhookEvent.Payment payment, Instant now) {
        Optional<PaymentCharge> found = findSingleCharge(payment);
        if (found.isPresent()) {
            PaymentCharge released = found.orElseThrow();
            if (released.released()) {
                confirmConversation(released, now);
                notices.recordIfAbsent(BriefingReleaseNotice.queued(released, now));
                enqueuePaymentNotice(released);
                return Result.ALREADY_RELEASED;
            }
            return Result.DUPLICATE;
        }
        if (jointCharges != null) {
            Optional<JointCharge> joint = findJointCharge(payment);
            if (joint.isPresent()) {
                JointCharge charge = joint.orElseThrow();
                if (charge.released()) {
                    confirmJointConversation(charge, now);
                    enqueueJointPaymentNotices(charge);
                    return Result.ALREADY_RELEASED;
                }
                if (charge.status() == JointChargeStatus.PAID_ON_SUPERSEDED) {
                    return Result.SUPERSEDED_REVIEW;
                }
                if (charge.status() == JointChargeStatus.REVIEW_REQUIRED) {
                    return Result.REVIEW_REQUIRED;
                }
            }
        }
        return Result.DUPLICATE;
    }

    /**
     * Retries a checkout verification after an at-least-once redelivery. This
     * lets a transient provider lookup failure or a still-pending payment
     * release later without a second charge or a second notice.
     */
    private Result reconcileDuplicateCheckout(AsaasWebhookEvent event,
                                              AsaasWebhookEvent.Checkout checkout, Instant now) {
        Optional<PaymentCharge> found = charges.findByProviderChargeId(checkout.id());
        if (found.isEmpty()) {
            return processJointCheckout(event, checkout, now);
        }
        PaymentCharge charge = found.orElseThrow();
        if (charge.released()) {
            enqueuePaymentNotice(charge);
            return Result.ALREADY_RELEASED;
        }
        if (CHECKOUT_PAID.equals(event.event())
                && charge.status() == PaymentChargeStatus.AWAITING_PAYMENT
                && charge.current() && charge.uses(PaymentMethod.CREDIT_CARD)) {
            return releaseVerifiedCard(charge, checkout.id(), now);
        }
        if (charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED) {
            return Result.SUPERSEDED_REVIEW;
        }
        if (charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED) {
            return Result.REVIEW_REQUIRED;
        }
        return Result.DUPLICATE;
    }

    private void confirmConversation(PaymentCharge charge, Instant now) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Optional<ReceptionConversation> found = conversations.findByContactId(charge.contactId());
            if (found.isEmpty()) {
                return;
            }
            ReceptionConversation current = found.orElseThrow();
            if (!current.id().equals(charge.conversationId())
                    || !Objects.equals(current.contractingUnitId(), charge.contractingUnitId())
                    || !Objects.equals(current.selectedService(), charge.serviceType())
                    || !Objects.equals(current.activeTermsConsentId(), charge.termsPresentationId())) {
                return;
            }
            try {
                ReceptionConversation confirmed = policy.confirmProviderPayment(current, now);
                if (confirmed != current) {
                    // The version CAS preserves HUMAN ownership, handoff and
                    // resume state if another writer advanced the conversation.
                    conversations.saveExpected(confirmed, current.version());
                }
                return;
            } catch (IllegalStateException staleOrRacing) {
                // Reload and re-apply the financial projection. The payment
                // release itself is already durable and provider-authoritative.
            }
        }
        // The page release remains authoritative; only the panel projection
        // could not be refreshed after repeated ownership races.
        LOGGER.warn("payment released for charge {} but conversation projection did not update",
                charge.id());
    }

    private void enqueuePaymentNotice(PaymentCharge charge) {
        if (operationalNotices == null) {
            return;
        }
        try {
            operationalNotices.paymentApproved(charge);
        } catch (RuntimeException failure) {
            // The financial release is authoritative. A failed notice intent
            // never rolls it back or fabricates a sent state.
            LOGGER.warn("payment_release_notice_not_queued charge={}", charge.id());
        }
    }

    private void enqueueJointPaymentNotices(JointCharge charge) {
        if (operationalNotices == null) {
            return;
        }
        try {
            operationalNotices.paymentApproved(charge);
        } catch (RuntimeException failure) {
            LOGGER.warn("joint_payment_release_notices_not_queued charge={}", charge.id());
        }
    }

    private void confirmJointConversation(JointCharge charge, Instant now) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Optional<ReceptionConversation> found = conversations.findByContactId(charge.contactId());
            if (found.isEmpty()) {
                return;
            }
            ReceptionConversation current = found.orElseThrow();
            boolean matchesOneUnit = charge.items().stream().anyMatch(item -> matches(current, item));
            if (!matchesOneUnit) {
                return;
            }
            try {
                ReceptionConversation confirmed = policy.confirmProviderPayment(current, now);
                if (confirmed != current) {
                    conversations.saveExpected(confirmed, current.version());
                }
                return;
            } catch (IllegalStateException staleOrRacing) {
                // Reload and re-apply the financial projection. The payment
                // release itself is already durable and provider-authoritative.
            }
        }
        LOGGER.warn("joint payment released for charge {} but conversation projection did not update",
                charge.id());
    }

    private static boolean matches(ReceptionConversation conversation, JointChargeItem item) {
        return conversation.id().equals(item.conversationId())
                && Objects.equals(conversation.contractingUnitId(), item.contractingUnitId())
                && Objects.equals(conversation.selectedService(), item.serviceType())
                && Objects.equals(conversation.activeTermsConsentId(), item.termsPresentationId());
    }

    private static boolean isPaidPix(AsaasWebhookEvent event, AsaasWebhookEvent.Payment payment) {
        return PAID_EVENT.equals(event.event()) && isPaidLike(payment) && PIX.equals(payment.billingType())
                && !Boolean.TRUE.equals(payment.deleted());
    }

    /**
     * Card flow: PAYMENT_CONFIRMED means the amount was captured (the balance
     * may not be available yet); PAYMENT_RECEIVED means it is settled. Both are
     * valid full-payment confirmations. PAYMENT_AUTHORIZED is only an
     * authorization and is never accepted here.
     */
    private static boolean isPaidCard(AsaasWebhookEvent event, AsaasWebhookEvent.Payment payment) {
        boolean paidEvent = CONFIRMED_EVENT.equals(event.event()) || PAID_EVENT.equals(event.event());
        return paidEvent && isCapturedCardStatus(payment.status())
                && CREDIT_CARD.equals(payment.billingType())
                && !Boolean.TRUE.equals(payment.deleted());
    }

    private static boolean isCapturedCardStatus(String status) {
        return CONFIRMED_STATUS.equals(status) || PAID_STATUS.equals(status);
    }

    private static boolean isPaidLike(AsaasWebhookEvent.Payment payment) {
        return PAID_STATUS.equals(payment.status()) || CONFIRMED_STATUS.equals(payment.status());
    }

    public enum Result {
        RELEASED,
        ALREADY_RELEASED,
        DUPLICATE,
        NOT_APPROVED,
        UNKNOWN_CHARGE,
        RETRY_ASSOCIATION,
        RETRY_VERIFICATION,
        SUPERSEDED_REVIEW,
        REVIEW_REQUIRED
    }
}
