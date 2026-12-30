package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.application.reception.PrivateLinkDelivery;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.domain.notice.port.out.BriefingLocatorVault;
import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.AsaasHostedCheckout;
import br.com.urbana.connect.domain.payment.model.AsaasProviderPayment;
import br.com.urbana.connect.domain.payment.model.BriefingReleaseNotice;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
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
import br.com.urbana.connect.domain.reception.model.PaymentStatus;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.model.ReceptionMessage;
import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import br.com.urbana.connect.domain.reception.model.ResumeStatus;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import br.com.urbana.connect.domain.reception.port.out.ReceptionTranscriptGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.OptimisticLockingFailureException;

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
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
    void aReleasedPixDeliversTheBriefingLinkIntoTheLocalSimulatorConversation() {
        PaymentCharge charge = localCharge();
        ReceptionConversation conversation = ReceptionConversation.start(charge.conversationId(),
                charge.contactId(), NOW);
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        when(conversations.findByContactId(charge.contactId())).thenReturn(Optional.of(conversation));
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("pay-1")).thenReturn(Optional.of(charge));
        when(charges.markReleased(charge.id(), "RECEIVED", NOW)).thenReturn(true);
        BriefingLinkDeliveryService links = mock(BriefingLinkDeliveryService.class);
        when(links.reissueCurrentLink(charge.contactId(), NOW))
                .thenReturn(Optional.of("http://localhost:3000/briefing/test-token"));
        PrivateLinkDelivery simulator = mock(PrivateLinkDelivery.class);
        AsaasWebhookService webhook = new AsaasWebhookService(firstDelivery(), charges,
                conversations, new CommercialPolicyService(), mock(BriefingReleaseNoticeGateway.class),
                Clock.fixed(NOW, ZoneOffset.UTC), null, null);
        webhook.setSimulatorDelivery(simulator, links);

        assertThat(webhook.process(pixPayment(charge.externalReference(), "400.00"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);

        verify(simulator).showBriefingInSimulator(conversation,
                "http://localhost:3000/briefing/test-token");
    }

    @Test
    void aSimulatorDeliveryFailureDoesNotRollBackTheProviderRelease() {
        PaymentCharge charge = localCharge();
        ReceptionConversation conversation = ReceptionConversation.start(charge.conversationId(),
                charge.contactId(), NOW);
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        when(conversations.findByContactId(charge.contactId())).thenReturn(Optional.of(conversation));
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("pay-1")).thenReturn(Optional.of(charge));
        when(charges.markReleased(charge.id(), "RECEIVED", NOW)).thenReturn(true);
        BriefingLinkDeliveryService links = mock(BriefingLinkDeliveryService.class);
        when(links.reissueCurrentLink(charge.contactId(), NOW))
                .thenThrow(new IllegalStateException("locator unavailable"));
        PrivateLinkDelivery simulator = mock(PrivateLinkDelivery.class);
        AsaasWebhookService webhook = new AsaasWebhookService(firstDelivery(), charges,
                conversations, new CommercialPolicyService(), mock(BriefingReleaseNoticeGateway.class),
                Clock.fixed(NOW, ZoneOffset.UTC), null, null);
        webhook.setSimulatorDelivery(simulator, links);

        assertThat(webhook.process(pixPayment(charge.externalReference(), "400.00"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        verify(simulator, never()).showBriefingInSimulator(any(), anyString());
    }

    @Test
    void aJointPixDeliversEachReleasedBriefingOnceEvenWhenTheWebhookIsRepeated() {
        String contact = "poc:manual-local";
        JointCharge charge = jointPixCharge(contact);
        JointCharge released = charge.release(NOW);
        var jointCharges = mock(JointChargeGateway.class);
        var charges = mock(PaymentChargeGateway.class);
        var conversations = mock(ReceptionConversationGateway.class);
        when(conversations.findByContactId(contact)).thenReturn(
                Optional.of(ReceptionConversation.start(charge.conversationId(), contact, NOW)));
        when(jointCharges.findByProviderChargeId("pay-1")).thenReturn(Optional.of(charge), Optional.of(released));
        when(jointCharges.findById(charge.id())).thenReturn(Optional.of(released));
        when(jointCharges.markReleased(charge.id(), "RECEIVED", NOW)).thenReturn(true);

        var properties = new PaymentProperties();
        properties.setBriefingBaseUrl("http://localhost:3000");
        var links = new BriefingLinkDeliveryService(conversations, charges, jointCharges, properties);
        links.setBriefingRetentionGateway(mock(BriefingRetentionGateway.class));
        var locators = mock(BriefingLocatorVault.class);
        links.setBriefingLocatorVault(locators);
        when(locators.resolve(charge.id(), "unit-1")).thenReturn(Optional.of("http://localhost:3000/briefing/one"));
        when(locators.resolve(charge.id(), "unit-2")).thenReturn(Optional.of("http://localhost:3000/briefing/two"));
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var simulator = new PrivateLinkDelivery(mock(ChannelAddressGateway.class),
                mock(ReceptionTranscriptGateway.class), mock(WhatsAppMessageGateway.class), clock);
        var events = mock(PaymentEventGateway.class);
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false);
        var webhook = new AsaasWebhookService(events, charges, conversations, new CommercialPolicyService(),
                mock(BriefingReleaseNoticeGateway.class), clock, jointCharges, null);
        webhook.setSimulatorDelivery(simulator, links);

        var event = pixPayment(charge.externalReference(), "400.00");
        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.RELEASED);
        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.ALREADY_RELEASED);
        assertThat(simulator.simulatorMessages(contact)).extracting(ReceptionMessage::text)
                .containsExactlyInAnyOrder("Ficha do ambiente (briefing — Sala): http://localhost:3000/briefing/one",
                        "Ficha do ambiente (briefing — Sala): http://localhost:3000/briefing/two");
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
    void duplicateUnitCheckoutRepairsProjectionAndBriefingNoticeAfterReleaseCommitted() {
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false);
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge charge = cardCharge();
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(charge),
                Optional.of(charge.release("CONFIRMED", NOW)));
        when(charges.markReleased(charge.id(), "CONFIRMED", NOW))
                .thenThrow(new IllegalStateException("release acknowledgement lost"));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(cardPayment("CONFIRMED")));
        ReceptionConversation accepted = ReceptionConversation.start(charge.conversationId(), charge.contactId(), NOW)
                .bindContractingUnit(charge.contractingUnitId(), "sala", "message-environment", NOW)
                .selectService(charge.serviceType(), NOW)
                .presentTerms(NOW).activateTermsConsent(charge.termsPresentationId(), NOW).acceptTerms(NOW);
        assertThat(accepted.paymentStatus()).isEqualTo(PaymentStatus.NOT_STARTED);
        ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
        when(conversations.findByContactId(charge.contactId())).thenReturn(Optional.of(accepted));
        BriefingReleaseNoticeGateway notices = mock(BriefingReleaseNoticeGateway.class);
        var webhook = new AsaasWebhookService(events, charges, conversations, new CommercialPolicyService(),
                notices, Clock.fixed(NOW, ZoneOffset.UTC), null, asaas);
        var event = checkoutEvent("CHECKOUT_PAID");

        assertThatThrownBy(() -> webhook.process(event, "payload-hash"))
                .hasMessage("release acknowledgement lost");
        assertThat(webhook.process(event, "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.ALREADY_RELEASED);

        verify(conversations).saveExpected(accepted.confirmProviderPayment(NOW), accepted.version());
        verify(notices).recordIfAbsent(BriefingReleaseNotice.queued(charge, NOW));
        verify(charges).markReleased(charge.id(), "CONFIRMED", NOW);
    }

    @Test
    void aPaidCheckoutRetriedAfterSupersessionRecordsTheCapturedPaymentOnlyOnce() {
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false, false);
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge original = cardCharge();
        PaymentCharge superseded = original.supersede("charge-2", NOW);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(original),
                Optional.of(superseded), Optional.of(superseded.markPaidOnSuperseded("CONFIRMED", NOW)));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(), List.of(cardPayment("CONFIRMED")));
        var webhook = service(charges, events, null, asaas);
        var event = checkoutEvent("CHECKOUT_PAID");

        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.SUPERSEDED_REVIEW);
        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.SUPERSEDED_REVIEW);
        verify(charges).save(argThat(charge -> charge.status() == PaymentChargeStatus.PAID_ON_SUPERSEDED
                && "CONFIRMED".equals(charge.providerStatus()) && !charge.current()));
        verify(charges, never()).markReleased(anyString(), anyString(), any());
        verify(asaas, times(2)).findCheckoutPayments("checkout-1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "AWAITING_RISK_ANALYSIS", "AUTHORIZED"})
    void retriesTransientUnitCheckoutStatusThenReleasesOnlyAfterCapture(String status) {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge charge = cardCharge();
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(charge));
        when(charges.markReleased(charge.id(), "CONFIRMED", NOW)).thenReturn(true);
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(cardPayment(status)),
                List.of(cardPayment("CONFIRMED")));
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false);
        var webhook = service(charges, events, null, asaas);
        var event = checkoutEvent("CHECKOUT_PAID");

        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        verify(charges, never()).markReleased(anyString(), anyString(), any());
        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.RELEASED);
    }

    @Test
    void aUnitCheckoutOnASupersededChargeDoesNotPromiseACapturedPaymentBeforeVerification() {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1"))
                .thenReturn(Optional.of(cardCharge().supersede("charge-2", NOW)));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(cardPayment("AUTHORIZED")));

        assertThat(service(charges, firstDelivery(), null, asaas)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        verify(charges, never()).save(any());
        verify(charges, never()).markReleased(anyString(), anyString(), any());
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void releasesCapturedCardPaymentWithoutExternalReferenceWhenTheSessionMatches(boolean joint) {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        PaymentCharge unitCharge = cardCharge();
        JointCharge jointCharge = jointCardCharge();
        if (joint) {
            when(jointCharges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(jointCharge));
            when(jointCharges.markReleased(jointCharge.id(), "CONFIRMED", NOW)).thenReturn(true);
        } else {
            when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(unitCharge));
            when(charges.markReleased(unitCharge.id(), "CONFIRMED", NOW)).thenReturn(true);
        }
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(
                new AsaasProviderPayment("pay-1", "checkout-1", "CONFIRMED", "CREDIT_CARD",
                        new BigDecimal("400.00"), null, false)));

        assertThat(service(charges, firstDelivery(), jointCharges, asaas)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keepsCardPaymentsWithoutMatchingIdentityUnderReview(boolean sessionMatches) {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(cardCharge()));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(
                new AsaasProviderPayment("pay-1", sessionMatches ? "checkout-1" : null,
                        "CONFIRMED", "CREDIT_CARD", new BigDecimal("400.00"),
                        sessionMatches ? "different-reference" : null, false)));

        assertThat(service(charges, firstDelivery(), null, asaas)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        verify(charges, never()).markReleased(anyString(), anyString(), any());
    }

    @Test
    void releasesCardPaymentConfirmedBeforeCheckoutPaidWhenReferenceIsOmitted() {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge charge = cardCharge();
        when(charges.findByProviderChargeId("pay-1")).thenReturn(Optional.empty());
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(charge));
        when(charges.markReleased(charge.id(), "CONFIRMED", NOW)).thenReturn(true);
        AsaasWebhookEvent event = new AsaasWebhookEvent("evt-confirmed", "PAYMENT_CONFIRMED",
                new AsaasWebhookEvent.Payment("pay-1", "cus_test", new BigDecimal("400.00"),
                        "CREDIT_CARD", "CONFIRMED", null, false, "checkout-1"));

        assertThat(service(charges, firstDelivery(), null, null).process(event, "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        verify(charges).markReleased(charge.id(), "CONFIRMED", NOW);
        verify(charges, never()).save(any());
    }

    @Test
    void keepsCardPaymentConfirmedWithoutReferenceUnderReviewWhenAmountDiffers() {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge charge = cardCharge();
        when(charges.findByProviderChargeId("pay-1")).thenReturn(Optional.empty());
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(charge));
        when(charges.save(any(PaymentCharge.class))).thenAnswer(invocation -> invocation.getArgument(0));
        AsaasWebhookEvent event = new AsaasWebhookEvent("evt-confirmed", "PAYMENT_CONFIRMED",
                new AsaasWebhookEvent.Payment("pay-1", "cus_test", new BigDecimal("399.00"),
                        "CREDIT_CARD", "CONFIRMED", null, false, "checkout-1"));

        assertThat(service(charges, firstDelivery(), null, null).process(event, "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        verify(charges).save(argThat(reviewed -> "AMOUNT_MISMATCH".equals(reviewed.reviewReason())));
        verify(charges, never()).markReleased(anyString(), anyString(), any());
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void recordsAUnitCaptureUnderReviewWithoutClearingTheBarrier(boolean card) {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge charge = card ? cardCharge() : pixCharge("pay-1");
        PaymentCharge blocked = charge.markReview("ACTIVATION_COMPENSATION", charge.providerStatus(), NOW);
        when(charges.findByProviderChargeId(charge.providerChargeId())).thenReturn(Optional.of(blocked));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        if (card) {
            when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(cardPayment("CONFIRMED")));
        }
        AsaasWebhookEvent event = card ? checkoutEvent("CHECKOUT_PAID")
                : pixPayment(charge.externalReference(), "400.00");

        assertThat(service(charges, firstDelivery(), null, asaas).process(event, "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);

        String providerStatus = card ? "CONFIRMED" : "RECEIVED";
        verify(charges).save(blocked.markReview(blocked.reviewReason(), providerStatus, NOW));
        verify(charges, never()).markReleased(anyString(), anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void recordsTheValidatedUnitCaptureWhenReviewOrSupersessionWinsTheReleaseCas(boolean underReview) {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge charge = pixCharge("pay-1");
        PaymentCharge blocked = underReview
                ? charge.markReview("ACTIVATION_COMPENSATION", charge.providerStatus(), NOW)
                : charge.supersede("replacement", NOW);
        when(charges.findByProviderChargeId("pay-1")).thenReturn(Optional.of(charge));
        when(charges.findById(charge.id())).thenReturn(Optional.of(blocked));
        when(charges.markReleased(charge.id(), "RECEIVED", NOW)).thenReturn(false);

        assertThat(service(charges, firstDelivery(), null, null)
                .process(pixPayment(charge.externalReference(), "400.00"), "payload-hash"))
                .isEqualTo(underReview ? AsaasWebhookService.Result.REVIEW_REQUIRED
                        : AsaasWebhookService.Result.SUPERSEDED_REVIEW);
        verify(charges).save(underReview ? blocked.markReview(blocked.reviewReason(), "RECEIVED", NOW)
                : blocked.markPaidOnSuperseded("RECEIVED", NOW));
    }

    @Test
    void retriesWhenTheChargeCannotBeReloadedAfterTheReleaseCasAndAcceptsConcurrentRelease() {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        PaymentCharge charge = pixCharge("pay-1");
        when(charges.findByProviderChargeId("pay-1")).thenReturn(Optional.of(charge));
        when(charges.findById(charge.id())).thenReturn(Optional.empty(),
                Optional.of(charge.release("RECEIVED", NOW)));
        when(charges.markReleased(charge.id(), "RECEIVED", NOW)).thenReturn(false);
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false);
        var webhook = service(charges, events, null, null);
        var event = pixPayment(charge.externalReference(), "400.00");

        assertThat(webhook.process(event, "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        assertThat(webhook.process(event, "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.ALREADY_RELEASED);
        verify(charges, times(2)).markReleased(charge.id(), "RECEIVED", NOW);
        verify(charges, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "AWAITING_RISK_ANALYSIS", "AUTHORIZED"})
    void releasesAJointCardCheckoutOnlyAfterVerifyingTheCapturedTotal(String status) {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        JointCharge charge = jointCardCharge();
        when(jointCharges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(charge));
        when(jointCharges.markReleased(charge.id(), "CONFIRMED", NOW)).thenReturn(true);
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(),
                List.of(new AsaasProviderPayment("pay-1", "checkout-1", status, "CREDIT_CARD",
                        new BigDecimal("400.00"), "joint-1", false)),
                List.of(jointCardPayment("400.00")));
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false, false);
        var webhook = service(mock(PaymentChargeGateway.class), events, jointCharges, asaas);

        assertThat(webhook.process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        assertThat(webhook.process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        verify(jointCharges, never()).markReleased(anyString(), anyString(), any());
        assertThat(webhook.process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RELEASED);
        verify(jointCharges).markReleased(charge.id(), "CONFIRMED", NOW);
    }

    @Test
    void aTransientJointCheckoutRetriesAndRecordsCaptureWithoutClearingReview() {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        JointCharge blocked = jointCardCharge().blockForReview("CANCELLATION_FAILED", NOW);
        when(jointCharges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(blocked));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        var captured = jointCardPayment("400.00");
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(
                new AsaasProviderPayment("pay-1", "checkout-1", "PENDING", "CREDIT_CARD",
                        new BigDecimal("400.00"), "joint-1", false)), List.of(captured));
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false);
        var webhook = service(mock(PaymentChargeGateway.class), events, jointCharges, asaas);

        assertThat(webhook.process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        verify(jointCharges, never()).save(any());
        assertThat(webhook.process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        verify(jointCharges).save(blocked.recordPaymentUnderReview(captured.value(), "CONFIRMED", NOW));
        verify(jointCharges, never()).markReleased(anyString(), anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void recordsAValidatedJointCaptureUnderReviewWithoutClearingTheBarrier(boolean card) {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        JointCharge charge = card ? jointCardCharge() : jointPixCharge();
        JointCharge blocked = charge.blockForReview("ACTIVATION_COMPENSATION", NOW.minusSeconds(1));
        when(jointCharges.findByProviderChargeId(charge.providerChargeId())).thenReturn(Optional.of(blocked));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        if (card) {
            when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(jointCardPayment("400.00")));
        }
        AsaasWebhookEvent event = card ? checkoutEvent("CHECKOUT_PAID")
                : pixPayment(charge.externalReference(), "400.00");
        var webhook = service(mock(PaymentChargeGateway.class), firstDelivery(), jointCharges, asaas);

        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);

        ArgumentCaptor<JointCharge> saved = ArgumentCaptor.forClass(JointCharge.class);
        verify(jointCharges).save(saved.capture());
        assertThat(saved.getValue().status()).isEqualTo(JointChargeStatus.REVIEW_REQUIRED);
        assertThat(saved.getValue().current()).isTrue();
        assertThat(saved.getValue().reviewReason()).isEqualTo(blocked.reviewReason());
        assertThat(saved.getValue().items()).isEqualTo(blocked.items());
        assertThat(saved.getValue().paidAmount()).isEqualByComparingTo("400.00");
        assertThat(saved.getValue().paidAt()).isEqualTo(NOW);
        assertThat(saved.getValue().providerStatus()).isEqualTo(card ? "CONFIRMED" : "RECEIVED");
        assertThat(saved.getValue().version()).isEqualTo(blocked.version() + 1);
        verify(jointCharges, never()).markReleased(anyString(), anyString(), any());
    }

    @Test
    void anInvalidPixCaptureCannotChangeTheReviewBarrierOrCreatePaidEvidence() {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        JointCharge blocked = jointPixCharge().blockForReview("CANCELLATION_FAILED", NOW);
        when(jointCharges.findByProviderChargeId("pay-1")).thenReturn(Optional.of(blocked));
        var webhook = service(mock(PaymentChargeGateway.class), firstDelivery(), jointCharges, null);

        assertThat(webhook.process(pixPayment("another-charge", "400.00"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        assertThat(webhook.process(pixPayment(blocked.externalReference(), "399.00"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        verify(jointCharges, never()).save(any());
        verify(jointCharges, never()).markReleased(anyString(), anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSupersededJointChargeRecordsTheActualDifferentCapturedAmount(boolean card) {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        JointCharge charge = card ? jointCardCharge() : jointPixCharge();
        JointCharge superseded = charge.supersede("replacement", NOW);
        when(jointCharges.findByProviderChargeId(charge.providerChargeId())).thenReturn(Optional.of(superseded));
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        if (card) {
            when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(jointCardPayment("399.00")));
        }
        var webhook = service(mock(PaymentChargeGateway.class), firstDelivery(), jointCharges, asaas);
        var event = card ? checkoutEvent("CHECKOUT_PAID") : pixPayment(charge.externalReference(), "399.00");

        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.SUPERSEDED_REVIEW);

        verify(jointCharges).save(superseded.markPaidOnSuperseded(
                new BigDecimal("399.00"), card ? "CONFIRMED" : "RECEIVED", NOW));
        verify(jointCharges, never()).markReleased(anyString(), anyString(), any());
    }

    @Test
    void recordsTheVerifiedJointCardCaptureWhenSupersessionWinsTheReleaseCas() {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        JointCharge charge = jointCardCharge();
        JointCharge superseded = charge.supersede("replacement", NOW);
        when(jointCharges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(charge));
        when(jointCharges.findById(charge.id())).thenReturn(Optional.of(superseded));
        when(jointCharges.markReleased(charge.id(), "CONFIRMED", NOW)).thenReturn(false);
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        AsaasProviderPayment captured = jointCardPayment("400.00");
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(List.of(captured));

        assertThat(service(mock(PaymentChargeGateway.class), firstDelivery(), jointCharges, asaas)
                .process(checkoutEvent("CHECKOUT_PAID"), "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.SUPERSEDED_REVIEW);
        verify(jointCharges).save(superseded.markPaidOnSuperseded(captured.value(), "CONFIRMED", NOW));
    }

    @Test
    void retriesCaptureEvidenceAfterAConcurrentReviewUpdateDespiteTheRecordedEvent() {
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        JointCharge charge = jointPixCharge();
        JointCharge blocked = charge.blockForReview("CANCELLATION_FAILED", NOW);
        when(jointCharges.findByProviderChargeId("pay-1")).thenReturn(Optional.of(charge), Optional.of(blocked));
        when(jointCharges.findById(charge.id())).thenReturn(Optional.of(blocked));
        when(jointCharges.markReleased(charge.id(), "RECEIVED", NOW)).thenReturn(false);
        JointCharge withEvidence = blocked.recordPaymentUnderReview(new BigDecimal("400.00"), "RECEIVED", NOW);
        when(jointCharges.save(withEvidence))
                .thenThrow(new OptimisticLockingFailureException("concurrent update"))
                .thenReturn(withEvidence);
        PaymentEventGateway events = firstDelivery();
        when(events.recordIfAbsent(any(PaymentEventRecord.class))).thenReturn(true, false);
        var webhook = service(mock(PaymentChargeGateway.class), events, jointCharges, null);
        var event = pixPayment(charge.externalReference(), "400.00");

        assertThat(webhook.process(event, "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.RETRY_VERIFICATION);
        assertThat(webhook.process(event, "payload-hash"))
                .isEqualTo(AsaasWebhookService.Result.REVIEW_REQUIRED);
        verify(jointCharges).markReleased(charge.id(), "RECEIVED", NOW);
        verify(jointCharges, times(2)).save(withEvidence);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aDefinitiveCheckoutPaymentDoesNotRequestARetry(boolean deleted) {
        PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
        JointChargeGateway jointCharges = mock(JointChargeGateway.class);
        AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
        String status = deleted ? "PENDING" : "OVERDUE";
        when(charges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(cardCharge()), Optional.empty());
        when(jointCharges.findByProviderChargeId("checkout-1")).thenReturn(Optional.of(jointCardCharge()));
        when(asaas.findCheckoutPayments("checkout-1")).thenReturn(
                List.of(new AsaasProviderPayment("pay-1", "checkout-1", status, "CREDIT_CARD",
                        new BigDecimal("400.00"), "charge-card", deleted)),
                List.of(new AsaasProviderPayment("pay-1", "checkout-1", status, "CREDIT_CARD",
                        new BigDecimal("400.00"), "joint-1", deleted)));
        var webhook = service(charges, firstDelivery(), jointCharges, asaas);
        var event = checkoutEvent("CHECKOUT_PAID");

        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.NOT_APPROVED);
        assertThat(webhook.process(event, "payload-hash")).isEqualTo(AsaasWebhookService.Result.NOT_APPROVED);
        verify(charges, never()).markReleased(anyString(), anyString(), any());
        verify(jointCharges, never()).markReleased(anyString(), anyString(), any());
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

    private static JointCharge jointPixCharge() {
        return jointPixCharge("contact-1");
    }

    private static JointCharge jointPixCharge(String contactId) {
        return JointCharge.pendingCreation("joint-1", contactId, "conversation-1",
                        List.of(jointItem("unit-1"), jointItem("unit-2")),
                        Map.of("unit-1", "hash-1", "unit-2", "hash-2"), "idem", PaymentMethod.PIX, NOW)
                .activate(new AsaasPixCharge("pay-1", "PENDING", "https://example.test/pay-1",
                        "PIX", null, null), NOW)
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

    private static AsaasProviderPayment cardPayment(String status) {
        return new AsaasProviderPayment("pay-1", "checkout-1", status, "CREDIT_CARD",
                new BigDecimal("400.00"), "charge-card", false);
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

    private static AsaasWebhookEvent pixPayment(String reference, String amount) {
        return new AsaasWebhookEvent("evt-1", "PAYMENT_RECEIVED", new AsaasWebhookEvent.Payment(
                "pay-1", "cus_test", new BigDecimal(amount), "PIX", "RECEIVED", reference, false));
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

    private static PaymentCharge localCharge() {
        return PaymentCharge.pendingCreation("charge-local", "conversation-local",
                        "poc:manual-local", "unit-local", "DECOR_INTERIORES", "terms-local",
                        "http://localhost:3000/termos/decor-interiores-2026-12-01.pdf",
                        new BigDecimal("400.00"), "hash", "asaas-pix:charge-local", NOW)
                .activate(new AsaasPixCharge("pay-1", "PENDING",
                        "https://sandbox.asaas.com/i/pay-1", "PIX", null, null), NOW);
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
