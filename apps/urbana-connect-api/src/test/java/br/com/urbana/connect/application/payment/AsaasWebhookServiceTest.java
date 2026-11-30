package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.BriefingReleaseNotice;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentEventRecord;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentEventGateway;
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AsaasWebhookServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void retriesAfterAnOwnershipRaceAndPreservesHumanHandoffAndResumeState() {
        ReceptionConversation human = ReceptionConversation.start("conversation-1", "contact-1", NOW)
                .bindContractingUnit("unit-1", "sala", "message-environment", NOW.plusSeconds(1))
                .selectService("DECOR_INTERIORES", NOW.plusSeconds(2))
                .presentTerms(NOW.plusSeconds(3))
                .activateTermsConsent("terms-1", NOW.plusSeconds(4))
                .acceptTerms(NOW.plusSeconds(5))
                .prepareProviderPayment(NOW.plusSeconds(6))
                .requestHumanHandoff("cliente pediu a arquiteta", NOW.plusSeconds(7))
                .beginResume("resume-1", "idem-1", "sha256:abc", 1, NOW.plusSeconds(8));
        ReceptionConversation raced = human.markResumeDeciding(NOW.plusSeconds(9));
        RacingConversationGateway conversationGateway = new RacingConversationGateway(human, raced);

        PaymentCharge charge = PaymentCharge.pendingCreation("charge-1", human.id(), human.contactId(),
                        human.contractingUnitId(), human.selectedService(), "terms-1",
                        "https://fixtures.urbana.local/terms/decor-interiores", new BigDecimal("400.00"),
                        "hash", "asaas-pix:conversation-1:terms-1:400.00", NOW)
                .activate(new AsaasPixCharge("pay_1", "PENDING", "https://sandbox.asaas.com/i/pay_1",
                        "PIX", null, null), NOW);

        PaymentEventGateway events = mock(PaymentEventGateway.class);
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true);
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("pay_1")).thenReturn(Optional.of(charge));
        when(charges.markReleased(anyString(), anyString(), any(Instant.class))).thenReturn(true);
        BriefingReleaseNoticeGateway notices = mock(BriefingReleaseNoticeGateway.class);
        when(notices.recordIfAbsent(any(BriefingReleaseNotice.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AsaasWebhookService service = new AsaasWebhookService(events, charges, conversationGateway,
                new CommercialPolicyService(), notices, Clock.fixed(NOW.plusSeconds(20), ZoneOffset.UTC));

        AsaasWebhookService.Result result = service.process(new AsaasWebhookEvent("evt-1",
                "PAYMENT_RECEIVED", new AsaasWebhookEvent.Payment("pay_1", "cus_test",
                new BigDecimal("400.00"), "PIX", "RECEIVED", charge.id(), false)), "payload-hash");

        assertThat(result).isEqualTo(AsaasWebhookService.Result.RELEASED);
        assertThat(conversationGateway.saveAttempts).isEqualTo(2);
        assertThat(conversationGateway.current.mode()).isEqualTo(ReceptionMode.HUMAN);
        assertThat(conversationGateway.current.paymentStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(conversationGateway.current.handoffReason()).isEqualTo("cliente pediu a arquiteta");
        assertThat(conversationGateway.current.resumeStatus()).isEqualTo(ResumeStatus.DECIDING);
        assertThat(conversationGateway.current.resumeId()).isEqualTo("resume-1");
    }

    @Test
    void rejectsAnIncompleteProviderEvent() {
        AsaasWebhookService service = service(mock(PaymentChargeGateway.class),
                mock(PaymentEventGateway.class), null, null);

        assertThatThrownBy(() -> service.process(new AsaasWebhookEvent(" ",
                "PAYMENT_RECEIVED", null), "payload-hash"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("provider event is incomplete");
    }

    @Test
    void aCheckoutEventForAnUnknownChargeIsIgnored() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.empty());

        AsaasWebhookService.Result result = service(charges, events, null, null)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash");

        assertThat(result).isEqualTo(AsaasWebhookService.Result.UNKNOWN_CHARGE);
    }

    @Test
    void aCheckoutEventForANonCardChargeRequiresReview() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge pix = pixCharge("checkout-1");
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(pix));
        when(charges.save(any(PaymentCharge.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AsaasWebhookService.Result result = service(charges, events, null, null)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash");

        assertThat(result).isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        verify(charges).save(org.mockito.ArgumentMatchers.argThat(
                charge -> "CHECKOUT_EVENT_FOR_NON_CARD_CHARGE".equals(charge.reviewReason())));
    }

    @Test
    void anAlreadyReleasedCardChargeIsIdempotent() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1"))
                .thenReturn(Optional.of(cardCharge().release("CONFIRMED", NOW)));

        AsaasWebhookService.Result result = service(charges, events, null, null)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash");

        assertThat(result).isEqualTo(AsaasWebhookService.Result.ALREADY_RELEASED);
    }

    @Test
    void aPaidCheckoutOnASupersededChargeRequiresReview() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge superseded = cardCharge().supersede("charge-2", NOW);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(superseded));
        when(charges.save(any(PaymentCharge.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(service(charges, events, null, null)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.SUPERSEDED_REVIEW);
    }

    @Test
    void aNonPaidCheckoutOnlyRecordsTheProviderStatus() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(cardCharge()));
        when(charges.save(any(PaymentCharge.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(service(charges, events, null, null)
                .process(checkoutEvent("CHECKOUT_CREATED"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.NOT_APPROVED);
    }

    @Test
    void aPaidCheckoutWithoutAGatewayForVerificationRequiresReview() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(cardCharge()));
        when(charges.save(any(PaymentCharge.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(service(charges, events, null, null)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
    }

    @Test
    void aCheckoutPaidWithoutAnyLinkedPaymentRequestsRedelivery() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(cardCharge()));
        when(charges.save(any(PaymentCharge.class))).thenAnswer(invocation -> invocation.getArgument(0));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of());

        assertThat(service(charges, events, null, asaas)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
    }

    @Test
    void aCheckoutPaymentWithADifferentAmountRequiresReview() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(cardCharge()));
        when(charges.save(any(PaymentCharge.class))).thenAnswer(invocation -> invocation.getArgument(0));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(
                new AsaasProviderPayment("pay-1", "checkout-1", "CONFIRMED", "CREDIT_CARD",
                        new BigDecimal("399.00"), "charge-card", false)));

        AsaasWebhookService.Result result = service(charges, events, null, asaas)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash");

        assertThat(result).isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        verify(charges).save(org.mockito.ArgumentMatchers.argThat(
                charge -> "AMOUNT_MISMATCH".equals(charge.reviewReason())));
    }

    @Test
    void aDeletedCheckoutPaymentIsNotApproved() {
        PaymentEventGateway events = firstDelivery();
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(cardCharge()));
        when(charges.save(any(PaymentCharge.class))).thenAnswer(invocation -> invocation.getArgument(0));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(
                new AsaasProviderPayment("pay-1", "checkout-1", "CONFIRMED", "CREDIT_CARD",
                        new BigDecimal("400.00"), "charge-card", true)));

        assertThat(service(charges, events, null, asaas)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.NOT_APPROVED);
    }

    @Test
    void retriesACapturedPaymentWhenTheFirstDeliveryArrivedBeforeItsChargeWasStored() {
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false);
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge charge = pixCharge("pay-1");
        when(charges.findByProviderChargeId("pay-1"))
                .thenReturn(Optional.empty(), Optional.of(charge));
        when(charges.markReleased(charge.id(), "RECEIVED", NOW)).thenReturn(true);
        AsaasWebhookService webhook = service(charges, events, null, null);
        AsaasWebhookEvent event = new AsaasWebhookEvent("early-payment", "PAYMENT_RECEIVED",
                new AsaasWebhookEvent.Payment("pay-1", "cus_test", new BigDecimal("400.00"),
                        "PIX", "RECEIVED", charge.externalReference(), false));

        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.UNKNOWN_CHARGE);
        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.RELEASED);
        verify(charges).markReleased(charge.id(), "RECEIVED", NOW);
    }

    @Test
    void signalsRetryForAKnownChargeWhoseProviderIdIsNotStoredYet() {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge pending = PaymentCharge.pendingCreation("pending-charge", "conversation-1",
                "contact-1", "unit-1", "DECOR_INTERIORES", "terms-1", "terms",
                new BigDecimal("400.00"), "hash", "idem", NOW);
        when(charges.findById(pending.id())).thenReturn(Optional.of(pending));
        AsaasWebhookService webhook = service(charges, firstDelivery(), null, null);
        AsaasWebhookEvent event = new AsaasWebhookEvent("early-payment", "PAYMENT_RECEIVED",
                new AsaasWebhookEvent.Payment("pay-1", "cus_test", new BigDecimal("400.00"),
                        "PIX", "RECEIVED", pending.id(), false));

        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.RETRY_ASSOCIATION);
        verify(charges, never()).markReleased(anyString(), anyString(), any());
    }

    @Test
    void releasesAJointCardCheckoutOnlyAfterVerifyingTheCapturedTotal() {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        JointCharge charge = jointCardCharge();
        when(jointCharges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(charge));
        when(jointCharges.markReleased(charge.id(), "CONFIRMED", NOW)).thenReturn(true);
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(),
                List.of(jointCardPayment("400.00")));
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false);
        var webhook = service(mock(PaymentChargeGateway.class), events, jointCharges, asaas);

        assertThat(webhook.process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        assertThat(webhook.process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        verify(jointCharges).markReleased(charge.id(), "CONFIRMED", NOW);
    }

    @Test
    void keepsAJointCardCheckoutLockedWhenTheCapturedAmountIsDifferent() {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        when(jointCharges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(jointCardCharge()));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(
                jointCardPayment("399.00")));

        assertThat(service(mock(PaymentChargeGateway.class), firstDelivery(), jointCharges, asaas)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        verify(jointCharges, never()).markReleased(anyString(), anyString(), any());
    }

    private static JointCharge jointCardCharge() {
        List<JointChargeItemDraft> items = List.of(jointItem("unit-1"), jointItem("unit-2"));
        return JointCharge.pendingCreation("joint-1", "contact-1", "conversation-1", items,
                        Map.of("unit-1", "hash-1", "unit-2", "hash-2"), "idem",
                        PaymentMethod.CREDIT_CARD, NOW)
                .activate(new AsaasHostedCheckout("checkout-1", "ACTIVE",
                        "https://example.test/checkout-1", "joint-1"), NOW)
                .makeCurrent(NOW);
    }

    private static JointChargeItemDraft jointItem(String unitId) {
        return new JointChargeItemDraft(unitId, "conversation-1", "DECOR_INTERIORES", "Decor",
                "Sala", "environment-" + unitId, "terms-" + unitId, "terms", "v1",
                "acceptance-" + unitId, "event-" + unitId, "Aceito", NOW, new BigDecimal("200.00"));
    }

    private static AsaasProviderPayment jointCardPayment(String amount) {
        return new AsaasProviderPayment("pay-1", "checkout-1", "CONFIRMED", "CREDIT_CARD",
                new BigDecimal(amount), "joint-1", false);
    }

    private static AsaasWebhookService service(PaymentChargeGateway charges, PaymentEventGateway events,
                                               JointChargeGateway jointCharges, AsaasPaymentGateway asaas) {
        return new AsaasWebhookService(events, charges, mock(ReceptionConversationGateway.class),
                new CommercialPolicyService(), mock(BriefingReleaseNoticeGateway.class),
                Clock.fixed(NOW, ZoneOffset.UTC), jointCharges, asaas);
    }

    private static PaymentEventGateway firstDelivery() {
        PaymentEventGateway events = mock(PaymentEventGateway.class);
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true);
        return events;
    }

    private static AsaasWebhookEvent checkoutEvent(String event) {
        return new AsaasWebhookEvent("evt-1", event, null, new AsaasWebhookEvent.Checkout(
                "checkout-1", "PAID", "charge-card", List.of("CREDIT_CARD"), List.of(), "cus_test"));
    }

    private static PaymentCharge cardCharge() {
        return PaymentCharge.pendingCreation("charge-card", "conversation-1", "contact-1", "unit-1",
                        "DECOR_INTERIORES", "terms-1", "terms", new BigDecimal("400.00"),
                        br.com.urbana.connect.domain.payment.model.PaymentMethod.CREDIT_CARD.providerBillingType(),
                        "hash", "asaas-card:charge-card", true, NOW)
                .activate(new br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout(
                        "checkout-1", "ACTIVE", "https://sandbox.asaas.com/checkout/checkout-1",
                        "charge-card"), NOW);
    }

    private static PaymentCharge pixCharge(String providerChargeId) {
        return PaymentCharge.pendingCreation("charge-pix", "conversation-1", "contact-1", "unit-1",
                        "DECOR_INTERIORES", "terms-1", "terms", new BigDecimal("400.00"), "hash",
                        "asaas-pix:charge-pix", NOW)
                .activate(new AsaasPixCharge(providerChargeId, "PENDING",
                        "https://sandbox.asaas.com/i/" + providerChargeId, "PIX", null, null), NOW);
    }

    private static final class RacingConversationGateway implements ReceptionConversationGateway {
        private ReceptionConversation current;
        private final ReceptionConversation raced;
        private int saveAttempts;

        private RacingConversationGateway(ReceptionConversation current, ReceptionConversation raced) {
            this.current = current;
            this.raced = raced;
        }

        @Override
        public Optional<ReceptionConversation> findByContactId(String contactId) {
            return Optional.of(current);
        }

        @Override
        public ReceptionConversation save(ReceptionConversation conversation) {
            current = conversation;
            return current;
        }

        @Override
        public ReceptionConversation saveExpected(ReceptionConversation conversation, long expectedVersion) {
            saveAttempts++;
            if (saveAttempts == 1) {
                current = raced;
                throw new IllegalStateException("reception conversation changed concurrently");
            }
            if (conversation.version() != expectedVersion + 1) {
                throw new IllegalArgumentException("conversation version does not follow expected version");
            }
            current = conversation;
            return current;
        }
    }
}
