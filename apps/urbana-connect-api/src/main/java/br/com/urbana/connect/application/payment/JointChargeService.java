package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.payment.model.FreshAcceptanceRequiredException;
import br.com.urbana.connect.domain.payment.model.HostedCardCheckoutRequest;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeCancellationRequiresReviewException;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentRequestGateway;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
import br.com.urbana.connect.domain.payment.model.TermsNotAcceptedException;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.TermsConsentAudit;
import br.com.urbana.connect.domain.reception.model.TermsConsentStatus;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.TermsConsentAuditGateway;
import org.springframework.dao.DuplicateKeyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Creates one itemized provider charge from several explicitly accepted units.
 * The server never trusts a client amount, service or acceptance claim: every
 * item is derived from durable acceptance evidence for the same contact and
 * conversation. A revision must carry fresh evidence per unit and removes the
 * previous charge at the provider before it becomes current.
 */
public class JointChargeService {
    private static final Logger LOGGER = LoggerFactory.getLogger(JointChargeService.class);
    private static final int CHECKOUT_EXPIRY_MINUTES = 1440;
    private static final SecureRandom RANDOM = new SecureRandom();

    private BriefingLocatorVault locatorVault;
    private MinorConsentGate minorConsent;
    private MinorConsentRequestGateway minorRequests;
    private ContractingOrderGateway orders;
    private FiscalDataService fiscalData;
    private final PaymentProperties properties;
    private final ReceptionConversationGateway conversations;
    private final TermsConsentAuditGateway audits;
    private final CommercialPolicyService policy;
    private final JointChargeGateway charges;
    private final AsaasPaymentGateway asaas;
    private final Clock clock;

    public JointChargeService(PaymentProperties properties, ReceptionConversationGateway conversations,
                              TermsConsentAuditGateway audits, CommercialPolicyService policy,
                              JointChargeGateway charges, AsaasPaymentGateway asaas, Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.audits = Objects.requireNonNull(audits, "audits");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.charges = Objects.requireNonNull(charges, "charges");
        this.asaas = Objects.requireNonNull(asaas, "asaas");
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

    public void setMinorConsent(MinorConsentGate gate, MinorConsentRequestGateway requests) {
        this.minorConsent = gate;
        this.minorRequests = requests;
    }

    public void setContractingOrders(ContractingOrderGateway orders) {
        this.orders = orders;
    }

    private ExclusiveOperation operations = ExclusiveOperation.unguarded();
    private PaymentChargeGateway unitCharges;

    public void setOperations(ExclusiveOperation operations) {
        this.operations = operations;
    }

    public void setUnitCharges(PaymentChargeGateway unitCharges) {
        this.unitCharges = unitCharges;
    }

    public boolean enabled() {
        return properties.getAsaas().isEnabled() && asaas.available();
    }

    public JointChargeResult createOrResumeForContact(String contactId, JointChargeCheckoutRequest request) {
        Objects.requireNonNull(request, "request");
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalArgumentException("conversation does not exist"));
        return createOrResume(conversation, request.termsPresentationIds(), request.method(), clock.instant());
    }

    public JointChargeResult statusForContact(String contactId) {
        return charges.findCurrentByContactId(contactId)
                .map(charge -> result(charge, Map.of(), true))
                .orElseThrow(() -> new IllegalStateException("current joint charge does not exist"));
    }

    public List<JointChargeResult> historyForContact(String contactId) {
        return charges.findByContactId(contactId).stream()
                .map(charge -> result(charge, Map.of(), true))
                .toList();
    }

    public JointChargeResult createOrResume(ReceptionConversation conversation,
                                            List<String> termsPresentationIds, String method,
                                            Instant now) {
        Objects.requireNonNull(conversation, "conversation");
        return operations.run(ExclusiveOperation.paymentKey(conversation.contactId()),
                () -> createOrResumeLocked(conversation, termsPresentationIds, method, now));
    }

    private JointChargeResult createOrResumeLocked(ReceptionConversation conversation,
                                                   List<String> termsPresentationIds, String method, Instant now) {
        Objects.requireNonNull(now, "now");
        if (!enabled()) {
            throw new PaymentProviderUnavailableException("Asaas joint checkout is disabled");
        }
        PaymentMethod paymentMethod = PaymentMethod.from(method);
        requireConfigured(properties.getAsaas().getApiKey(), "apiKey");

        List<JointChargeItemDraft> drafts = evidenceDrafts(conversation, termsPresentationIds, now);
        requireMinorConsents(conversation.id(), drafts);
        if (unitCharges != null && unitCharges.findByConversationId(conversation.id()).stream()
                .anyMatch(charge -> charge.current() && (charge.awaitingPayment()
                        || charge.released() || charge.requiresHumanReview() || charge.providerChargeId() == null))) {
            throw new IllegalStateException("a unit charge already exists for this order");
        }
        BigDecimal total = total(drafts);
        String idempotencyKey = idempotencyKey(conversation.contactId(), drafts, total, paymentMethod);

        JointCharge current = charges.findCurrentByContactId(conversation.contactId()).orElse(null);
        if (current != null) {
            boolean sameItems = current.sameItems(drafts);
            boolean sameMethod = paymentMethod.matchesProviderBillingType(current.billingType());
            if (sameItems && sameMethod) {
                return existing(current);
            }
            if (current.status() == JointChargeStatus.RELEASED) {
                throw new IllegalStateException("briefing is already released for this joint charge");
            }
            if (current.status() != JointChargeStatus.AWAITING_PAYMENT) {
                throw new IllegalStateException(
                        "current joint charge requires human review before a new charge");
            }
            if (!sameItems) {
                requireFreshAcceptance(current, drafts);
            }
            if (!asaas.supportsCancellation()) {
                throw new PaymentProviderUnavailableException(
                        "the payment provider cannot deactivate the superseded joint charge");
            }
        } else {
            JointCharge byKey = charges.findByIdempotencyKey(idempotencyKey).orElse(null);
            if (byKey != null) {
                return existing(byKey);
            }
        }

        String customerId = customerId(conversation, now);
        Map<String, String> rawTokens = new LinkedHashMap<>();
        Map<String, String> tokenHashes = new LinkedHashMap<>();
        for (JointChargeItemDraft draft : drafts) {
            String rawToken = newBriefingToken();
            rawTokens.put(draft.contractingUnitId(), rawToken);
            tokenHashes.put(draft.contractingUnitId(), sha256(rawToken));
        }

        String newChargeId = UUID.randomUUID().toString();
        if (current != null) {
            closePreviousCharge(current, newChargeId, now);
        }
        JointCharge pending = JointCharge.pendingCreation(newChargeId, conversation.contactId(),
                conversation.id(), drafts, tokenHashes, idempotencyKey, paymentMethod, now);
        try {
            pending = charges.create(pending);
        } catch (DuplicateKeyException race) {
            return existing(charges.findByIdempotencyKey(idempotencyKey)
                    .orElseThrow(() -> race));
        }

        JointCharge active;
        try {
            active = switch (paymentMethod) {
                case PIX -> pending.activate(asaas.createPixCharge(new PixChargeRequest(customerId,
                        pending.expectedAmount(), LocalDate.now(clock).plusDays(1),
                        pending.providerDescription(), pending.id())), now);
                case CREDIT_CARD -> pending.activate(
                        asaas.createCardCheckout(cardCheckout(customerId, pending)), now);
            };
        } catch (RuntimeException failure) {
            charges.save(pending.failCreation("PROVIDER_CREATION_FAILED", now));
            if (failure instanceof PaymentProviderUnavailableException unavailable) {
                throw unavailable;
            }
            throw new PaymentProviderUnavailableException(
                    "the joint charge could not be created", failure);
        }

        try {
            active = charges.save(active);
            active = charges.save(active.makeCurrent(now));
        } catch (RuntimeException replacementFailure) {
            compensateFailedReplacement(active, now, replacementFailure);
            throw new JointChargeCancellationRequiresReviewException(
                    "the joint replacement could not be finalized", replacementFailure);
        }

        recordDurableLocators(active, rawTokens, now);
        prepareConversationProjection(active, now);
        return result(active, rawTokens, false);
    }

    private void closePreviousCharge(JointCharge current, String replacementId, Instant now) {
        try {
            ProviderChargeCancellation.cancel(asaas, current.providerChargeId(), current.billingType());
        } catch (RuntimeException failure) {
            charges.save(current.blockForReview("SUPERSEDED_CHARGE_CANCELLATION_FAILED", now));
            throw new JointChargeCancellationRequiresReviewException(
                    "the superseded joint charge could not be deactivated", failure);
        }
        charges.save(current.supersede(replacementId, now));
    }

    private String customerId(ReceptionConversation conversation, Instant now) {
        return fiscalData == null
                ? requireConfigured(properties.getAsaas().getCustomerId(), "customerId")
                : fiscalData.resolveAsaasCustomerId(conversation, now);
    }

    private void requireMinorConsents(String conversationId, List<JointChargeItemDraft> drafts) {
        if (minorConsent == null || minorRequests == null) {
            return;
        }
        long revision = orders == null ? -1L
                : orders.findByConversationId(conversationId).map(ContractingOrder::revision).orElse(-1L);
        for (JointChargeItemDraft draft : drafts) {
            minorRequests.findLatestByContractingUnitId(draft.contractingUnitId())
                    .ifPresent(request -> minorConsent.requireAccepted(request.contractingUnitId(),
                            revision >= 0 ? revision : request.orderRevision()));
        }
    }

    private HostedCardCheckoutRequest cardCheckout(String customerId, JointCharge charge) {
        String base = briefingBaseUrl();
        String callback = base.isBlank() ? "http://localhost:3000" : base;
        List<HostedCardCheckoutRequest.Item> items = charge.items().stream()
                .map(item -> new HostedCardCheckoutRequest.Item(
                        limit(item.serviceName(), 30),
                        limit(item.serviceName() + " — " + item.environmentLabel(), 150),
                        item.amount(), item.itemId()))
                .toList();
        return new HostedCardCheckoutRequest(customerId, items, charge.id(), callback, callback,
                callback, CHECKOUT_EXPIRY_MINUTES);
    }

    private static String limit(String value, int length) {
        return value.substring(0, Math.min(value.length(), length));
    }

    private void recordDurableLocators(JointCharge charge, Map<String, String> rawTokens, Instant now) {
        if (locatorVault == null || rawTokens == null || rawTokens.isEmpty()) {
            return;
        }
        String base = briefingBaseUrl();
        if (base.isBlank() || (!base.startsWith("https://") && !base.startsWith("http://"))) {
            LOGGER.warn("briefing_locator_not_recorded_invalid_base charge={}", charge.id());
            return;
        }
        for (JointChargeItem item : charge.items()) {
            String rawToken = rawTokens.get(item.contractingUnitId());
            if (rawToken == null || rawToken.isBlank()) {
                continue;
            }
            try {
                locatorVault.record(charge.id(), item.contractingUnitId(),
                        base + "/briefing/" + rawToken, now);
            } catch (RuntimeException failure) {
                LOGGER.warn("briefing_locator_not_recorded charge={} unit={}", charge.id(),
                        item.contractingUnitId());
            }
        }
    }

    private void compensateFailedReplacement(JointCharge replacement, Instant now, RuntimeException cause) {
        try {
            ProviderChargeCancellation.cancel(asaas, replacement.providerChargeId(), replacement.billingType());
            charges.save(replacement.abandon("REVISION_CANCELLED_AFTER_PROVIDER_FAILURE", now));
        } catch (RuntimeException compensationFailure) {
            cause.addSuppressed(compensationFailure);
            charges.save(replacement.markReview("REVISION_CHARGE_COULD_NOT_BE_CANCELLED",
                    replacement.providerStatus(), now));
        }
    }

    private List<JointChargeItemDraft> evidenceDrafts(ReceptionConversation conversation,
                                                      List<String> presentationIds, Instant now) {
        if (presentationIds == null || presentationIds.size() < 2) {
            throw new IllegalArgumentException("a joint charge requires at least two contracting units");
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String presentationId : presentationIds) {
            if (presentationId == null || presentationId.isBlank()) {
                throw new IllegalArgumentException("termsPresentationId must not be blank");
            }
            if (!unique.add(presentationId)) {
                throw new IllegalArgumentException("termsPresentationId must be unique per unit");
            }
        }
        List<JointChargeItemDraft> drafts = unique.stream()
                .map(id -> draftFromEvidence(conversation, id, now))
                .sorted(Comparator.comparing(JointChargeItemDraft::contractingUnitId))
                .toList();
        long distinctUnits = drafts.stream().map(JointChargeItemDraft::contractingUnitId).distinct().count();
        if (distinctUnits != drafts.size()) {
            throw new IllegalArgumentException("a contracting unit can appear only once in a joint charge");
        }
        return drafts;
    }

    private JointChargeItemDraft draftFromEvidence(ReceptionConversation conversation,
                                                   String presentationId, Instant now) {
        TermsConsentAudit audit = audits.findByPresentationId(presentationId)
                .orElseThrow(() -> new TermsNotAcceptedException(
                        "terms presentation evidence is missing for " + presentationId));
        if (audit.status() != TermsConsentStatus.ACCEPTED
                || !conversation.contactId().equals(audit.contactId())
                || !conversation.id().equals(audit.conversationId())) {
            throw new TermsNotAcceptedException(
                    "terms acceptance evidence is not current for this conversation");
        }
        if (audit.acceptedAt() == null || audit.acceptedAt().isAfter(now)) {
            throw new TermsNotAcceptedException("terms acceptance evidence has no valid acceptance time");
        }
        Optional<TermsConsentAudit> latest = audits.findLatestAccepted(audit.conversationId(),
                audit.contractingUnitId());
        if (latest.isPresent() && !latest.orElseThrow().presentationId().equals(presentationId)) {
            throw new TermsNotAcceptedException(
                    "a newer terms acceptance exists for this contracting unit");
        }
        CommercialPolicyService.ServiceFixture service = policy.service(audit.serviceType());
        if (!service.termsUrl().equals(audit.termsResource())) {
            throw new TermsNotAcceptedException(
                    "terms presentation is not current for this contracting unit");
        }
        if (service.price() == null || service.price().signum() <= 0) {
            throw new IllegalStateException("approved service price is not configured");
        }
        return new JointChargeItemDraft(audit.contractingUnitId(), audit.conversationId(),
                audit.serviceType(), service.name(), audit.environmentLabelSnapshot(),
                audit.environmentSourceMessageId(), audit.presentationId(), audit.termsResource(),
                audit.termsVersion(), audit.acceptanceMessageId(), audit.acceptanceEventId(),
                audit.acceptanceTextExact(), audit.acceptedAt(), service.price());
    }

    private static void requireFreshAcceptance(JointCharge current,
                                               List<JointChargeItemDraft> drafts) {
        boolean fresh = drafts.stream()
                .allMatch(draft -> draft.acceptedAt().isAfter(current.createdAt()));
        if (!fresh) {
            throw new FreshAcceptanceRequiredException(
                    "changing the joint summary requires fresh acceptance evidence for every unit");
        }
    }

    private void prepareConversationProjection(JointCharge charge, Instant now) {
        ReceptionConversation conversation = conversations.findByContactId(charge.contactId()).orElse(null);
        if (conversation == null || charge.items().stream().noneMatch(item -> matches(conversation, item))) {
            return;
        }
        try {
            ReceptionConversation prepared = policy.prepareProviderPayment(conversation, now);
            if (prepared != conversation) {
                conversations.saveExpected(prepared, conversation.version());
            }
        } catch (IllegalStateException ignored) {
            // The provider charge and its per-unit release evidence are already
            // durable. A racing conversation transition must not hide them.
        }
    }

    private static boolean matches(ReceptionConversation conversation, JointChargeItem item) {
        return conversation.id().equals(item.conversationId())
                && Objects.equals(conversation.contractingUnitId(), item.contractingUnitId())
                && Objects.equals(conversation.selectedService(), item.serviceType())
                && Objects.equals(conversation.activeTermsConsentId(), item.termsPresentationId());
    }

    private JointChargeResult existing(JointCharge charge) {
        return switch (charge.status()) {
            case AWAITING_PAYMENT, RELEASED, PAID_ON_SUPERSEDED, REVIEW_REQUIRED ->
                    result(charge, Map.of(), true);
            case PENDING_CREATION -> throw new IllegalStateException(
                    "joint charge creation is already in progress");
            case CREATION_FAILED -> throw new IllegalStateException(
                    "the previous joint charge creation failed and requires review");
            case SUPERSEDED -> throw new IllegalStateException("the joint charge was superseded");
        };
    }

    private JointChargeResult result(JointCharge charge, Map<String, String> rawTokens,
                                     boolean duplicate) {
        List<JointChargeResult.Item> items = charge.items().stream().map(item -> {
            String rawToken = rawTokens.get(item.contractingUnitId());
            return new JointChargeResult.Item(item.itemId(), item.contractingUnitId(),
                    item.serviceType(), item.serviceName(), item.environmentLabel(), item.amount(),
                    item.status().name(), item.released(), item.requiresHumanReview(),
                    item.reviewReason(), item.releasedAt(),
                    rawToken == null ? null : briefingBaseUrl() + "/briefing/" + rawToken,
                    new JointChargeResult.Evidence(item.termsPresentationId(), item.termsResource(),
                            item.termsVersion(), item.acceptanceMessageId(),
                            item.acceptanceEventId(), item.acceptanceTextExact(), item.acceptedAt()));
        }).toList();
        boolean review = charge.requiresHumanReview()
                || items.stream().anyMatch(JointChargeResult.Item::requiresHumanReview);
        return new JointChargeResult(charge.id(), charge.providerChargeId(), charge.status().name(),
                charge.expectedAmount(), charge.itemizedSummary(), charge.invoiceUrl(),
                charge.pixPayload(), charge.pixExpiresAt(), duplicate, charge.current(),
                charge.released(), review, charge.reviewReason(), charge.paidAmount(),
                charge.paidAt(), charge.supersededByChargeId(), charge.createdAt(),
                charge.updatedAt(), charge.releasedAt(), items);
    }

    private String briefingBaseUrl() {
        String value = properties.getBriefingBaseUrl();
        if (value == null || value.isBlank()) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static BigDecimal total(List<JointChargeItemDraft> drafts) {
        return drafts.stream()
                .map(JointChargeItemDraft::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private static String idempotencyKey(String contactId, List<JointChargeItemDraft> drafts,
                                         BigDecimal total, PaymentMethod method) {
        String evidence = drafts.stream()
                .sorted(Comparator.comparing(JointChargeItemDraft::contractingUnitId))
                .map(draft -> draft.contractingUnitId() + "=" + draft.termsPresentationId())
                .reduce((left, right) -> left + "|" + right)
                .orElseThrow();
        String key = "asaas-joint:" + contactId + ":" + evidence + ":"
                + total.setScale(2, RoundingMode.HALF_UP).toPlainString();
        return method == PaymentMethod.PIX ? key : key + ":" + method.providerBillingType();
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
}
