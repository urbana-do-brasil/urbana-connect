package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.reception.PrivateLinkDelivery;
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
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;

import java.math.BigDecimal;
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
    private PrivateLinkDelivery simulatorDelivery;
    private BriefingLinkDeliveryService briefingLinks;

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

    public void setSimulatorDelivery(PrivateLinkDelivery simulatorDelivery, BriefingLinkDeliveryService briefingLinks) {
        this.simulatorDelivery = simulatorDelivery;
        this.briefingLinks = briefingLinks;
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
            boolean captureEvent = isPaidPix(event, payment) || isPaidCard(event, payment);
            Result duplicate = reconcileDuplicate(payment, captureEvent, now);
            if (duplicate != Result.DUPLICATE || !captureEvent) {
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
            return reconcileReleasedJoint(charge, now);
        }
        if (!CHECKOUT_PAID.equals(event.event()) || !charge.uses(PaymentMethod.CREDIT_CARD)) {
            return Result.NOT_APPROVED;
        }
        return verifyJointCheckout(charge, checkout.id(), now);
    }

    private Result verifyJointCheckout(JointCharge charge, String checkoutId, Instant now) {
        if (charge.status() == JointChargeStatus.PENDING_CREATION) {
            return Result.RETRY_ASSOCIATION;
        }
        if (charge.released()) {
            return reconcileReleasedJoint(charge, now);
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
            return reviewAwaitingJointCharge(charge, "AMBIGUOUS_CHECKOUT_PAYMENTS", CHECKOUT_PAID, now);
        }
        AsaasProviderPayment payment = payments.getFirst();
        if (payment.deleted()) {
            return Result.NOT_APPROVED;
        }
        String status = payment.providerStatus();
        if (isTransientCardStatus(status)) {
            return Result.RETRY_VERIFICATION;
        }
        if (!isCapturedCardStatus(status)) {
            return Result.NOT_APPROVED;
        }
        if (!PaymentMethod.CREDIT_CARD.matchesProviderBillingType(payment.billingType())) {
            return reviewAwaitingJointCharge(charge, "PAYMENT_METHOD_MISMATCH", status, now);
        }
        if (payment.checkoutSessionId() != null && !checkoutId.equals(payment.checkoutSessionId())) {
            return reviewAwaitingJointCharge(charge, "CHECKOUT_SESSION_MISMATCH", status, now);
        }
        if (!charge.externalReference().equals(payment.externalReference())) {
            return reviewAwaitingJointCharge(charge, "EXTERNAL_REFERENCE_MISMATCH", status, now);
        }
        return applyJointCapture(charge, payment.value(), status, now);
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

    private Result reviewAwaitingJointCharge(JointCharge charge, String reason, String status, Instant now) {
        if (charge.awaitingPayment()) {
            jointCharges.save(charge.markReview(reason, status, now));
        }
        return Result.REVIEW_REQUIRED;
    }

    private Result processCheckout(AsaasWebhookEvent event, AsaasWebhookEvent.Checkout checkout,
                                   PaymentCharge charge, Instant now) {
        if (charge.status() == PaymentChargeStatus.RELEASED) {
            return reconcileReleasedUnit(charge, now);
        }
        if (!charge.uses(PaymentMethod.CREDIT_CARD)) {
            return reviewAwaitingUnitCharge(charge, "CHECKOUT_EVENT_FOR_NON_CARD_CHARGE", checkout.status(), now);
        }
        if (charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED) {
            return CHECKOUT_PAID.equals(event.event()) ? Result.SUPERSEDED_REVIEW : Result.REVIEW_REQUIRED;
        }
        if (!CHECKOUT_PAID.equals(event.event())) {
            if (charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED) {
                return Result.REVIEW_REQUIRED;
            }
            if (charge.status() == PaymentChargeStatus.AWAITING_PAYMENT) {
                charges.save(charge.recordProviderStatus(checkout.status(), now));
            }
            return Result.NOT_APPROVED;
        }
        return verifyUnitCheckout(charge, checkout.id(), now);
    }

    /**
     * A checkout-level PAID event is only a trigger. The linked payment must be
     * read back from Asaas and must be captured/received with the exact amount,
     * internal reference and card billing type before the page is released.
     */
    private Result verifyUnitCheckout(PaymentCharge charge, String checkoutId, Instant now) {
        if (charge.status() == PaymentChargeStatus.PENDING_CREATION) {
            return Result.RETRY_ASSOCIATION;
        }
        if (asaas == null) {
            return reviewAwaitingUnitCharge(charge, "CHECKOUT_VERIFICATION_UNAVAILABLE", CHECKOUT_PAID, now);
        }
        List<AsaasProviderPayment> payments = asaas.findCheckoutPayments(checkoutId);
        if (payments == null || payments.isEmpty()) {
            recordUnitCheckoutStatus(charge, "CHECKOUT_PAID_UNVERIFIED", now);
            return Result.RETRY_VERIFICATION;
        }
        if (payments.size() > 1) {
            return reviewAwaitingUnitCharge(charge, "AMBIGUOUS_CHECKOUT_PAYMENTS", CHECKOUT_PAID, now);
        }
        AsaasProviderPayment payment = payments.getFirst();
        String status = payment.providerStatus();
        if (payment.deleted()) {
            recordUnitCheckoutStatus(charge, status, now);
            return Result.NOT_APPROVED;
        }
        if (!PaymentMethod.CREDIT_CARD.matchesProviderBillingType(payment.billingType())) {
            return reviewAwaitingUnitCharge(charge, "PAYMENT_METHOD_MISMATCH", status, now);
        }
        if (payment.checkoutSessionId() != null && !checkoutId.equals(payment.checkoutSessionId())) {
            return reviewAwaitingUnitCharge(charge, "CHECKOUT_SESSION_MISMATCH", status, now);
        }
        boolean sameReference = charge.externalReference().equals(payment.externalReference());
        boolean sameAmount = charge.matchesAcceptedAmount(payment.value());
        if (!sameReference || !sameAmount) {
            return reviewAwaitingUnitCharge(charge, !sameReference
                    ? "EXTERNAL_REFERENCE_MISMATCH" : "AMOUNT_MISMATCH", status, now);
        }
        if (!isCapturedCardStatus(status)) {
            recordUnitCheckoutStatus(charge, status, now);
            return isTransientCardStatus(status) ? Result.RETRY_VERIFICATION : Result.NOT_APPROVED;
        }
        return applyUnitCapture(charge, status, now);
    }

    private Result reviewAwaitingUnitCharge(PaymentCharge charge, String reason, String status, Instant now) {
        if (charge.awaitingPayment()) {
            charges.save(charge.markReview(reason, status, now));
        }
        return Result.REVIEW_REQUIRED;
    }

    private void recordUnitCheckoutStatus(PaymentCharge charge, String status, Instant now) {
        if (charge.awaitingPayment()) {
            charges.save(charge.recordProviderStatus(status, now));
        }
    }

    private Result processSingle(AsaasWebhookEvent event, AsaasWebhookEvent.Payment payment,
                                 PaymentCharge charge, Instant now) {
        if (charge.status() == PaymentChargeStatus.RELEASED) {
            return reconcileReleasedUnit(charge, now);
        }
        boolean card = charge.uses(PaymentMethod.CREDIT_CARD);
        boolean captured = card ? isPaidCard(event, payment) : isPaidPix(event, payment);
        if (charge.status() == PaymentChargeStatus.PENDING_CREATION) {
            return captured ? Result.RETRY_ASSOCIATION : Result.NOT_APPROVED;
        }
        if (charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED) {
            return captured ? Result.SUPERSEDED_REVIEW : Result.REVIEW_REQUIRED;
        }
        if (captured) {
            if (!charge.externalReference().equals(payment.externalReference())) {
                return reviewAwaitingUnitCharge(charge, "EXTERNAL_REFERENCE_MISMATCH", payment.status(), now);
            }
            if (!charge.matchesAcceptedAmount(payment.value())) {
                return reviewAwaitingUnitCharge(charge, "AMOUNT_MISMATCH", payment.status(), now);
            }
            return applyUnitCapture(charge, payment.status(), now);
        }
        if (charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED) {
            return Result.REVIEW_REQUIRED;
        }
        if (charge.status() == PaymentChargeStatus.SUPERSEDED) {
            return Result.NOT_APPROVED;
        }
        if (!charge.awaitingPayment()) {
            charges.save(charge.markReview("CHARGE_NOT_AWAITING_PAYMENT", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }
        // Asaas documents CONFIRMED as temporary for Pix on some accounts.
        if (!card && PIX.equals(payment.billingType()) && CONFIRMED_STATUS.equals(payment.status())) {
            charges.save(charge.recordProviderStatus(payment.status(), now));
            return Result.NOT_APPROVED;
        }
        if (isPaidLike(payment)) {
            charges.save(charge.markReview(card ? "PAYMENT_NOT_APPROVED_CREDIT_CARD"
                    : "PAYMENT_NOT_APPROVED_PIX", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }
        charges.save(charge.recordProviderStatus(payment.status(), now));
        return Result.NOT_APPROVED;
    }

    private Result applyUnitCapture(PaymentCharge charge, String status, Instant now) {
        try {
            if (charge.awaitingPayment()) {
                return release(charge, status, now);
            }
            return recordBlockedUnitCapture(charge, status, now);
        } catch (OptimisticLockingFailureException concurrentUpdate) {
            return Result.RETRY_VERIFICATION;
        }
    }

    private Result recordBlockedUnitCapture(PaymentCharge charge, String status, Instant now) {
        return switch (charge.status()) {
            case RELEASED -> reconcileReleasedUnit(charge, now);
            case PAID_ON_SUPERSEDED -> Result.SUPERSEDED_REVIEW;
            case SUPERSEDED -> {
                charges.save(charge.markPaidOnSuperseded(status, now));
                yield Result.SUPERSEDED_REVIEW;
            }
            case PAID_REVIEW_REQUIRED -> {
                charges.save(charge.markReview(charge.reviewReason(), status, now));
                yield Result.REVIEW_REQUIRED;
            }
            default -> Result.RETRY_VERIFICATION;
        };
    }

    private Result release(PaymentCharge charge, String providerStatus, Instant now) {
        if (orders != null) {
            ContractingOrder order = orderOwningUnit(charge.contractingUnitId(), charge.conversationId());
            boolean matches = order != null && order.items().size() == 1
                    && order.items().stream().anyMatch(item ->
                        item.accepted() && item.contractingUnitId().equals(charge.contractingUnitId())
                                && item.termsPresentationId().equals(charge.termsPresentationId()));
            if (order != null && !matches) {
                charges.save(charge.markReview("ORDER_SCOPE_CHANGED", providerStatus, now));
                return Result.REVIEW_REQUIRED;
            }
            if (order == null && orders.findByConversationId(charge.conversationId())
                    .filter(found -> found.items().size() != 1 || found.items().stream().noneMatch(item ->
                            item.accepted() && item.contractingUnitId().equals(charge.contractingUnitId())
                                    && item.termsPresentationId().equals(charge.termsPresentationId())))
                    .isPresent()) {
                charges.save(charge.markReview("ORDER_SCOPE_CHANGED", providerStatus, now));
                return Result.REVIEW_REQUIRED;
            }
        }
        if (!charges.markReleased(charge.id(), providerStatus, now)) {
            return charges.findById(charge.id())
                    .map(latest -> recordBlockedUnitCapture(latest, providerStatus, now))
                    .orElse(Result.RETRY_VERIFICATION);
        }
        reconcileReleasedUnit(charge, now);
        return Result.RELEASED;
    }

    private Result processJoint(AsaasWebhookEvent event, AsaasWebhookEvent.Payment payment,
                                JointCharge charge, Instant now) {
        if (charge.status() == JointChargeStatus.PENDING_CREATION) {
            return isPaidPix(event, payment) ? Result.RETRY_ASSOCIATION : Result.NOT_APPROVED;
        }
        if (charge.status() == JointChargeStatus.RELEASED) {
            return reconcileReleasedJoint(charge, now);
        }
        if (charge.status() == JointChargeStatus.PAID_ON_SUPERSEDED) {
            return Result.SUPERSEDED_REVIEW;
        }
        if (isPaidPix(event, payment)) {
            if (!charge.externalReference().equals(payment.externalReference())) {
                return reviewAwaitingJointCharge(charge, "EXTERNAL_REFERENCE_MISMATCH", payment.status(), now);
            }
            return applyJointCapture(charge, payment.value(), payment.status(), now);
        }
        if (charge.status() == JointChargeStatus.REVIEW_REQUIRED) {
            return Result.REVIEW_REQUIRED;
        }
        if (charge.status() == JointChargeStatus.SUPERSEDED) {
            return Result.NOT_APPROVED;
        }
        if (!charge.awaitingPayment()) {
            jointCharges.save(charge.markReview("CHARGE_NOT_AWAITING_PAYMENT", payment.status(), now));
            return Result.REVIEW_REQUIRED;
        }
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

    private Result applyJointCapture(JointCharge charge, BigDecimal amount, String status, Instant now) {
        try {
            if (charge.status() == JointChargeStatus.SUPERSEDED && amount != null && amount.signum() > 0) {
                return recordBlockedJointCapture(charge, amount, status, now);
            }
            if (!charge.matchesAcceptedAmount(amount)) {
                return reviewAwaitingJointCharge(charge, "AMOUNT_MISMATCH", status, now);
            }
            if (charge.awaitingPayment()) {
                return releaseJoint(charge, amount, status, now);
            }
            return recordBlockedJointCapture(charge, amount, status, now);
        } catch (OptimisticLockingFailureException concurrentUpdate) {
            return Result.RETRY_VERIFICATION;
        }
    }

    private Result releaseJoint(JointCharge charge, BigDecimal amount, String status, Instant now) {
        if (orders != null) {
            ContractingOrder order = orderOwningJoint(charge);
            if (order != null && !jointMatchesOrder(charge, order)) {
                jointCharges.save(charge.markReview("ORDER_SCOPE_CHANGED", status, now));
                return Result.REVIEW_REQUIRED;
            }
            if (order == null && orders.findByConversationId(charge.conversationId())
                    .filter(found -> !jointMatchesOrder(charge, found))
                    .isPresent()) {
                jointCharges.save(charge.markReview("ORDER_SCOPE_CHANGED", status, now));
                return Result.REVIEW_REQUIRED;
            }
        }
        if (!jointCharges.markReleased(charge.id(), status, now)) {
            return jointCharges.findById(charge.id())
                    .map(latest -> recordBlockedJointCapture(latest, amount, status, now))
                    .orElse(Result.RETRY_VERIFICATION);
        }

        reconcileReleasedJoint(charge, now);
        return Result.RELEASED;
    }

    private ContractingOrder orderOwningUnit(String contractingUnitId, String conversationId) {
        Optional<ContractingOrder> found = orders.findByContractingUnitId(contractingUnitId);
        if (found.isPresent()) {
            return found.orElseThrow();
        }
        return orders.findByConversationId(conversationId)
                .filter(order -> order.items().stream().anyMatch(item ->
                        item.contractingUnitId().equals(contractingUnitId)))
                .orElse(null);
    }

    private ContractingOrder orderOwningJoint(JointCharge charge) {
        for (JointChargeItem item : charge.items()) {
            Optional<ContractingOrder> found = orders.findByContractingUnitId(item.contractingUnitId());
            if (found.isPresent()) {
                return found.orElseThrow();
            }
        }
        return orders.findByConversationId(charge.conversationId())
                .filter(order -> jointMatchesOrder(charge, order)
                        || charge.items().stream().anyMatch(item -> order.items().stream()
                                .anyMatch(candidate -> candidate.contractingUnitId()
                                        .equals(item.contractingUnitId()))))
                .orElse(null);
    }

    private static boolean jointMatchesOrder(JointCharge charge, ContractingOrder order) {
        return order.items().size() == charge.items().size()
                && order.items().stream().noneMatch(item -> !item.accepted()
                        || charge.itemByContractingUnitId(item.contractingUnitId())
                            .filter(paid -> paid.termsPresentationId().equals(item.termsPresentationId()))
                            .isEmpty());
    }

    private Result recordBlockedJointCapture(JointCharge charge, BigDecimal amount, String status, Instant now) {
        return switch (charge.status()) {
            case RELEASED -> reconcileReleasedJoint(charge, now);
            case PAID_ON_SUPERSEDED -> Result.SUPERSEDED_REVIEW;
            case SUPERSEDED -> {
                jointCharges.save(charge.markPaidOnSuperseded(amount, status, now));
                yield Result.SUPERSEDED_REVIEW;
            }
            case REVIEW_REQUIRED -> {
                jointCharges.save(charge.recordPaymentUnderReview(amount, status, now));
                yield Result.REVIEW_REQUIRED;
            }
            default -> Result.RETRY_VERIFICATION;
        };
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

    private Result reconcileDuplicate(AsaasWebhookEvent.Payment payment, boolean captureEvent, Instant now) {
        Optional<PaymentCharge> found = findSingleCharge(payment);
        if (found.isPresent()) {
            PaymentCharge released = found.orElseThrow();
            if (released.released()) {
                return reconcileReleasedUnit(released, now);
            }
            return Result.DUPLICATE;
        }
        if (jointCharges != null) {
            Optional<JointCharge> joint = findJointCharge(payment);
            if (joint.isPresent()) {
                JointCharge charge = joint.orElseThrow();
                if (charge.released()) {
                    return reconcileReleasedJoint(charge, now);
                }
                if (charge.status() == JointChargeStatus.PAID_ON_SUPERSEDED) {
                    return Result.SUPERSEDED_REVIEW;
                }
                if (charge.status() == JointChargeStatus.REVIEW_REQUIRED && !captureEvent) {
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
            return reconcileReleasedUnit(charge, now);
        }
        if (CHECKOUT_PAID.equals(event.event()) && charge.uses(PaymentMethod.CREDIT_CARD)) {
            return processCheckout(event, checkout, charge, now);
        }
        if (charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED) {
            return Result.SUPERSEDED_REVIEW;
        }
        if (charge.status() == PaymentChargeStatus.PAID_REVIEW_REQUIRED) {
            return Result.REVIEW_REQUIRED;
        }
        return Result.DUPLICATE;
    }

    private Result reconcileReleasedUnit(PaymentCharge charge, Instant now) {
        deliverSimulatorBriefing(charge.contactId(), charge.conversationId(), now);
        confirmConversation(charge, now);
        notices.recordIfAbsent(BriefingReleaseNotice.queued(charge, now));
        enqueuePaymentNotice(charge);
        return Result.ALREADY_RELEASED;
    }

    private Result reconcileReleasedJoint(JointCharge charge, Instant now) {
        for (JointChargeItem item : charge.items()) {
            deliverSimulatorBriefing(charge.contactId(), charge.conversationId(), conversation ->
                    briefingLinks.reissueReleasedJointLink(conversation, charge.id(), item.contractingUnitId(), now)
                            .ifPresent(link -> simulatorDelivery.showBriefingInSimulator(conversation,
                                    item.contractingUnitId(), item.environmentLabel(), link)));
        }
        confirmJointConversation(charge, now);
        enqueueJointPaymentNotices(charge);
        return Result.ALREADY_RELEASED;
    }

    private void deliverSimulatorBriefing(String contactId, String conversationId, Instant now) {
        deliverSimulatorBriefing(contactId, conversationId, conversation ->
                briefingLinks.reissueCurrentLink(contactId, now)
                        .ifPresent(link -> simulatorDelivery.showBriefingInSimulator(conversation, link)));
    }

    private void deliverSimulatorBriefing(String contactId, String conversationId,
                                          java.util.function.Consumer<ReceptionConversation> deliver) {
        if (simulatorDelivery == null || !contactId.startsWith("poc:")) {
            return;
        }
        try {
            conversations.findByContactId(contactId)
                    .filter(conversation -> conversation.id().equals(conversationId))
                    .ifPresent(deliver);
        } catch (RuntimeException failure) {
            LOGGER.warn("simulator_briefing_delivery_failed: {}", failure.getClass().getSimpleName());
        }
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
        return PAID_EVENT.equals(event.event()) && PAID_STATUS.equals(payment.status()) && PIX.equals(payment.billingType())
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

    private static boolean isTransientCardStatus(String status) {
        return "PENDING".equals(status) || "AWAITING_RISK_ANALYSIS".equals(status) || "AUTHORIZED".equals(status);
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
