package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.TermsAcceptanceUseCase;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.payment.model.TermsNotAcceptedException;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Creates the provider charge from the current accepted terms for one
 * contracting unit. Pix uses the server-created Pix charge; credit card uses
 * an Asaas-hosted single-payment checkout, so card data never reaches this
 * application. It never trusts a client-supplied amount, link or consent.
 */
public class PixCheckoutService {
    private static final Logger LOGGER = LoggerFactory.getLogger(PixCheckoutService.class);
    private static final int CHECKOUT_EXPIRY_MINUTES = 1440;
    private static final SecureRandom RANDOM = new SecureRandom();

    private BriefingLocatorVault locatorVault;
    private FiscalDataService fiscalData;
    private final PaymentProperties properties;
    private final ReceptionConversationGateway conversations;
    private final TermsAcceptanceUseCase termsAcceptance;
    private final CommercialPolicyService policy;
    private final PaymentChargeGateway charges;
    private final BriefingReleaseNoticeGateway notices;
    private final AsaasPaymentGateway gateway;
    private final Clock clock;

    public PixCheckoutService(PaymentProperties properties, ReceptionConversationGateway conversations,
                               TermsAcceptanceUseCase termsAcceptance, CommercialPolicyService policy,
                               PaymentChargeGateway charges, BriefingReleaseNoticeGateway notices,
                               AsaasPaymentGateway gateway, Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.termsAcceptance = Objects.requireNonNull(termsAcceptance, "termsAcceptance");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.charges = Objects.requireNonNull(charges, "charges");
        this.notices = Objects.requireNonNull(notices, "notices");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Additive T09 wiring; without a vault the charge flow is unchanged. */
    public void setBriefingLocatorVault(BriefingLocatorVault locatorVault) {
        this.locatorVault = locatorVault;
    }

    /** Fiscal collection is mandatory in the wired payment flow. */
    public void setFiscalDataService(FiscalDataService fiscalData) {
        this.fiscalData = fiscalData;
    }

    public boolean enabled() {
        return properties.getAsaas().isEnabled() && gateway.available();
    }

    private ExclusiveOperation operations = ExclusiveOperation.unguarded();
    private JointChargeGateway jointCharges;
    private ContractingOrderGateway orders;

    public void setOperations(ExclusiveOperation operations) {
        this.operations = operations;
    }

    public void setJointCharges(JointChargeGateway jointCharges) {
        this.jointCharges = jointCharges;
    }

    public void setContractingOrders(ContractingOrderGateway orders) {
        this.orders = orders;
    }

    public PixCheckoutResult createOrResumeForContact(String contactId) {
        return createOrResumeForContact(contactId, PaymentMethod.PIX.providerBillingType());
    }

    public PixCheckoutResult createOrResumeForContact(String contactId, String method) {
        return operations.run(ExclusiveOperation.paymentKey(contactId), () -> {
            ReceptionConversation conversation = conversations.findByContactId(contactId)
                    .orElseThrow(() -> new IllegalArgumentException("conversation does not exist"));
            return createOrResumeLocked(conversation, method, clock.instant());
        });
    }

    public PixCheckoutResult createOrResume(ReceptionConversation conversation, String method, Instant now) {
        Objects.requireNonNull(conversation, "conversation");
        if (!enabled()) {
            throw new PaymentProviderUnavailableException("Asaas unit checkout is disabled");
        }
        return operations.run(ExclusiveOperation.paymentKey(conversation.contactId()), () -> {
            ReceptionConversation current = conversations.findByContactId(conversation.contactId())
                    .filter(found -> found.id().equals(conversation.id()))
                    .filter(found -> Objects.equals(found.contractingUnitId(), conversation.contractingUnitId()))
                    .filter(found -> Objects.equals(found.selectedService(), conversation.selectedService()))
                    .filter(found -> Objects.equals(found.activeTermsConsentId(), conversation.activeTermsConsentId()))
                    .orElseThrow(() -> new TermsNotAcceptedException("the contracting scope changed before checkout"));
            return createOrResumeLocked(current, method, now);
        });
    }

    private PixCheckoutResult createOrResumeLocked(ReceptionConversation conversation, String method, Instant now) {
        Objects.requireNonNull(now, "now");
        if (!enabled()) {
            throw new PaymentProviderUnavailableException("Asaas unit checkout is disabled");
        }
        PaymentMethod paymentMethod = PaymentMethod.from(method);
        requireConfigured(properties.getAsaas().getApiKey(), "apiKey");

        CurrentTerms terms = requireCurrentTerms(conversation);
        CommercialPolicyService.ServiceFixture service = policy.service(conversation.selectedService());
        BigDecimal amount = service.price();
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalStateException("approved service price is not configured");
        }
        requireCurrentOrder(conversation, terms, amount);
        var unitHistory = charges.findByConversationId(conversation.id());
        CheckoutReconciliation.requireResolved(unitHistory, jointCharges == null
                ? List.of() : jointCharges.findByContactId(conversation.contactId()));
        Set<String> orderUnits = orderUnitIds(conversation);
        if (unitHistory.stream().anyMatch(charge -> charge.current()
                && belongsToOrder(charge.contractingUnitId(), orderUnits)
                && !charge.contractingUnitId().equals(conversation.contractingUnitId()))) {
            throw new IllegalStateException("another unit already has a charge for this order");
        }
        if (fiscalData != null) {
            fiscalData.requireReady(conversation);
        }
        if (jointCharges != null && currentJointForOrder(conversation, orderUnits) != null) {
            throw new IllegalStateException("a joint charge already exists for this contact");
        }

        PaymentCharge current = charges.findCurrentByContractingUnitId(conversation.contractingUnitId())
                .orElse(null);
        if (current != null && current.sameTerms(terms.presentationId(), terms.resource())) {
            if (!current.uses(paymentMethod)) {
                throw new IllegalStateException(
                        "a charge for another payment method already exists for this contracting unit");
            }
            if (current.awaitingPayment()) {
                prepareConversationProjection(conversation, current.id(), now);
            }
            return existing(current);
        }

        String newChargeId = UUID.randomUUID().toString();
        boolean replacing = current != null;
        if (replacing && current.status() == PaymentChargeStatus.RELEASED) {
            throw new IllegalStateException("briefing is already released for this contracting unit");
        }
        String customerId = customerId(conversation, now);
        if (replacing) {
            if (!current.awaitingPayment() || !gateway.supportsCancellation()) {
                throw new IllegalStateException("the existing unit charge cannot be safely replaced");
            }
            ProviderChargeCancellation.cancel(gateway, current.providerChargeId(), current.billingType());
            charges.save(current.supersede(newChargeId, now));
        }

        String rawToken = newBriefingToken();
        PaymentCharge pending = charges.create(PaymentCharge.pendingCreation(newChargeId,
                conversation.id(), conversation.contactId(), conversation.contractingUnitId(),
                conversation.selectedService(), terms.presentationId(), terms.resource(), amount,
                paymentMethod.providerBillingType(), sha256(rawToken), "asaas-unit:" + newChargeId, true, now));

        PaymentCharge staged;
        try {
            staged = switch (paymentMethod) {
                case PIX -> pending.stageActivation(pixCharge(customerId, amount, conversation, pending.id()), now);
                case CREDIT_CARD -> pending.stageActivation(hostedCardCheckout(customerId, amount,
                        service, conversation, pending.id()), now);
            };
        } catch (RuntimeException failure) {
            charges.save(pending.failCreation("PROVIDER_CREATION_FAILED", now));
            if (failure instanceof PaymentProviderUnavailableException unavailable) {
                throw unavailable;
            }
            throw new PaymentProviderUnavailableException(
                    "the payment charge could not be created", failure);
        }

        try {
            staged = charges.save(staged);
        } catch (RuntimeException failure) {
            compensateActivation(staged, now, failure);
            throw new PaymentProviderUnavailableException("the unit charge could not be finalized", failure);
        }

        recordDurableLocator(staged, rawToken, now);
        // Publication is the commit point. An ambiguous acknowledgement here must
        // never trigger cancellation: the committed charge is safe to resume.
        PaymentCharge active;
        try {
            active = charges.save(staged.publishActivation(now));
        } catch (RuntimeException failure) {
            throw new PaymentProviderUnavailableException("unit checkout publication could not be confirmed", failure);
        }
        prepareConversationProjection(conversation, active.id(), now);
        return result(active, rawToken, false);
    }

    private void prepareConversationProjection(ReceptionConversation conversation, String chargeId, Instant now) {
        try {
            ReceptionConversation prepared = policy.prepareProviderPayment(conversation, now);
            if (prepared != conversation) {
                conversations.saveExpected(prepared, conversation.version());
            }
        } catch (IllegalStateException stale) {
            LOGGER.debug("unit_checkout_projection_already_changed charge={}", chargeId);
        }
    }

    /** Null means the order gateway is not wired in a legacy/unit-test setup. */
    private Set<String> orderUnitIds(ReceptionConversation conversation) {
        if (orders == null) {
            return null;
        }
        return orders.findByConversationId(conversation.id())
                .map(order -> {
                    Set<String> units = new LinkedHashSet<>();
                    order.items().forEach(item -> units.add(item.contractingUnitId()));
                    return units;
                })
                .orElse(Set.of());
    }

    private static boolean belongsToOrder(String unitId, Set<String> orderUnits) {
        return orderUnits == null || orderUnits.contains(unitId);
    }

    private static boolean overlaps(JointCharge charge, Set<String> orderUnits) {
        return charge.items().stream().anyMatch(item -> orderUnits == null
                || orderUnits.contains(item.contractingUnitId()));
    }

    private JointCharge currentJointForOrder(ReceptionConversation conversation, Set<String> orderUnits) {
        Optional<JointCharge> newest = jointCharges.findCurrentByContactId(conversation.contactId())
                .filter(charge -> orderUnits == null || overlaps(charge, orderUnits));
        if (newest.isPresent()) {
            return newest.orElseThrow();
        }
        if (orderUnits == null) {
            return null;
        }
        return jointCharges.findByContactId(conversation.contactId()).stream()
                .filter(JointCharge::current)
                .filter(charge -> overlaps(charge, orderUnits))
                .findFirst().orElse(null);
    }

    private void requireCurrentOrder(ReceptionConversation conversation, CurrentTerms terms, BigDecimal amount) {
        if (orders != null && orders.findByConversationId(conversation.id())
                .filter(order -> order.items().size() != 1 || order.items().stream().noneMatch(item ->
                        item.accepted() && item.contractingUnitId().equals(conversation.contractingUnitId())
                                && item.serviceType().equals(conversation.selectedService())
                                && item.environmentLabel().equals(conversation.environmentLabel())
                                && item.environmentSourceMessageId().equals(conversation.environmentSourceMessageId())
                                && item.amount().compareTo(amount) == 0
                                && item.termsPresentationId().equals(terms.presentationId())
                                && item.termsResource().equals(terms.resource())))
                .isPresent()) {
            throw new TermsNotAcceptedException("the charge requires the current accepted order item");
        }
    }

    private void compensateActivation(PaymentCharge staged, Instant now, RuntimeException failure) {
        try {
            PaymentCharge stored = charges.findById(staged.id()).orElseThrow();
            if (stored.status() != PaymentChargeStatus.PENDING_CREATION) {
                return;
            }
            String reason = CheckoutReconciliation.ACTIVATION_NOT_CONFIRMED;
            PaymentCharge review = stored.providerChargeId() == null
                    ? staged.reviewUnpersistedActivation(reason, now)
                    : stored.markReview(reason, stored.providerStatus(), now);
            PaymentCharge blocked = charges.save(review);
            ProviderChargeCancellation.cancel(gateway, blocked.providerChargeId(), blocked.billingType());
            charges.save(blocked.supersede(blocked.id(), now));
        } catch (RuntimeException compensation) {
            failure.addSuppressed(compensation);
        }
    }

    private String customerId(ReceptionConversation conversation, Instant now) {
        return fiscalData == null
                ? requireConfigured(properties.getAsaas().getCustomerId(), "customerId")
                : fiscalData.resolveAsaasCustomerId(conversation, now);
    }

    private AsaasPixCharge pixCharge(String customerId, BigDecimal amount,
                                     ReceptionConversation conversation, String internalChargeId) {
        return gateway.createPixCharge(new PixChargeRequest(customerId, amount,
                LocalDate.now(clock).plusDays(1),
                "Decor " + conversation.selectedService() + " - " + conversation.environmentLabel(),
                internalChargeId));
    }

    private AsaasHostedCheckout hostedCardCheckout(String customerId, BigDecimal amount,
                                                   CommercialPolicyService.ServiceFixture service,
                                                   ReceptionConversation conversation,
                                                   String internalChargeId) {
        String callbackUrl = briefingBaseUrl();
        if (callbackUrl.isBlank()) {
            callbackUrl = "http://localhost:3000";
        }
        String description = service.name() + " - " + conversation.environmentLabel();
        if (description.length() > 150) {
            description = description.substring(0, 150);
        }
        return gateway.createCardCheckout(new HostedCardCheckoutRequest(customerId, amount,
                service.name(), description, internalChargeId, callbackUrl, callbackUrl, callbackUrl,
                CHECKOUT_EXPIRY_MINUTES));
    }

    public PixCheckoutStatus statusForContact(String contactId) {
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalArgumentException("conversation does not exist"));
        PaymentCharge charge = charges.findCurrentByContractingUnitId(conversation.contractingUnitId())
                .orElseThrow(() -> new IllegalStateException("current unit charge does not exist"));
        boolean reviewPending = charge.requiresHumanReview() || charges
                .findByConversationId(conversation.id()).stream()
                .anyMatch(PaymentCharge::requiresHumanReview);
        return new PixCheckoutStatus(charge.id(), charge.status().name(), charge.released(),
                reviewPending, notices.countByChargeId(charge.id()), charge.billingType());
    }

    private CurrentTerms requireCurrentTerms(ReceptionConversation conversation) {
        if (conversation.mode() != ReceptionMode.AI
                || conversation.termsStatus() != TermsStatus.ACCEPTED
                || conversation.activeTermsConsentId() == null
                || conversation.selectedService() == null
                || conversation.contractingUnitId() == null
                || conversation.environmentLabel() == null) {
            throw new TermsNotAcceptedException(
                    "payment requires current accepted terms for one contracting unit");
        }
        if (conversation.paymentStatus() == PaymentStatus.PREPARED
                || conversation.paymentStatus() == PaymentStatus.PROOF_RECEIVED) {
            throw new IllegalStateException("legacy payment evidence is already in progress");
        }
        if (conversation.paymentStatus() == PaymentStatus.CONFIRMED) {
            throw new IllegalStateException("payment is already confirmed for this contracting unit");
        }
        TermsConsentAudit evidence;
        try {
            evidence = termsAcceptance.requireAcceptedEvidence(conversation);
        } catch (IllegalStateException failure) {
            throw new TermsNotAcceptedException("durable terms acceptance evidence is not current");
        }
        String currentResource = policy.termsUrl(conversation.selectedService());
        if (!conversation.selectedService().equals(evidence.serviceType())
                || !conversation.contractingUnitId().equals(evidence.contractingUnitId())
                || !currentResource.equals(evidence.termsResource())) {
            throw new TermsNotAcceptedException("terms presentation is not current for this contracting unit");
        }
        return new CurrentTerms(evidence.presentationId(), evidence.termsResource());
    }

    private void recordDurableLocator(PaymentCharge charge, String rawToken, Instant now) {
        if (locatorVault == null || rawToken == null || rawToken.isBlank()) {
            return;
        }
        String base = briefingBaseUrl();
        if (base.isBlank() || (!base.startsWith("https://") && !base.startsWith("http://"))) {
            LOGGER.warn("briefing_locator_not_recorded_invalid_base charge={} unit={}",
                    charge.id(), charge.contractingUnitId());
            return;
        }
        try {
            locatorVault.record(charge.id(), charge.contractingUnitId(),
                    base + "/briefing/" + rawToken, now);
        } catch (RuntimeException failure) {
            // Payment remains valid; the notice path fails closed later as
            // LOCATOR_UNAVAILABLE instead of rebuilding an insecure link.
            LOGGER.warn("briefing_locator_not_recorded charge={} unit={}", charge.id(),
                    charge.contractingUnitId());
        }
    }

    private PixCheckoutResult existing(PaymentCharge charge) {
        return switch (charge.status()) {
            case AWAITING_PAYMENT, RELEASED, PAID_REVIEW_REQUIRED, PAID_ON_SUPERSEDED ->
                    result(charge, null, true);
            case PENDING_CREATION -> throw new IllegalStateException("charge creation is already in progress");
            case CREATION_FAILED -> throw new IllegalStateException(
                    "the previous charge creation failed and requires review");
            case SUPERSEDED -> throw new IllegalStateException("the charge was superseded");
        };
    }

    private PixCheckoutResult result(PaymentCharge charge, String rawToken, boolean duplicate) {
        String briefingUrl = rawToken == null ? null : briefingBaseUrl() + "/briefing/" + rawToken;
        return new PixCheckoutResult(charge.id(), charge.providerChargeId(), charge.status().name(),
                charge.expectedAmount(), charge.awaitingPayment() ? charge.invoiceUrl() : null,
                charge.awaitingPayment() ? charge.pixPayload() : null, charge.pixExpiresAt(),
                briefingUrl, duplicate, charge.requiresHumanReview(), charge.billingType());
    }

    private String briefingBaseUrl() {
        String value = properties.getBriefingBaseUrl();
        if (value == null || value.isBlank()) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String requireConfigured(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new PaymentProviderUnavailableException("Asaas " + field + " is not configured");
        }
        return value;
    }

    private static String newBriefingToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("unable to hash briefing token", exception);
        }
    }

    private record CurrentTerms(String presentationId, String resource) {
    }
}
