package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.TermsAcceptanceUseCase;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.PixChargeRequest;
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
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Creates the provider charge from the current accepted terms. This class is
 * the only path that can ask Asaas for a Pix charge; it never trusts a
 * client-supplied amount, link or consent.
 */
public class PixCheckoutService {
    private static final String PIX = "PIX";
    private static final SecureRandom RANDOM = new SecureRandom();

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

    public boolean enabled() {
        return properties.getAsaas().isEnabled() && gateway.available();
    }

    public PixCheckoutResult createOrResumeForContact(String contactId) {
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalArgumentException("conversation does not exist"));
        return createOrResume(conversation, PIX, clock.instant());
    }

    public PixCheckoutResult createOrResume(ReceptionConversation conversation, String method, Instant now) {
        Objects.requireNonNull(conversation, "conversation");
        Objects.requireNonNull(now, "now");
        if (!enabled()) {
            throw new PaymentProviderUnavailableException("Asaas Pix checkout is disabled");
        }
        if (!PIX.equals(normalizeMethod(method))) {
            throw new IllegalArgumentException("only PIX is supported by the Asaas checkout");
        }
        String customerId = requireConfigured(properties.getAsaas().getCustomerId(), "customerId");
        requireConfigured(properties.getAsaas().getApiKey(), "apiKey");

        CurrentTerms terms = requireCurrentTerms(conversation);
        BigDecimal amount = policy.service(conversation.selectedService()).price();
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalStateException("approved service price is not configured");
        }

        PaymentCharge current = charges.findCurrentByContractingUnitId(conversation.contractingUnitId())
                .orElse(null);
        if (current != null && current.sameTerms(terms.presentationId(), terms.resource())) {
            return existing(current);
        }

        String idempotencyKey = idempotencyKey(conversation, terms, amount);
        PaymentCharge byKey = charges.findByIdempotencyKey(idempotencyKey).orElse(null);
        if (byKey != null) {
            return existing(byKey);
        }

        String newChargeId = UUID.randomUUID().toString();
        boolean replacing = current != null;
        if (replacing && current.status() == PaymentChargeStatus.RELEASED) {
            throw new IllegalStateException("briefing is already released for this contracting unit");
        }

        String rawToken = newBriefingToken();
        PaymentCharge pending = PaymentCharge.pendingCreation(newChargeId,
                conversation.id(), conversation.contactId(), conversation.contractingUnitId(),
                conversation.selectedService(), terms.presentationId(), terms.resource(), amount,
                sha256(rawToken), idempotencyKey, !replacing, now);
        try {
            pending = charges.create(pending);
        } catch (DuplicateKeyException race) {
            return existing(charges.findByIdempotencyKey(idempotencyKey)
                    .orElseThrow(() -> race));
        }

        AsaasPixCharge providerCharge;
        try {
            providerCharge = gateway.createPixCharge(new PixChargeRequest(customerId, amount,
                    LocalDate.now(clock).plusDays(1),
                    "Decor " + conversation.selectedService() + " - " + conversation.environmentLabel(),
                    pending.id()));
        } catch (RuntimeException failure) {
            charges.save(pending.failCreation("PROVIDER_CREATION_FAILED", now));
            if (failure instanceof PaymentProviderUnavailableException unavailable) {
                throw unavailable;
            }
            throw new PaymentProviderUnavailableException("the Pix charge could not be created", failure);
        }

        PaymentCharge active = charges.save(pending.activate(providerCharge, now));
        if (replacing) {
            charges.save(current.supersede(newChargeId, now));
            active = charges.save(active.makeCurrent(now));
        }
        ReceptionConversation prepared = policy.prepareProviderPayment(conversation, now);
        if (prepared != conversation) {
            conversations.save(prepared);
        }
        return result(active, rawToken, false);
    }

    public PixCheckoutStatus statusForContact(String contactId) {
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalArgumentException("conversation does not exist"));
        PaymentCharge charge = charges.findCurrentByContractingUnitId(conversation.contractingUnitId())
                .orElseThrow(() -> new IllegalStateException("current Pix charge does not exist"));
        boolean reviewPending = charge.requiresHumanReview() || charges
                .findByConversationId(conversation.id()).stream()
                .anyMatch(PaymentCharge::requiresHumanReview);
        return new PixCheckoutStatus(charge.id(), charge.status().name(), charge.released(),
                reviewPending, notices.countByChargeId(charge.id()));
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

    private PixCheckoutResult existing(PaymentCharge charge) {
        return switch (charge.status()) {
            case AWAITING_PAYMENT, RELEASED, PAID_REVIEW_REQUIRED, PAID_ON_SUPERSEDED ->
                    result(charge, null, true);
            case PENDING_CREATION -> throw new IllegalStateException("Pix charge creation is already in progress");
            case CREATION_FAILED -> throw new IllegalStateException(
                    "the previous Pix charge creation failed and requires review");
            case SUPERSEDED -> throw new IllegalStateException("the Pix charge was superseded");
        };
    }

    private PixCheckoutResult result(PaymentCharge charge, String rawToken, boolean duplicate) {
        String briefingUrl = rawToken == null ? null : briefingBaseUrl() + "/briefing/" + rawToken;
        return new PixCheckoutResult(charge.id(), charge.providerChargeId(), charge.status().name(),
                charge.expectedAmount(), charge.invoiceUrl(), charge.pixPayload(), charge.pixExpiresAt(),
                briefingUrl, duplicate, charge.requiresHumanReview());
    }

    private String briefingBaseUrl() {
        String value = properties.getBriefingBaseUrl();
        if (value == null || value.isBlank()) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String idempotencyKey(ReceptionConversation conversation, CurrentTerms terms,
                                         BigDecimal amount) {
        return "asaas-pix:" + conversation.id() + ":" + terms.presentationId() + ":"
                + amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String normalizeMethod(String method) {
        if (method == null || method.isBlank()) {
            throw new IllegalArgumentException("payment method must not be blank");
        }
        return method.trim().toUpperCase(Locale.ROOT);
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
