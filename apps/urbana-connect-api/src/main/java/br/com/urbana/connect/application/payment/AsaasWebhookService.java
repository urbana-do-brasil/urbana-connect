package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.payment.model.BriefingReleaseNotice;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentEventRecord;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentEventGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Applies Asaas webhook events. Only a terminal RECEIVED Pix event for the
 * current charge, with the exact expected amount and external reference, can
 * release the briefing. Event ids are persisted before the business rule.
 */
public class AsaasWebhookService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AsaasWebhookService.class);
    private static final String PAID_EVENT = "PAYMENT_RECEIVED";
    private static final String PAID_STATUS = "RECEIVED";
    private static final String PIX = "PIX";

    private final PaymentEventGateway events;
    private final PaymentChargeGateway charges;
    private final ReceptionConversationGateway conversations;
    private final CommercialPolicyService policy;
    private final BriefingReleaseNoticeGateway notices;
    private final JointChargeGateway jointCharges;
    private final Clock clock;

    public AsaasWebhookService(PaymentEventGateway events, PaymentChargeGateway charges,
                               ReceptionConversationGateway conversations, CommercialPolicyService policy,
                               BriefingReleaseNoticeGateway notices, Clock clock) {
        this(events, charges, conversations, policy, notices, clock, null);
    }

    public AsaasWebhookService(PaymentEventGateway events, PaymentChargeGateway charges,
                               ReceptionConversationGateway conversations, CommercialPolicyService policy,
                               BriefingReleaseNoticeGateway notices, Clock clock,
                               JointChargeGateway jointCharges) {
        this.events = Objects.requireNonNull(events, "events");
        this.charges = Objects.requireNonNull(charges, "charges");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.notices = Objects.requireNonNull(notices, "notices");
        this.jointCharges = jointCharges;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Result process(AsaasWebhookEvent event, String payloadHash) {
        Objects.requireNonNull(event, "event");
        if (event.id() == null || event.id().isBlank()
                || event.event() == null || event.event().isBlank()
                || event.payment() == null || event.payment().id() == null
                || event.payment().id().isBlank()) {
            throw new IllegalArgumentException("provider event is incomplete");
        }
        Instant now = clock.instant();
        AsaasWebhookEvent.Payment payment = event.payment();
        boolean firstDelivery = events.recordIfAbsent(new PaymentEventRecord(event.id(), "ASAAS",
                payment.id(), event.event(), payment.status(), payment.value(),
                payment.externalReference(), payloadHash, now));
        if (!firstDelivery) {
            return reconcileDuplicate(payment, now);
        }

        Optional<PaymentCharge> found = charges.findByProviderChargeId(payment.id());
        if (found.isPresent()) {
            return processSingle(event, payment, found.orElseThrow(), now);
        }
        if (jointCharges != null) {
            Optional<JointCharge> joint = jointCharges.findByProviderChargeId(payment.id());
            if (joint.isPresent()) {
                return processJoint(event, payment, joint.orElseThrow(), now);
            }
        }
        return Result.UNKNOWN_CHARGE;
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
            if (PIX.equals(payment.billingType()) && "CONFIRMED".equals(payment.status())) {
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

        if (!charges.markReleased(charge.id(), payment.status(), now)) {
            PaymentCharge latest = charges.findById(charge.id()).orElse(charge);
            return latest.status() == PaymentChargeStatus.RELEASED
                    ? Result.ALREADY_RELEASED : Result.REVIEW_REQUIRED;
        }

        confirmConversation(charge, now);
        notices.recordIfAbsent(BriefingReleaseNotice.queued(charge, now));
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
            if (PIX.equals(payment.billingType()) && "CONFIRMED".equals(payment.status())) {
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

        if (!jointCharges.markReleased(charge.id(), payment.status(), now)) {
            JointCharge latest = jointCharges.findById(charge.id()).orElse(charge);
            return latest.released() ? Result.ALREADY_RELEASED : Result.REVIEW_REQUIRED;
        }

        confirmJointConversation(charge, now);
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

    private Result reconcileDuplicate(AsaasWebhookEvent.Payment payment, Instant now) {
        Optional<PaymentCharge> found = charges.findByProviderChargeId(payment.id());
        if (found.isPresent()) {
            PaymentCharge released = found.orElseThrow();
            if (released.released()) {
                confirmConversation(released, now);
                notices.recordIfAbsent(BriefingReleaseNotice.queued(released, now));
                return Result.ALREADY_RELEASED;
            }
            return Result.DUPLICATE;
        }
        if (jointCharges != null) {
            Optional<JointCharge> joint = jointCharges.findByProviderChargeId(payment.id());
            if (joint.isPresent()) {
                JointCharge charge = joint.orElseThrow();
                if (charge.released()) {
                    confirmJointConversation(charge, now);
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

    private static boolean isPaidLike(AsaasWebhookEvent.Payment payment) {
        return PAID_STATUS.equals(payment.status()) || "CONFIRMED".equals(payment.status());
    }

    public enum Result {
        RELEASED,
        ALREADY_RELEASED,
        DUPLICATE,
        NOT_APPROVED,
        UNKNOWN_CHARGE,
        SUPERSEDED_REVIEW,
        REVIEW_REQUIRED
    }
}
