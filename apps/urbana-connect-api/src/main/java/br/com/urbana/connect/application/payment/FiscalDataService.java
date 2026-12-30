package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.FiscalDataLockedException;
import br.com.urbana.connect.domain.payment.model.FiscalDataRequiredException;
import br.com.urbana.connect.domain.payment.model.FiscalDataTooEarlyException;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentRequestGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.springframework.dao.DuplicateKeyException;

import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Collects and validates the fiscal identity once per open order, after the
 * applicable terms acceptance and before any Pix or card charge exists. The
 * same Asaas customer is reused across the units of the order. It never issues
 * an invoice: fiscal emission stays in Urbana's existing manual process.
 */
public class FiscalDataService implements PaymentReadinessGate {
    private final FiscalProfileGateway profiles;
    private final AsaasPaymentGateway asaas;
    private final ReceptionConversationGateway conversations;
    private final Clock clock;
    private MinorConsentGate minorConsent;
    private MinorConsentRequestGateway minorRequests;
    private ContractingOrderGateway orders;
    private ChannelAddressGateway addresses;

    public FiscalDataService(FiscalProfileGateway profiles, AsaasPaymentGateway asaas,
                             ReceptionConversationGateway conversations, Clock clock) {
        this.profiles = Objects.requireNonNull(profiles, "profiles");
        this.asaas = Objects.requireNonNull(asaas, "asaas");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public FiscalDataResult submit(String contactId, FiscalDataInput input) {
        Objects.requireNonNull(input, "input");
        ReceptionConversation conversation = conversations.findByContactId(contactId)
                .orElseThrow(() -> new IllegalArgumentException("conversation does not exist"));
        requireTermsAccepted(conversation);
        Instant now = clock.instant();

        FiscalProfile candidate = FiscalProfile.create(UUID.randomUUID().toString(),
                conversation.id(), conversation.contactId(), input.personType(), input.name(),
                input.taxId(), input.email(), input.phone(), input.toAddress(), now);

        FiscalProfile existing = profiles.findByConversationId(conversation.id()).orElse(null);
        if (existing != null) {
            if (!existing.fiscalContentEquals(candidate)) {
                throw new FiscalDataLockedException(
                        "fiscal data is already recorded for this order; a correction requires human review");
            }
            FiscalProfile current = withPhone(existing, candidate.phone(), now);
            return new FiscalDataResult(resolveCustomer(current, now), true);
        }

        FiscalProfile saved;
        try {
            saved = profiles.save(candidate);
        } catch (DuplicateKeyException race) {
            FiscalProfile concurrent = profiles.findByConversationId(conversation.id())
                    .orElseThrow(() -> race);
            if (!concurrent.fiscalContentEquals(candidate)) {
                throw new FiscalDataLockedException(
                        "fiscal data is already recorded for this order; a correction requires human review");
            }
            FiscalProfile current = withPhone(concurrent, candidate.phone(), now);
            return new FiscalDataResult(resolveCustomer(current, now), true);
        }
        return new FiscalDataResult(resolveCustomer(saved, now), false);
    }

    /** Optional order boundary: fiscal data is only accepted after every current item accepts. */
    public void setContractingOrders(ContractingOrderGateway orders) {
        this.orders = orders;
    }

    /** Optional channel address lookup used as Asaas phone fallback for WhatsApp contacts. */
    public void setChannelAddresses(ChannelAddressGateway addresses) {
        this.addresses = addresses;
    }

    /** Optional boundary wired by the payment configuration when minors consent is enabled. */
    public void setMinorConsent(MinorConsentGate gate, MinorConsentRequestGateway requests) {
        this.minorConsent = gate;
        this.minorRequests = requests;
    }

    @Override
    public void requireReady(ReceptionConversation conversation) {
        requireForConversation(conversation);
        requireMinorConsentIfRequested(conversation);
    }

    private void requireMinorConsentIfRequested(ReceptionConversation conversation) {
        if (minorConsent == null || minorRequests == null || conversation.contractingUnitId() == null) {
            return;
        }
        minorRequests.findLatestByContractingUnitId(conversation.contractingUnitId())
                .ifPresent(request -> {
                    long revision = orders == null ? request.orderRevision()
                            : orders.findByConversationId(conversation.id())
                                    .map(order -> order.revision())
                                    .orElse(request.orderRevision());
                    minorConsent.requireAccepted(request.contractingUnitId(), revision);
                });
    }

    public FiscalProfile requireForConversation(ReceptionConversation conversation) {
        Objects.requireNonNull(conversation, "conversation");
        return profiles.findByConversationId(conversation.id())
                .orElseThrow(() -> new FiscalDataRequiredException(
                        "fiscal data is required before the payment charge is created"));
    }

    /**
     * Provider id used by both single-unit and joint charges. A customer
     * explicitly chosen by finance is respected and only its phone is
     * reconciled directly; an automatically matched customer is verified
     * before any phone update so another customer is never created or changed.
     */
    public String resolveAsaasCustomerId(ReceptionConversation conversation, Instant now) {
        return resolveCustomer(requireForConversation(conversation), now).asaasCustomerId();
    }

    private FiscalProfile resolveCustomer(FiscalProfile profile, Instant now) {
        if (profiles.pendingReview(profile.id())) {
            throw new FiscalReviewRequiredException("awaiting finance");
        }
        String phone = resolvePhone(profile);
        var reviewed = profiles.findReviewedByFinance(profile.id());
        if (reviewed.isPresent()) {
            FiscalProfile current = reviewed.get();
            String reviewedCustomerId = current.asaasCustomerId();
            if (reviewedCustomerId == null || reviewedCustomerId.isBlank()
                    || !reviewedCustomerId.equals(profile.asaasCustomerId())) {
                throw new FiscalReviewRequiredException("customer binding changed, retry");
            }
            // Finance explicitly chose this customer. Keep that durable decision
            // and reconcile only this provider id, without repeating the lookup.
            if (phone != null) {
                asaas.reconcileCustomerPhone(reviewedCustomerId, phone);
            }
            return current;
        }
        String boundCustomerId = profile.asaasCustomerId();
        boolean bound = boundCustomerId != null && !boundCustomerId.isBlank();
        if (bound && phone == null) {
            return profile;
        }
        if (bound) {
            return reconcileAutoBoundCustomer(profile, boundCustomerId, phone, now);
        }
        return bindNewCustomer(profile, phone, now);
    }

    private FiscalProfile reconcileAutoBoundCustomer(FiscalProfile profile, String boundCustomerId,
                                                     String phone, Instant now) {
        AsaasCustomer customer;
        try {
            customer = asaas.reconcileBoundCustomer(boundCustomerId, customerRequest(profile, phone));
        } catch (FiscalReviewRequiredException review) {
            reopenReview(profile, boundCustomerId, now);
            throw review;
        }
        if (!boundCustomerId.equals(customer.customerId())) {
            reopenReview(profile, boundCustomerId, now);
            throw new FiscalReviewRequiredException("customer changed, retry");
        }
        return profile;
    }

    private FiscalProfile bindNewCustomer(FiscalProfile profile, String phone, Instant now) {
        AsaasCustomer customer;
        try {
            customer = asaas.ensureCustomer(customerRequest(profile, phone));
        } catch (FiscalReviewRequiredException review) {
            profiles.flagReview(profile.id());
            throw review;
        }
        FiscalProfile resolved = profile.withAsaasCustomer(customer.customerId(), now);
        if (!profiles.bindCustomer(resolved, false)) {
            throw new FiscalReviewRequiredException("customer changed, retry");
        }
        return resolved;
    }

    private void reopenReview(FiscalProfile profile, String boundCustomerId, Instant now) {
        if (!profiles.reopenReview(profile.id(), boundCustomerId, now)) {
            throw new FiscalReviewRequiredException("customer binding changed, retry");
        }
    }

    private static AsaasCustomerRequest customerRequest(FiscalProfile profile, String phone) {
        return new AsaasCustomerRequest(profile.name(),
                profile.taxId(), profile.email(), profile.personType().asaasValue(),
                profile.address().postalCode(), profile.address().street(), profile.address().number(),
                profile.address().complement(), profile.address().district(), profile.address().city(),
                profile.address().state(), profile.address().country(), phone);
    }

    private FiscalProfile withPhone(FiscalProfile profile, String phone, Instant now) {
        if (phone == null || phone.equals(profile.phone())) {
            return profile;
        }
        if (!profiles.updatePhone(profile.id(), phone, now)) {
            throw new FiscalDataLockedException("fiscal profile is no longer available to update");
        }
        return profile.withPhone(phone, now);
    }

    private String resolvePhone(FiscalProfile profile) {
        if (profile.phone() != null && !profile.phone().isBlank()) {
            return profile.phone();
        }
        if (addresses == null) {
            return null;
        }
        return addresses.findAddress(profile.contactId())
                .map(AsaasCustomerRequest::normalizeBrazilianPhone)
                .orElse(null);
    }

    void requireTermsAccepted(ReceptionConversation conversation) {
        if (conversation.termsStatus() != TermsStatus.ACCEPTED
                || conversation.activeTermsConsentId() == null
                || conversation.contractingUnitId() == null) {
            throw new FiscalDataTooEarlyException(
                    "fiscal data is collected only after the current terms acceptance");
        }
        if (orders != null) {
            orders.findByConversationId(conversation.id())
                    .filter(order -> !order.empty())
                    .filter(order -> !order.allAccepted())
                    .ifPresent(order -> {
                        throw new FiscalDataTooEarlyException(
                                "fiscal data is collected only after every current item accepts");
                    });
        }
    }
}
