package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.AsaasCustomer;
import br.com.urbana.connect.domain.payment.model.AsaasCustomerRequest;
import br.com.urbana.connect.domain.payment.model.FiscalDataLockedException;
import br.com.urbana.connect.domain.payment.model.FiscalDataRequiredException;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentException;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentRequest;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentRequestGateway;
import br.com.urbana.connect.domain.payment.model.FiscalDataTooEarlyException;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.TermsStatus;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FiscalDataServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String CONTACT_ID = "contact-1";

    private final ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
    private final AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
    private final InMemoryProfiles profiles = new InMemoryProfiles();
    private final FiscalDataService service = new FiscalDataService(profiles, asaas,
            conversations, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void acceptedConversation() {
        ReceptionConversation conversation = ReceptionConversation.start(
                "conversation-1", CONTACT_ID, NOW.minusSeconds(20));
        conversation = conversation.bindContractingUnit("unit-1", "sala",
                "environment-message-1", NOW.minusSeconds(19));
        conversation = conversation.selectService("DECOR_INTERIORES", NOW.minusSeconds(18));
        conversation = conversation.presentTerms(NOW.minusSeconds(17));
        conversation = conversation.activateTermsConsent("terms-1", NOW.minusSeconds(16));
        conversation = conversation.acceptTerms(NOW.minusSeconds(15));
        when(conversations.findByContactId(CONTACT_ID)).thenReturn(Optional.of(conversation));
        when(asaas.ensureCustomer(any())).thenReturn(new AsaasCustomer("cus_1", "Ana Souza",
                "52998224725"));
    }

    @Test
    void recordsTheFiscalProfileOnceAndReusesTheAsaasCustomer() {
        FiscalDataResult first = service.submit(CONTACT_ID, input("Ana Souza", "529.982.247-25"));
        FiscalDataResult second = service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));

        assertThat(first.duplicate()).isFalse();
        assertThat(first.profile().asaasCustomerId()).isEqualTo("cus_1");
        assertThat(second.duplicate()).isTrue();
        assertThat(second.profile().asaasCustomerId()).isEqualTo("cus_1");
        assertThat(profiles.store).hasSize(1);
        verify(asaas).ensureCustomer(any(AsaasCustomerRequest.class));
    }

    @Test
    void aKnownMinorRequestBlocksTheChargeUntilItsConsentIsAccepted() {
        ReceptionConversation conversation = conversations.findByContactId(CONTACT_ID).orElseThrow();
        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));
        MinorConsentGate gate = mock(MinorConsentGate.class);
        MinorConsentRequestGateway requests = mock(MinorConsentRequestGateway.class);
        MinorConsentRequest request = mock(MinorConsentRequest.class);
        when(request.contractingUnitId()).thenReturn("unit-1");
        when(request.orderRevision()).thenReturn(7L);
        when(requests.findLatestByContractingUnitId("unit-1")).thenReturn(Optional.of(request));
        when(gate.requireAccepted("unit-1", 8L)).thenThrow(MinorConsentException.required());
        service.setMinorConsent(gate, requests);
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        ContractingOrder order = mock(ContractingOrder.class);
        when(order.revision()).thenReturn(8L);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(order));
        service.setContractingOrders(orders);

        assertThatThrownBy(() -> service.requireReady(conversation))
                .isInstanceOf(MinorConsentException.class);
        verify(gate).requireAccepted("unit-1", 8L);
    }

    @Test
    void fiscalDataIsOnlyAcceptedAfterTheCurrentTermsAcceptance() {
        ReceptionConversation started = ReceptionConversation.start("conversation-1", CONTACT_ID, NOW);
        when(conversations.findByContactId(CONTACT_ID)).thenReturn(Optional.of(started));

        assertThatThrownBy(() -> service.submit(CONTACT_ID, input("Ana Souza", "52998224725")))
                .isInstanceOf(FiscalDataTooEarlyException.class);
        assertThat(profiles.store).isEmpty();
        verifyNoInteractions(asaas);
    }

    @Test
    void fiscalDataWaitsUntilEveryCurrentOrderItemIsAccepted() {
        ContractingOrderGateway orders = mock(ContractingOrderGateway.class);
        ContractingOrder order = mock(ContractingOrder.class);
        when(order.empty()).thenReturn(false);
        when(order.allAccepted()).thenReturn(false);
        when(orders.findByConversationId("conversation-1")).thenReturn(Optional.of(order));
        service.setContractingOrders(orders);

        assertThatThrownBy(() -> service.submit(CONTACT_ID, input("Ana Souza", "52998224725")))
                .isInstanceOf(FiscalDataTooEarlyException.class)
                .hasMessageContaining("every current item");
        assertThat(profiles.store).isEmpty();
        verifyNoInteractions(asaas);
    }

    @Test
    void invalidFiscalDataNeverReachesTheProvider() {
        assertThatThrownBy(() -> service.submit(CONTACT_ID, input("Ana Souza", "52998224726")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CPF");
        assertThat(profiles.store).isEmpty();
        verifyNoInteractions(asaas);
    }

    @Test
    void aDifferentFiscalIdentityForTheSameOrderRequiresHumanReview() {
        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));

        assertThatThrownBy(() -> service.submit(CONTACT_ID, input("Outra Pessoa", "11144477735")))
                .isInstanceOf(FiscalDataLockedException.class)
                .hasMessageContaining("human review");
        assertThat(profiles.store).hasSize(1);
    }

    @Test
    void aDifferentIdentityIsLockedEvenAfterTheTermsStatusChanges() {
        when(conversations.findByContactId(CONTACT_ID)).thenReturn(
                Optional.of(acceptedConversationWithTerms(TermsStatus.ACCEPTED)));

        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));

        var otherPerson = input("Outra Pessoa", "11144477735");
        assertThatThrownBy(() -> service.submit(CONTACT_ID, otherPerson))
                .isInstanceOf(FiscalDataLockedException.class);
    }

    @Test
    void passesTheFormPhoneToTheAsaasCustomer() {
        service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888"));

        ArgumentCaptor<AsaasCustomerRequest> captor = ArgumentCaptor.forClass(AsaasCustomerRequest.class);
        verify(asaas).ensureCustomer(captor.capture());
        assertThat(captor.getValue().phone()).isEqualTo("11999998888");
    }

    @Test
    void letsAnExistingAutoBoundProfileAddAPhoneAfterVerifyingTheSameCustomer() {
        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));
        org.mockito.Mockito.clearInvocations(asaas);
        when(asaas.reconcileBoundCustomer(eq("cus_1"), any(AsaasCustomerRequest.class)))
                .thenReturn(new AsaasCustomer("cus_1", "Ana Souza", "52998224725"));

        FiscalDataResult updated = service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888"));

        assertThat(updated.duplicate()).isTrue();
        assertThat(updated.profile().phone()).isEqualTo("11999998888");
        assertThat(updated.profile().asaasCustomerId()).isEqualTo("cus_1");
        ArgumentCaptor<AsaasCustomerRequest> captor = ArgumentCaptor.forClass(AsaasCustomerRequest.class);
        verify(asaas).reconcileBoundCustomer(eq("cus_1"), captor.capture());
        assertThat(captor.getValue().phone()).isEqualTo("11999998888");
        verify(asaas, never()).ensureCustomer(any());
        verify(asaas, never()).reconcileCustomerPhone(any(), any());
    }

    @Test
    void backfillsABoundAsaasCustomerFromTheChannelAddressPhone() {
        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));
        org.mockito.Mockito.clearInvocations(asaas);
        when(asaas.reconcileBoundCustomer(eq("cus_1"), any(AsaasCustomerRequest.class)))
                .thenReturn(new AsaasCustomer("cus_1", "Ana Souza", "52998224725"));
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        when(addresses.findAddress(CONTACT_ID)).thenReturn(Optional.of("+55 (21) 98888-7777"));
        service.setChannelAddresses(addresses);
        ReceptionConversation conversation = acceptedConversationWithTerms(TermsStatus.ACCEPTED);

        assertThat(service.resolveAsaasCustomerId(conversation, NOW)).isEqualTo("cus_1");

        ArgumentCaptor<AsaasCustomerRequest> captor = ArgumentCaptor.forClass(AsaasCustomerRequest.class);
        verify(asaas).reconcileBoundCustomer(eq("cus_1"), captor.capture());
        assertThat(captor.getValue().phone()).isEqualTo("21988887777");
        verify(asaas, never()).ensureCustomer(any());
    }

    @Test
    void fallsBackToTheChannelAddressPhoneForTheAsaasCustomer() {
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        when(addresses.findAddress(CONTACT_ID)).thenReturn(Optional.of("+55 (21) 98888-7777"));
        service.setChannelAddresses(addresses);

        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));

        ArgumentCaptor<AsaasCustomerRequest> captor = ArgumentCaptor.forClass(AsaasCustomerRequest.class);
        verify(asaas).ensureCustomer(captor.capture());
        assertThat(captor.getValue().phone()).isEqualTo("21988887777");
    }

    @Test
    void ignoresAnUnusableChannelAddressWhenNoFormPhoneWasGiven() {
        ChannelAddressGateway addresses = mock(ChannelAddressGateway.class);
        when(addresses.findAddress(CONTACT_ID)).thenReturn(Optional.of("123"));
        service.setChannelAddresses(addresses);

        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));

        ArgumentCaptor<AsaasCustomerRequest> captor = ArgumentCaptor.forClass(AsaasCustomerRequest.class);
        verify(asaas).ensureCustomer(captor.capture());
        assertThat(captor.getValue().phone()).isNull();
    }

    @Test
    void theChargeFlowFailsClosedWhenFiscalDataWasNotCollected() {
        ReceptionConversation conversation = acceptedConversationWithTerms(TermsStatus.ACCEPTED);

        assertThatThrownBy(() -> service.resolveAsaasCustomerId(conversation, NOW))
                .isInstanceOf(FiscalDataRequiredException.class)
                .hasMessageContaining("fiscal data");
        verifyNoInteractions(asaas);
    }

    @Test
    void theChargeFlowReturnsTheCachedCustomerWithoutCallingTheProviderAgain() {
        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));
        ReceptionConversation conversation = acceptedConversationWithTerms(TermsStatus.ACCEPTED);

        assertThat(service.resolveAsaasCustomerId(conversation, NOW)).isEqualTo("cus_1");
        verify(asaas).ensureCustomer(any(AsaasCustomerRequest.class));
    }

    @Test
    void aProviderFailureAfterPersistenceIsRecoveredByTheChargeFlow() {
        when(asaas.ensureCustomer(any()))
                .thenThrow(new PaymentProviderUnavailableException("sandbox unavailable"))
                .thenReturn(new AsaasCustomer("cus_1", "Ana Souza", "52998224725"));

        assertThatThrownBy(() -> service.submit(CONTACT_ID, input("Ana Souza", "52998224725")))
                .isInstanceOf(PaymentProviderUnavailableException.class);
        assertThat(profiles.store).hasSize(1);
        assertThat(profiles.store.values().iterator().next().asaasCustomerId()).isNull();

        ReceptionConversation conversation = acceptedConversationWithTerms(TermsStatus.ACCEPTED);
        assertThat(service.resolveAsaasCustomerId(conversation, NOW)).isEqualTo("cus_1");
        assertThat(profiles.store.values().iterator().next().asaasCustomerId()).isEqualTo("cus_1");
    }

    @Test
    void neverIssuesAnInvoiceOrCreatesACharge() {
        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));

        verify(asaas).ensureCustomer(any(AsaasCustomerRequest.class));
        verify(asaas, never()).createPixCharge(any());
        verify(asaas, never()).createCardCheckout(any());
        verify(asaas, never()).cancelCharge(any());
    }

    private ReceptionConversation acceptedConversationWithTerms(TermsStatus ignored) {
        ReceptionConversation conversation = ReceptionConversation.start(
                "conversation-1", CONTACT_ID, NOW.minusSeconds(20));
        conversation = conversation.bindContractingUnit("unit-1", "sala",
                "environment-message-1", NOW.minusSeconds(19));
        conversation = conversation.selectService("DECOR_INTERIORES", NOW.minusSeconds(18));
        conversation = conversation.presentTerms(NOW.minusSeconds(17));
        conversation = conversation.activateTermsConsent("terms-1", NOW.minusSeconds(16));
        return conversation.acceptTerms(NOW.minusSeconds(15));
    }

    private static FiscalDataInput inputWithPhone(String phone) {
        return new FiscalDataInput(FiscalPersonType.INDIVIDUAL, "Ana Souza", "52998224725",
                "ana@example.com", "01310-000", "Av. Paulista", "150", "Sala 201", "Bela Vista",
                "São Paulo", "SP", "Brasil", phone);
    }

    private static FiscalDataInput input(String name, String taxId) {
        return new FiscalDataInput(FiscalPersonType.INDIVIDUAL, name, taxId, "ana@example.com",
                "01310-000", "Av. Paulista", "150", "Sala 201", "Bela Vista", "São Paulo",
                "SP", "Brasil");
    }

    private static final class InMemoryProfiles implements FiscalProfileGateway {
        private final Map<String, FiscalProfile> store = new LinkedHashMap<>();
        private final java.util.Set<String> pending = new java.util.HashSet<>();
        private final java.util.Set<String> reviewed = new java.util.HashSet<>();
        private Runnable beforePendingCheck = () -> { };

        @Override
        public void flagReview(String id) {
            FiscalProfile current = findById(id);
            if (current != null && current.asaasCustomerId() == null) {
                pending.add(id);
            }
        }

        void forcePending(String id) {
            pending.add(id);
        }

        @Override
        public Optional<FiscalProfile> findPendingReview(String id) {
            return pending.contains(id) ? Optional.ofNullable(findById(id)) : Optional.empty();
        }

        @Override
        public boolean pendingReview(String id) {
            Runnable hook = beforePendingCheck;
            beforePendingCheck = () -> { };
            hook.run();
            return pending.contains(id);
        }

        @Override
        public boolean reviewedByFinance(String id) {
            return reviewed.contains(id);
        }

        @Override
        public Optional<FiscalProfile> findReviewedByFinance(String id) {
            return reviewed.contains(id) ? Optional.ofNullable(findById(id)) : Optional.empty();
        }

        @Override
        public java.util.List<FiscalProfile> pendingReviews() {
            return store.values().stream().filter(profile -> pendingReview(profile.id())).toList();
        }

        @Override
        public boolean reopenReview(String id, String expectedCustomerId, java.time.Instant now) {
            FiscalProfile current = findById(id);
            if (current == null || reviewed.contains(id)
                    || !java.util.Objects.equals(current.asaasCustomerId(), expectedCustomerId)) {
                return false;
            }
            FiscalProfile reopened = new FiscalProfile(current.id(), current.conversationId(),
                    current.contactId(), current.personType(), current.name(), current.taxId(),
                    current.email(), current.phone(), current.address(), null,
                    current.createdAt(), now);
            store.put(reopened.conversationId(), reopened);
            pending.add(id);
            return true;
        }

        @Override
        public boolean bindCustomer(FiscalProfile profile, boolean isReviewed) {
            FiscalProfile current = findById(profile.id());
            if (current == null || current.asaasCustomerId() != null) {
                return false;
            }
            if (isReviewed) {
                if (!pending.remove(profile.id())) {
                    return false;
                }
                reviewed.add(profile.id());
                store.put(profile.conversationId(), profile);
                return true;
            }
            if (pending.contains(profile.id())) {
                return false;
            }
            store.put(profile.conversationId(), profile);
            return true;
        }

        private FiscalProfile findById(String id) {
            return store.values().stream()
                    .filter(profile -> profile.id().equals(id))
                    .findFirst().orElse(null);
        }

        @Override
        public Optional<FiscalProfile> findByConversationId(String conversationId) {
            return Optional.ofNullable(store.get(conversationId));
        }

        @Override
        public FiscalProfile save(FiscalProfile profile) {
            store.put(profile.conversationId(), profile);
            return profile;
        }

        @Override
        public boolean updatePhone(String profileId, String phone, java.time.Instant now) {
            for (java.util.Map.Entry<String, FiscalProfile> entry : store.entrySet()) {
                if (entry.getValue().id().equals(profileId)) {
                    entry.setValue(entry.getValue().withPhone(phone, now));
                    return true;
                }
            }
            return false;
        }
    }

    @Test
    void pendingReviewLocksIdentityAndResumesOnceWithoutACharge() {
        when(asaas.ensureCustomer(any()))
                .thenThrow(new FiscalReviewRequiredException("review"))
                .thenReturn(new AsaasCustomer("cus_1", "Ana Souza", "52998224725"));
        var original = input("Ana Souza", "52998224725");

        assertThatThrownBy(() -> service.submit(CONTACT_ID, original))
                .isInstanceOf(FiscalReviewRequiredException.class);
        var pending = profiles.store.values().iterator().next();
        assertThat(pending.asaasCustomerId()).isNull();
        var otherPerson = input("Outra Pessoa", "11144477735");
        assertThatThrownBy(() -> service.submit(CONTACT_ID, otherPerson))
                .isInstanceOf(FiscalDataLockedException.class);
        assertThatThrownBy(() -> service.submit(CONTACT_ID, original))
                .isInstanceOf(FiscalReviewRequiredException.class);
        verify(asaas).ensureCustomer(any());
        profiles.bindCustomer(pending.withAsaasCustomer("cus_1", NOW), true);
        var resumed = service.submit(CONTACT_ID, original);
        assertThat(resumed.duplicate()).isTrue();
        assertThat(resumed.profile().id()).isEqualTo(pending.id());
        assertThat(resumed.profile().asaasCustomerId()).isEqualTo("cus_1");
        assertThat(profiles.store).hasSize(1);
        verify(asaas, never()).createPixCharge(any());
        verify(asaas, never()).createCardCheckout(any());
    }

    @Test
    void financeReviewedProfileReconcilesOnlyTheChosenCustomerWithoutLookup() {
        when(asaas.ensureCustomer(any()))
                .thenThrow(new FiscalReviewRequiredException("review"));
        var original = input("Ana Souza", "52998224725");

        assertThatThrownBy(() -> service.submit(CONTACT_ID, original))
                .isInstanceOf(FiscalReviewRequiredException.class);
        var pending = profiles.store.values().iterator().next();
        assertThat(profiles.bindCustomer(pending.withAsaasCustomer("cus_chosen", NOW), true)).isTrue();
        assertThat(profiles.reviewedByFinance(pending.id())).isTrue();
        org.mockito.Mockito.clearInvocations(asaas);

        var resumed = service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888"));

        assertThat(resumed.duplicate()).isTrue();
        assertThat(resumed.profile().id()).isEqualTo(pending.id());
        assertThat(resumed.profile().asaasCustomerId()).isEqualTo("cus_chosen");
        assertThat(profiles.store).hasSize(1);
        assertThat(profiles.pendingReview(pending.id())).isFalse();
        verify(asaas).reconcileCustomerPhone("cus_chosen", "11999998888");
        verify(asaas, never()).ensureCustomer(any());
        verify(asaas, never()).reconcileBoundCustomer(any(), any());
        verify(asaas, never()).createPixCharge(any());
        verify(asaas, never()).createCardCheckout(any());
    }

    @Test
    void financeReviewedRetryIsIdempotentAndKeepsTheSameDecisionAndProfile() {
        when(asaas.ensureCustomer(any()))
                .thenThrow(new FiscalReviewRequiredException("review"));
        var original = input("Ana Souza", "52998224725");
        assertThatThrownBy(() -> service.submit(CONTACT_ID, original))
                .isInstanceOf(FiscalReviewRequiredException.class);
        var pending = profiles.store.values().iterator().next();
        assertThat(profiles.bindCustomer(pending.withAsaasCustomer("cus_chosen", NOW), true)).isTrue();
        org.mockito.Mockito.clearInvocations(asaas);
        var first = service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888"));
        org.mockito.Mockito.clearInvocations(asaas);

        var second = service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888"));

        assertThat(second.duplicate()).isTrue();
        assertThat(second.profile()).isEqualTo(first.profile());
        assertThat(second.profile().asaasCustomerId()).isEqualTo("cus_chosen");
        assertThat(profiles.store).hasSize(1);
        assertThat(profiles.store.values().iterator().next().id()).isEqualTo(pending.id());
        verify(asaas).reconcileCustomerPhone("cus_chosen", "11999998888");
        verify(asaas, never()).ensureCustomer(any());
        verify(asaas, never()).reconcileBoundCustomer(any(), any());
        verify(asaas, never()).createPixCharge(any());
        verify(asaas, never()).createCardCheckout(any());
    }

    @Test
    void financeDecisionAlsoDrivesChargeResolutionIdempotentlyWithoutLookup() {
        when(asaas.ensureCustomer(any()))
                .thenThrow(new FiscalReviewRequiredException("review"));
        var original = inputWithPhone("(11) 99999-8888");
        assertThatThrownBy(() -> service.submit(CONTACT_ID, original))
                .isInstanceOf(FiscalReviewRequiredException.class);
        var pending = profiles.store.values().iterator().next();
        assertThat(profiles.bindCustomer(pending.withAsaasCustomer("cus_chosen", NOW), true)).isTrue();
        org.mockito.Mockito.clearInvocations(asaas);
        ReceptionConversation conversation = acceptedConversationWithTerms(TermsStatus.ACCEPTED);

        assertThat(service.resolveAsaasCustomerId(conversation, NOW)).isEqualTo("cus_chosen");
        assertThat(service.resolveAsaasCustomerId(conversation, NOW)).isEqualTo("cus_chosen");

        verify(asaas, org.mockito.Mockito.times(2))
                .reconcileCustomerPhone("cus_chosen", "11999998888");
        verify(asaas, never()).ensureCustomer(any());
        verify(asaas, never()).reconcileBoundCustomer(any(), any());
        assertThat(profiles.store).hasSize(1);
    }

    @Test
    void pendingReviewWithoutPhoneRemainsBlockedWithoutCallingTheProvider() {
        when(asaas.ensureCustomer(any()))
                .thenThrow(new FiscalReviewRequiredException("review"));

        assertThatThrownBy(() -> service.submit(CONTACT_ID, input("Ana Souza", "52998224725")))
                .isInstanceOf(FiscalReviewRequiredException.class);
        var pending = profiles.store.values().iterator().next();
        assertThat(pending.phone()).isNull();
        assertThat(profiles.pendingReview(pending.id())).isTrue();
        org.mockito.Mockito.clearInvocations(asaas);

        assertThatThrownBy(() -> service.submit(CONTACT_ID, input("Ana Souza", "52998224725")))
                .isInstanceOf(FiscalReviewRequiredException.class);

        verifyNoInteractions(asaas);
        assertThat(profiles.store).hasSize(1);
        assertThat(profiles.pendingReview(pending.id())).isTrue();
    }

    @Test
    void pendingReviewWithoutPhoneWinsOverAnyExistingBinding() {
        service.submit(CONTACT_ID, input("Ana Souza", "52998224725"));
        var profile = profiles.store.values().iterator().next();
        profiles.forcePending(profile.id());
        org.mockito.Mockito.clearInvocations(asaas);
        ReceptionConversation conversation = acceptedConversationWithTerms(TermsStatus.ACCEPTED);

        assertThatThrownBy(() -> service.resolveAsaasCustomerId(conversation, NOW))
                .isInstanceOf(FiscalReviewRequiredException.class)
                .hasMessageContaining("awaiting finance");
        assertThatThrownBy(() -> service.submit(CONTACT_ID, input("Ana Souza", "52998224725")))
                .isInstanceOf(FiscalReviewRequiredException.class)
                .hasMessageContaining("awaiting finance");

        verifyNoInteractions(asaas);
    }

    @Test
    void newDuplicateOnAnAutoBoundProfileReopensReviewInsteadOfTouchingTheProvider() {
        service.submit(CONTACT_ID, inputWithPhone("(11) 98888-7777"));
        var bound = profiles.store.values().iterator().next();
        assertThat(profiles.reviewedByFinance(bound.id())).isFalse();
        org.mockito.Mockito.clearInvocations(asaas);
        when(asaas.reconcileBoundCustomer(eq("cus_1"), any()))
                .thenThrow(new FiscalReviewRequiredException("more than one customer"));

        assertThatThrownBy(() -> service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888")))
                .isInstanceOf(FiscalReviewRequiredException.class)
                .hasMessageContaining("more than one");

        var reopened = profiles.findByConversationId("conversation-1").orElseThrow();
        assertThat(reopened.id()).isEqualTo(bound.id());
        assertThat(reopened.asaasCustomerId()).isNull();
        assertThat(profiles.pendingReview(bound.id())).isTrue();
        assertThat(profiles.pendingReviews()).extracting(FiscalProfile::id).containsExactly(bound.id());
        verify(asaas).reconcileBoundCustomer(eq("cus_1"), any());
        verify(asaas, never()).ensureCustomer(any());
        verify(asaas, never()).reconcileCustomerPhone(any(), any());
        verify(asaas, never()).createPixCharge(any());
        verify(asaas, never()).createCardCheckout(any());

        org.mockito.Mockito.clearInvocations(asaas);
        ReceptionConversation conversation = acceptedConversationWithTerms(TermsStatus.ACCEPTED);
        assertThatThrownBy(() -> service.resolveAsaasCustomerId(conversation, NOW))
                .isInstanceOf(FiscalReviewRequiredException.class);
        verifyNoInteractions(asaas);
    }

    @Test
    void inconsistentLookupOnAutoBoundProfileIsNeverTreatedAsAResolvedDuplicate() {
        service.submit(CONTACT_ID, inputWithPhone("(11) 98888-7777"));
        var bound = profiles.store.values().iterator().next();
        org.mockito.Mockito.clearInvocations(asaas);
        when(asaas.reconcileBoundCustomer(eq("cus_1"), any()))
                .thenThrow(new FiscalReviewRequiredException("inconsistent customer lookup"));

        assertThatThrownBy(() -> service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888")))
                .isInstanceOf(FiscalReviewRequiredException.class)
                .hasMessageContaining("inconsistent");

        assertThat(profiles.pendingReview(bound.id())).isTrue();
        assertThat(profiles.findByConversationId("conversation-1").orElseThrow().asaasCustomerId()).isNull();
        verify(asaas, never()).reconcileCustomerPhone(any(), any());
        verify(asaas, never()).ensureCustomer(any());
    }

    @Test
    void autoBoundRetryIsIdempotentAndOnlyReconcilesTheSameCustomer() {
        when(asaas.reconcileBoundCustomer(eq("cus_1"), any()))
                .thenReturn(new AsaasCustomer("cus_1", "Ana Souza", "52998224725"));
        var first = service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888"));
        org.mockito.Mockito.clearInvocations(asaas);

        var second = service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888"));

        assertThat(second.duplicate()).isTrue();
        assertThat(second.profile()).isEqualTo(first.profile());
        assertThat(second.profile().asaasCustomerId()).isEqualTo("cus_1");
        assertThat(profiles.store).hasSize(1);
        verify(asaas).reconcileBoundCustomer(eq("cus_1"), any());
        verify(asaas, never()).ensureCustomer(any());
        verify(asaas, never()).reconcileCustomerPhone(any(), any());
        verify(asaas, never()).createPixCharge(any());
        verify(asaas, never()).createCardCheckout(any());
    }

    @Test
    void rejectsAReviewedBindingChangedAfterTheChargeReadTheProfile() {
        when(asaas.ensureCustomer(any())).thenReturn(new AsaasCustomer("cus_old", "Ana Souza",
                "52998224725"));
        service.submit(CONTACT_ID, inputWithPhone("(11) 99999-8888"));
        var stale = profiles.findByConversationId("conversation-1").orElseThrow();
        assertThat(stale.asaasCustomerId()).isEqualTo("cus_old");
        org.mockito.Mockito.clearInvocations(asaas);
        profiles.beforePendingCheck = () -> {
            assertThat(profiles.reopenReview(stale.id(), "cus_old", NOW.plusSeconds(1))).isTrue();
            assertThat(profiles.bindCustomer(stale.withAsaasCustomer("cus_chosen", NOW.plusSeconds(2)),
                    true)).isTrue();
        };
        ReceptionConversation conversation = acceptedConversationWithTerms(TermsStatus.ACCEPTED);

        assertThatThrownBy(() -> service.resolveAsaasCustomerId(conversation, NOW.plusSeconds(3)))
                .isInstanceOf(FiscalReviewRequiredException.class)
                .hasMessageContaining("changed");
        assertThat(profiles.findByConversationId("conversation-1").orElseThrow().asaasCustomerId())
                .isEqualTo("cus_chosen");
        verify(asaas, never()).reconcileCustomerPhone(any(), any());
        verify(asaas, never()).reconcileBoundCustomer(any(), any());
        verify(asaas, never()).ensureCustomer(any());
        verify(asaas, never()).createPixCharge(any());
        verify(asaas, never()).createCardCheckout(any());
    }
}
