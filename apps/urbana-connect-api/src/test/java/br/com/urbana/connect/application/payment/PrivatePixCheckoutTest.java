package br.com.urbana.connect.application.payment;

import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.application.reception.OpenOrderService;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.domain.payment.model.AsaasPixDetails;
import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PrivatePixCheckoutTest {
    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final String TOKEN = "token";
    private static final String CODE = "123456";
    private final FiscalFormService forms = mock(FiscalFormService.class);
    private final OpenOrderService orders = mock(OpenOrderService.class);
    private final PaymentChargeGateway charges = mock(PaymentChargeGateway.class);
    private final JointChargeGateway jointCharges = mock(JointChargeGateway.class);
    private final AsaasPaymentGateway asaas = mock(AsaasPaymentGateway.class);
    private final PrivatePixCheckout checkout = new PrivatePixCheckout(forms, () -> orders,
            ExclusiveOperation.unguarded(), charges, jointCharges, asaas, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void legacyLinksKeepSubmittingThroughTheStandaloneFiscalForm() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request(null, null, null));
        FiscalFormService.Receipt receipt = new FiscalFormService.Receipt("RECORDED", "PF", "***");
        when(forms.submit(TOKEN, CODE, input())).thenReturn(receipt);

        assertThat(checkout.submit(TOKEN, CODE, input())).isSameAs(receipt);
        verifyNoInteractions(orders, charges);
    }

    @Test
    void ambiguousLegacyCheckoutLinkIsRefusedBeforeSavingFiscalData() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request(null, 1L, null));

        assertThatThrownBy(() -> checkout.submit(TOKEN, CODE, input()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ambiguous");
        verify(forms, never()).submit(anyString(), anyString(), any());
        verifyNoInteractions(orders, charges);
    }

    @Test
    void aCheckoutFromAnEarlierOrderRevisionIsRefusedBeforeSavingFiscalData() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-1", 1L, null));
        doThrow(new IllegalStateException("order changed")).when(orders)
                .prepareFiscalCheckout("poc:contact", "conversation", "order-1", 1L, NOW);

        assertThatThrownBy(() -> checkout.submit(TOKEN, CODE, input()))
                .isInstanceOf(IllegalStateException.class);
        verify(forms, never()).submit(anyString(), anyString(), any());
    }

    @Test
    void anUnsubmittedCheckoutCannotCreatePix() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-1", 1L, null));

        assertThatThrownBy(() -> checkout.pix(TOKEN, CODE)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(orders, charges);
    }

    @Test
    void aUsedLinkFromAPaidOrderCannotCreatePixForTheNextOrderAtTheSameRevision() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-paid", 1L, NOW));
        when(orders.get("poc:contact")).thenReturn(view("order-next", 1L));

        assertThatThrownBy(() -> checkout.pix(TOKEN, CODE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("order changed");
        verify(orders, never()).preparePayment(anyString(), anyString(), any());
        verifyNoInteractions(charges, jointCharges);
    }

    @Test
    void aPaymentUnderReviewCannotExposePixAgain() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-1", 1L, NOW));
        when(orders.get("poc:contact")).thenReturn(view("order-1", 1L));
        var result = payment("PAYMENT_REVIEW", true);
        when(orders.preparePayment("poc:contact", "PIX", NOW)).thenReturn(outcome(result));

        assertThatThrownBy(() -> checkout.pix(TOKEN, CODE)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(charges, jointCharges);
    }

    @Test
    void aJointChargeCanReuseItsOwnQrImageWhenNoUnitChargeExists() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-1", 1L, NOW));
        when(orders.get("poc:contact")).thenReturn(view("order-1", 1L));
        when(orders.preparePayment("poc:contact", "PIX", NOW)).thenReturn(outcome(payment("AWAITING_PAYMENT", false)));
        when(charges.findById("charge")).thenReturn(Optional.empty());
        br.com.urbana.connect.domain.payment.model.JointCharge joint = mock(
                br.com.urbana.connect.domain.payment.model.JointCharge.class);
        when(joint.pixEncodedImage()).thenReturn("am9pbnQ=");
        when(jointCharges.findById("charge")).thenReturn(Optional.of(joint));

        PrivatePixCheckout.PixDetails details = checkout.pix(TOKEN, CODE);

        assertThat(details.qrCodeBase64()).isEqualTo("am9pbnQ=");
        assertThat(details.copyPaste()).isEqualTo("payload");
        assertThat(details.amount()).isEqualByComparingTo("400");
    }

    @Test
    void pixRefusesWhenTheOrderServiceIsNotWired() {
        PrivatePixCheckout unavailable = new PrivatePixCheckout(forms, () -> null,
                ExclusiveOperation.unguarded(), charges, jointCharges, asaas, Clock.fixed(NOW, ZoneOffset.UTC));
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-1", 1L, NOW));

        assertThatThrownBy(() -> unavailable.pix(TOKEN, CODE)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aMissingQrCodeCanBeRetrievedLaterForTheSameProviderCharge() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-1", 1L, NOW));
        when(orders.get("poc:contact")).thenReturn(view("order-1", 1L));
        when(orders.preparePayment("poc:contact", "PIX", NOW))
                .thenReturn(outcome(payment("AWAITING_PAYMENT", false)));
        when(asaas.findPixDetails("provider")).thenReturn(AsaasPixDetails.EMPTY,
                new AsaasPixDetails("fresh-payload", "fresh-image", NOW.plusSeconds(180)));

        var pending = checkout.pix(TOKEN, CODE);
        var ready = checkout.pix(TOKEN, CODE);

        assertThat(pending.invoiceUrl()).isEqualTo(ready.invoiceUrl());
        assertThat(pending.copyPaste()).isNull();
        assertThat(ready.copyPaste()).isEqualTo("fresh-payload");
        assertThat(ready.qrCodeBase64()).isEqualTo("fresh-image");
        verify(asaas, times(2)).findPixDetails("provider");
        verify(asaas, never()).createPixCharge(any());
    }

    private static FiscalDataInput input() {
        return new FiscalDataInput(br.com.urbana.connect.domain.payment.model.FiscalPersonType.INDIVIDUAL,
                "Ana", "52998224725", "ana@example.com", "01310000", "Rua A", "1", null,
                "Centro", "São Paulo", "SP", "Brasil");
    }

    private static FiscalFormRequest request(String orderId, Long revision, Instant usedAt) {
        return new FiscalFormRequest("form", "hash", "poc:contact", "conversation",
                NOW.plusSeconds(600), usedAt, NOW, revision, orderId);
    }

    private static OpenOrderService.OrderView view(String orderId, long revision) {
        return new OpenOrderService.OrderView(List.of(), new BigDecimal("400"), "Sala", true, null,
                revision, List.of(), false, orderId);
    }

    private static OrderPaymentResult payment(String status, boolean review) {
        return new OrderPaymentResult("SINGLE", status, "charge", "provider", new BigDecimal("400"),
                "PIX", "https://sandbox.asaas.com/i/test", "payload", NOW.plusSeconds(120), "Sala",
                false, false, review, review ? "REVIEW" : null, List.of());
    }

    private static OpenOrderService.PaymentOutcome outcome(OrderPaymentResult result) {
        return new OpenOrderService.PaymentOutcome(result.status(), view("order-1", 1L), null, null, "", false,
                result);
    }

    @Test
    void previousOrderAndPreviousRevisionCannotRevealCurrentSummary() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-1", 1L, null));
        when(orders.get("poc:contact")).thenReturn(view("order-2", 1L), view("order-1", 2L));
        assertThatThrownBy(() -> checkout.summary(TOKEN, CODE)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> checkout.summary(TOKEN, CODE)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(asaas, charges, jointCharges);
    }

    @Test
    void showsTheAcceptedJointOrderSummaryForPixAndCardWithoutInternalFields() {
        var room = new OpenOrderService.OrderView.Item(1, "a", "DECOR_INTERIORES", "Decor Interiores",
                "Sala", new BigDecimal("400"), true, "private", NOW);
        var bedroom = new OpenOrderService.OrderView.Item(2, "b", "DECOR_PINTURA", "Decor Pintura",
                "Quarto", new BigDecimal("250"), true, "private", NOW);
        when(orders.get("poc:contact")).thenReturn(new OpenOrderService.OrderView(
                List.of(room, bedroom), new BigDecimal("650"), "", true, null, 2L, List.of(), false, "order-1"));

        for (PaymentMethod method : List.of(PaymentMethod.PIX, PaymentMethod.CREDIT_CARD)) {
            when(forms.verify(TOKEN, CODE)).thenReturn(new FiscalFormRequest("id", "hash", "poc:contact",
                    "conversation", NOW.plusSeconds(60), NOW, NOW, 2L, "order-1", method));

            var summary = checkout.summary(TOKEN, CODE);

            assertThat(summary.items()).extracting(PrivatePixCheckout.Line::service)
                    .containsExactly("Decor Interiores", "Decor Pintura");
            assertThat(summary.items()).extracting(PrivatePixCheckout.Line::environment)
                    .containsExactly("Sala", "Quarto");
            assertThat(summary.items()).extracting(PrivatePixCheckout.Line::amount)
                    .containsExactly(new BigDecimal("400"), new BigDecimal("250"));
            assertThat(summary.total()).isEqualByComparingTo("650");
            assertThat(summary.paymentMethod()).isEqualTo(method);
            assertThat(summary.toString()).doesNotContain("private", "terms", "charge");
        }
        verify(orders, never()).preparePayment(anyString(), anyString(), any());
        verifyNoInteractions(asaas, charges, jointCharges);
    }

    @Test
    void showsTheAcceptedOrderItemsWithoutRevealingInternalFieldsAndBlocksPixOnCardLinks() {
        when(forms.verify(TOKEN, CODE)).thenReturn(new FiscalFormRequest("id", "hash", "poc:contact",
                "conversation", NOW.plusSeconds(60), NOW, NOW, 2L, "order-1", PaymentMethod.CREDIT_CARD));
        var room = new OpenOrderService.OrderView.Item(1, "a", "DECOR_INTERIORES", "Decor Interiores",
                "Sala", new BigDecimal("400"), true, "private", NOW);
        var bedroom = new OpenOrderService.OrderView.Item(2, "b", "DECOR_PINTURA", "Decor Pintura",
                "Quarto", new BigDecimal("250"), true, "private", NOW);
        when(orders.get("poc:contact")).thenReturn(new OpenOrderService.OrderView(
                List.of(room, bedroom), new BigDecimal("650"), "", true, null, 2L, List.of(), false, "order-1"));

        var summary = checkout.summary(TOKEN, CODE);
        assertThat(summary.items()).extracting(PrivatePixCheckout.Line::environment).containsExactly("Sala", "Quarto");
        assertThat(summary.items().getFirst().service()).isEqualTo("Decor Interiores");
        assertThat(summary.items().getLast().amount()).isEqualByComparingTo("250");
        assertThat(summary.total()).isEqualByComparingTo("650");
        assertThat(summary.paymentMethod()).isEqualTo(PaymentMethod.CREDIT_CARD);
        assertThat(summary.toString()).doesNotContain("private");
        assertThatThrownBy(() -> checkout.pix(TOKEN, CODE)).isInstanceOf(IllegalStateException.class);
        verify(orders, never()).preparePayment(anyString(), anyString(), any());
        verifyNoInteractions(asaas, charges, jointCharges);
    }

    @Test
    void neverReturnsPixDetailsWhenTheProvidedAmountDiffersFromTheOrder() {
        when(forms.verify(TOKEN, CODE)).thenReturn(request("order-1", 1L, NOW));
        when(orders.get("poc:contact")).thenReturn(new OpenOrderService.OrderView(List.of(),
                new BigDecimal("250"), "Sala", true, null, 1L, List.of(), false, "order-1"));
        when(orders.preparePayment("poc:contact", "PIX", NOW)).thenReturn(outcome(payment("AWAITING_PAYMENT", false)));
        assertThatThrownBy(() -> checkout.pix(TOKEN, CODE)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("amount differs");
        verifyNoInteractions(asaas, charges, jointCharges);
    }
}
