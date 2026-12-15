package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.AsaasPixCharge;
import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeCancellationRequiresReviewException;
import br.com.urbana.connect.domain.payment.model.JointChargeItemDraft;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ReceptionConversation;
import br.com.urbana.connect.domain.reception.port.out.ReceptionConversationGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderPaymentRouterTest {
    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");
    private static final String CONVERSATION = "conversation-1";
    private static final String CONTACT = "contact-1";
    private static final String UNIT_SALA = "unit-sala";
    private static final String UNIT_QUARTO = "unit-quarto";
    private static final BigDecimal SALA_AMOUNT = new BigDecimal("400.00");
    private static final BigDecimal QUARTO_AMOUNT = new BigDecimal("250.00");
    private static final String TERMS_EVIDENCE = "Aceito os termos";
    private static final String SALA_TERMS = "https://fixtures.urbana.local/terms/decor-interiores";
    private static final String QUARTO_TERMS = "https://fixtures.urbana.local/terms/decor-pintura";

    private final PixCheckoutService pixCheckout = mock(PixCheckoutService.class);
    private final JointChargeService jointChargesService = mock(JointChargeService.class);
    private final PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
    private final JointChargeGateway jointCharges = mock(JointChargeGateway.class);
    private final AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
    private final ReceptionConversationGateway conversations = mock(ReceptionConversationGateway.class);
    private final OrderPaymentRouter router = new OrderPaymentRouter(pixCheckout, jointChargesService,
            charges, jointCharges, asaas, conversations, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void persistConversationProjections() {
        when(conversations.saveExpected(any(ReceptionConversation.class), anyLong()))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void enabledReflectsEitherCheckout() {
        when(pixCheckout.enabled()).thenReturn(false);
        when(jointChargesService.enabled()).thenReturn(false);
        assertThat(router.enabled()).isFalse();

        when(jointChargesService.enabled()).thenReturn(true);
        assertThat(router.enabled()).isTrue();

        when(pixCheckout.enabled()).thenReturn(true);
        when(jointChargesService.enabled()).thenReturn(false);
        assertThat(router.enabled()).isTrue();
    }

    @Test
    void releasedUnitClosesOnlyItsOwnOrderEvenBeforeConversationProjection() {
        var conversation = conversation();
        var empty = ContractingOrder.open("order-2", CONVERSATION, CONTACT, NOW);
        var next = empty.addItem("item-quarto", "DECOR_PINTURA", "Decor Pintura", "quarto",
                "message-quarto", UNIT_QUARTO, QUARTO_AMOUNT, NOW);
        when(charges.findByConversationId(CONVERSATION))
                .thenReturn(List.of(awaitingUnitCharge().release("CONFIRMED", NOW)));

        assertThat(router.isOrderClosed(conversation, singleItemOrder(true))).isTrue();
        assertThat(router.isOrderClosed(conversation, empty)).isFalse();
        assertThat(router.isOrderClosed(conversation, next)).isFalse();
        router.closeForOrderRevision(conversation, next, NOW);
        verifyNoInteractions(asaas);
    }

    @Test
    void releasedJointChargeClosesItsOrderEvenBeforeConversationProjection() {
        when(jointCharges.findByContactId(CONTACT)).thenReturn(List.of(awaitingJointCharge().release(NOW)));

        assertThat(router.isOrderClosed(conversation(), twoItemOrder())).isTrue();
    }

    @Test
    void rejectsAnEmptyOrder() {
        ContractingOrder empty = ContractingOrder.open("order-1", CONVERSATION, CONTACT, NOW);

        assertThatThrownBy(() -> router.createOrResume(conversation(), empty, "PIX", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("an empty order cannot be charged");

        verifyNoInteractions(pixCheckout, jointChargesService, charges, jointCharges, asaas,
                conversations);
    }

    @Test
    void rejectsAnOrderWithoutCurrentAcceptedTerms() {
        ContractingOrder order = singleItemOrder(false);

        assertThatThrownBy(() -> router.createOrResume(conversation(), order, "PIX", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("every order item requires current accepted terms");

        verifyNoInteractions(pixCheckout, jointChargesService);
    }

    @Test
    void rejectsASingleUnitRouteWhoseCurrentChargeIsAlreadyReleased() {
        when(charges.findCurrentByContractingUnitId(UNIT_SALA))
                .thenReturn(Optional.of(awaitingUnitCharge().release("CONFIRMED", NOW)));

        assertThatThrownBy(() -> router.createOrResume(conversation(), singleItemOrder(true), "PIX", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("briefing is already released for this order");

        verifyNoInteractions(pixCheckout);
    }

    @Test
    void rejectsAReleasedJointChargeOnTheSingleUnitRoute() {
        when(jointCharges.findCurrentForOrder(eq(CONTACT), anySet()))
                .thenReturn(Optional.of(awaitingJointCharge().release(NOW)));

        assertThatThrownBy(() -> router.createOrResume(conversation(), singleItemOrder(true), "PIX", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("briefing is already released for this order");

        verify(charges, never()).findCurrentByContractingUnitId(anyString());
        verifyNoInteractions(pixCheckout);
    }

    @Test
    void rejectsAReplacementWhenThePreviousJointChargeRequiresHumanReview() {
        when(jointCharges.findCurrentForOrder(eq(CONTACT), anySet()))
                .thenReturn(Optional.of(pendingJointCharge()));

        assertThatThrownBy(() -> router.createOrResume(conversation(), singleItemOrder(true), "PIX", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the previous joint charge requires human review before a new charge");

        verifyNoInteractions(pixCheckout);
    }

    @Test
    void rejectsAReplacementWhenTheProviderCannotDeactivateTheJointCharge() {
        when(jointCharges.findCurrentForOrder(eq(CONTACT), anySet()))
                .thenReturn(Optional.of(awaitingJointCharge()));
        when(asaas.supportsCancellation()).thenReturn(false);

        assertThatThrownBy(() -> router.createOrResume(conversation(), singleItemOrder(true), "PIX", NOW))
                .isInstanceOf(PaymentProviderUnavailableException.class)
                .hasMessage("the payment provider cannot deactivate the superseded joint charge");

        verifyNoInteractions(pixCheckout);
    }

    @Test
    void switchesTheSingleUnitPaymentMethodAndSupersedesThePreviousCharge() {
        when(charges.findCurrentByContractingUnitId(UNIT_SALA))
                .thenReturn(Optional.of(awaitingUnitCharge()));
        when(asaas.supportsCancellation()).thenReturn(true);
        when(charges.save(any(PaymentCharge.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(charges.findByConversationId(CONVERSATION)).thenReturn(List.of());
        when(pixCheckout.createOrResume(any(ReceptionConversation.class), eq("CREDIT_CARD"), eq(NOW)))
                .thenReturn(cardResult());

        OrderPaymentResult result = router.createOrResume(conversation(), singleItemOrder(true),
                "CREDIT_CARD", NOW);

        assertThat(result.mode()).isEqualTo("SINGLE_UNIT");
        assertThat(result.billingType()).isEqualTo("CREDIT_CARD");
        assertThat(result.chargeId()).isEqualTo("charge-result-1");
        verify(asaas).cancelCharge("pay-1");

        ArgumentCaptor<PaymentCharge> saved = ArgumentCaptor.forClass(PaymentCharge.class);
        verify(charges, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(charge ->
                assertThat(charge.status()).isEqualTo(PaymentChargeStatus.SUPERSEDED));
        assertThat(saved.getValue().supersededByChargeId()).isEqualTo("charge-result-1");
    }

    @Test
    void blocksThePreviousChargeWhenTheMethodSwitchCancellationFails() {
        when(charges.findCurrentByContractingUnitId(UNIT_SALA))
                .thenReturn(Optional.of(awaitingUnitCharge()));
        when(asaas.supportsCancellation()).thenReturn(true);
        doThrow(new IllegalStateException("provider unavailable"))
                .when(asaas).cancelCharge("pay-1");
        when(charges.save(any(PaymentCharge.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        assertThatThrownBy(() -> router.createOrResume(conversation(), singleItemOrder(true),
                "CREDIT_CARD", NOW))
                .isInstanceOf(JointChargeCancellationRequiresReviewException.class)
                .hasMessage("the previous payment method could not be deactivated");

        ArgumentCaptor<PaymentCharge> saved = ArgumentCaptor.forClass(PaymentCharge.class);
        verify(charges).save(saved.capture());
        assertThat(saved.getValue().status()).isEqualTo(PaymentChargeStatus.PAID_REVIEW_REQUIRED);
        assertThat(saved.getValue().reviewReason())
                .isEqualTo("PAYMENT_METHOD_CHANGE_CANCELLATION_FAILED");
        verifyNoInteractions(pixCheckout);
    }

    @Test
    void createsTheSingleUnitChargeForAnAcceptedOneItemOrder() {
        when(pixCheckout.createOrResume(any(ReceptionConversation.class), eq("PIX"), eq(NOW)))
                .thenReturn(pixResult());
        when(charges.findByConversationId(CONVERSATION)).thenReturn(List.of());

        OrderPaymentResult result = router.createOrResume(projectedConversation(),
                singleItemOrder(true), "PIX", NOW);

        assertThat(result.mode()).isEqualTo("SINGLE_UNIT");
        assertThat(result.status()).isEqualTo("AWAITING_PAYMENT");
        assertThat(result.chargeId()).isEqualTo("charge-result-1");
        assertThat(result.providerChargeId()).isEqualTo("pay-result-1");
        assertThat(result.amount()).isEqualByComparingTo(SALA_AMOUNT);
        assertThat(result.billingType()).isEqualTo("PIX");
        assertThat(result.summary()).contains("1. Decor Interiores — sala — R$ 400,00");
        assertThat(result.released()).isFalse();
        assertThat(result.requiresHumanReview()).isFalse();
        assertThat(result.items()).singleElement().satisfies(item -> {
            assertThat(item.number()).isEqualTo(1);
            assertThat(item.serviceType()).isEqualTo("DECOR_INTERIORES");
            assertThat(item.serviceName()).isEqualTo("Decor Interiores");
            assertThat(item.environmentLabel()).isEqualTo("sala");
            assertThat(item.amount()).isEqualByComparingTo(SALA_AMOUNT);
            assertThat(item.released()).isFalse();
        });
        verify(conversations, never()).saveExpected(any(ReceptionConversation.class), anyLong());
    }

    @Test
    void createsTheJointChargeForAnAcceptedTwoItemOrder() {
        when(jointChargesService.createOrResume(any(ReceptionConversation.class),
                eq(List.of("terms-sala", "terms-quarto")), eq("PIX"), eq(NOW)))
                .thenReturn(jointResult());
        when(charges.findByConversationId(CONVERSATION)).thenReturn(List.of());

        OrderPaymentResult result = router.createOrResume(conversation(), twoItemOrder(), "PIX", NOW);

        assertThat(result.mode()).isEqualTo("JOINT");
        assertThat(result.status()).isEqualTo("AWAITING_PAYMENT");
        assertThat(result.chargeId()).isEqualTo("joint-1");
        assertThat(result.providerChargeId()).isEqualTo("pay-joint-1");
        assertThat(result.amount()).isEqualByComparingTo("650.00");
        assertThat(result.billingType()).isEqualTo("PIX");
        assertThat(result.summary()).contains("1. Decor Interiores — sala", "2. Decor Pintura — quarto");
        assertThat(result.released()).isFalse();
        assertThat(result.requiresHumanReview()).isFalse();
        assertThat(result.items()).hasSize(2);
        assertThat(result.items().get(0).number()).isEqualTo(1);
        assertThat(result.items().get(0).serviceType()).isEqualTo("DECOR_INTERIORES");
        assertThat(result.items().get(1).number()).isEqualTo(2);
        assertThat(result.items().get(1).serviceType()).isEqualTo("DECOR_PINTURA");
        verifyNoInteractions(pixCheckout);
    }

    @Test
    void rejectsAReleasedJointChargeOnTheJointRoute() {
        when(jointCharges.findCurrentForOrder(eq(CONTACT), anySet()))
                .thenReturn(Optional.of(awaitingJointCharge().release(NOW)));

        assertThatThrownBy(() -> router.createOrResume(conversation(), twoItemOrder(), "PIX", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("briefing is already released for this joint charge");

        verifyNoInteractions(jointChargesService, pixCheckout);
    }

    private static ReceptionConversation conversation() {
        return ReceptionConversation.start(CONVERSATION, CONTACT, NOW);
    }

    /**
     * Conversation already projected onto the single order item, so
     * {@code projectAcceptedOrderItem} returns the same instance.
     */
    private static ReceptionConversation projectedConversation() {
        return ReceptionConversation.start(CONVERSATION, CONTACT, NOW)
                .bindContractingUnit(UNIT_SALA, "sala", "message-sala", NOW)
                .selectService("DECOR_INTERIORES", NOW)
                .presentTerms(NOW)
                .acceptTerms(NOW)
                .activateTermsConsent("terms-sala", NOW);
    }

    private static ContractingOrder singleItemOrder(boolean accepted) {
        ContractingOrder order = ContractingOrder.open("order-1", CONVERSATION, CONTACT, NOW)
                .addItem("item-sala", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", UNIT_SALA, SALA_AMOUNT, NOW);
        return accepted
                ? order.accept(1, "terms-sala", SALA_TERMS, NOW, NOW)
                : order;
    }

    private static ContractingOrder twoItemOrder() {
        ContractingOrder order = ContractingOrder.open("order-1", CONVERSATION, CONTACT, NOW)
                .addItem("item-sala", "DECOR_INTERIORES", "Decor Interiores", "sala",
                        "message-sala", UNIT_SALA, SALA_AMOUNT, NOW)
                .addItem("item-quarto", "DECOR_PINTURA", "Decor Pintura", "quarto",
                        "message-quarto", UNIT_QUARTO, QUARTO_AMOUNT, NOW);
        return order.acceptAll(List.of(
                new ContractingOrder.Acceptance(1, "terms-sala", SALA_TERMS, NOW),
                new ContractingOrder.Acceptance(2, "terms-quarto", QUARTO_TERMS, NOW)), NOW);
    }

    private static PaymentCharge awaitingUnitCharge() {
        return PaymentCharge.pendingCreation("charge-1", CONVERSATION, CONTACT, UNIT_SALA,
                        "DECOR_INTERIORES", "terms-sala", SALA_TERMS, SALA_AMOUNT,
                        "briefing-token-hash", "idem-charge-1", NOW)
                .activate(new AsaasPixCharge("pay-1", "PENDING", "https://pay.test/1",
                        "pix-payload", "pix-image", NOW.plusSeconds(3600)), NOW);
    }

    private static JointCharge pendingJointCharge() {
        return JointCharge.pendingCreation("joint-1", CONTACT, CONVERSATION, jointDrafts(),
                Map.of(UNIT_SALA, "hash-sala", UNIT_QUARTO, "hash-quarto"),
                "idem-joint-1", NOW);
    }

    private static JointCharge awaitingJointCharge() {
        return pendingJointCharge()
                .activate(new AsaasPixCharge("pay-joint-1", "PENDING",
                        "https://pay.test/joint-1", "joint-payload", null,
                        NOW.plusSeconds(3600)), NOW)
                .makeCurrent(NOW);
    }

    private static List<JointChargeItemDraft> jointDrafts() {
        return List.of(
                new JointChargeItemDraft(UNIT_SALA, CONVERSATION, "DECOR_INTERIORES",
                        "Decor Interiores", "sala", "message-sala", "terms-sala", SALA_TERMS,
                        "v1", "acceptance-message-1", "acceptance-event-1", TERMS_EVIDENCE, NOW,
                        SALA_AMOUNT),
                new JointChargeItemDraft(UNIT_QUARTO, CONVERSATION, "DECOR_PINTURA",
                        "Decor Pintura", "quarto", "message-quarto", "terms-quarto", QUARTO_TERMS,
                        "v1", "acceptance-message-2", "acceptance-event-2", TERMS_EVIDENCE, NOW,
                        QUARTO_AMOUNT));
    }

    private static PixCheckoutResult pixResult() {
        return new PixCheckoutResult("charge-result-1", "pay-result-1", "AWAITING_PAYMENT",
                SALA_AMOUNT, "https://pay.test/pix/1", "pix-payload", NOW.plusSeconds(3600),
                "https://briefing.test/token-1", false, false, "PIX");
    }

    private static PixCheckoutResult cardResult() {
        return new PixCheckoutResult("charge-result-1", "pay-result-1", "AWAITING_PAYMENT",
                SALA_AMOUNT, "https://pay.test/card/1", null, null,
                "https://briefing.test/token-1", false, false, "CREDIT_CARD");
    }

    private static JointChargeResult jointResult() {
        return new JointChargeResult("joint-1", "pay-joint-1", "AWAITING_PAYMENT",
                new BigDecimal("650.00"),
                "1. Decor Interiores — sala — R$ 400,00\n2. Decor Pintura — quarto — R$ 250,00"
                        + "\nTotal: R$ 650,00",
                "https://pay.test/joint-1", "joint-payload", NOW.plusSeconds(3600),
                false, true, false, false, null, null, null, null,
                NOW, NOW, null,
                List.of(
                        new JointChargeResult.Item("item-sala", UNIT_SALA, "DECOR_INTERIORES",
                                "Decor Interiores", "sala", SALA_AMOUNT, "AWAITING_PAYMENT",
                                false, false, null, null, "https://briefing.test/1", null),
                        new JointChargeResult.Item("item-quarto", UNIT_QUARTO, "DECOR_PINTURA",
                                "Decor Pintura", "quarto", QUARTO_AMOUNT, "AWAITING_PAYMENT",
                                false, false, null, null, "https://briefing.test/2", null)));
    }
}
