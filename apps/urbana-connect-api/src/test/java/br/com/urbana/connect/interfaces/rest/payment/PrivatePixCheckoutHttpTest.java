package br.com.urbana.connect.interfaces.rest.payment;

import br.com.urbana.connect.application.config.SecurityConfig;
import br.com.urbana.connect.application.payment.FiscalFormService;
import br.com.urbana.connect.application.payment.OrderPaymentResult;
import br.com.urbana.connect.application.payment.PrivatePixCheckout;
import br.com.urbana.connect.application.reception.OpenOrderService;
import br.com.urbana.connect.application.security.ExclusiveOperation;
import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;
import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.port.out.AsaasPaymentGateway;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = FiscalFormController.class, properties = "urbana.payments.asaas.enabled=true")
@Import({SecurityConfig.class, PrivatePixCheckoutHttpTest.CheckoutConfiguration.class})
class PrivatePixCheckoutHttpTest {
    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final String PATH = FiscalFormService.BASE_PATH + "/test-token";

    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private FiscalFormService forms;
    @MockitoBean
    private OpenOrderService orders;
    @MockitoBean
    private PaymentChargeGateway charges;

    @Test
    void securityLetsTheBrowserOpenTheCheckoutButDoesNotExposePixWithoutTheCode() throws Exception {
        when(forms.view("test-token")).thenReturn(new FiscalFormService.Presentation("PENDING", NOW, true));
        when(forms.verify("test-token", "000000")).thenThrow(new IllegalArgumentException("invalid code"));

        mvc.perform(get(PATH)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post(PATH + "/api/pix").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verificationCode\":\"000000\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(orders, charges);
    }

    @Test
    void aLinkForAnEarlierOrderRevisionCannotCreateOrLoadPix() throws Exception {
        when(forms.verify("test-token", "123456")).thenReturn(request("order-1", 1L, NOW));
        when(orders.get("poc:customer")).thenReturn(orderView(2L));

        mvc.perform(post(PATH + "/api/pix").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verificationCode\":\"123456\"}"))
                .andExpect(status().isGone());
        verifyNoInteractions(charges);
    }

    @Test
    void afterFiscalSubmissionTheSamePageReceivesThePendingOrderPixAndNoBriefingLocator() throws Exception {
        when(forms.verify("test-token", "123456")).thenReturn(request("order-1", 1L, NOW));
        OpenOrderService.OrderView order = orderView(1L);
        when(orders.get("poc:customer")).thenReturn(order);
        var result = new OrderPaymentResult("SINGLE", "AWAITING_PAYMENT", "charge", "provider-charge",
                new BigDecimal("400"), "PIX", "https://sandbox.asaas.com/i/test", "payload",
                NOW.plusSeconds(120), "Sala", false, false, false, null, List.of());
        when(orders.preparePayment("poc:customer", "PIX", NOW)).thenReturn(
                new OpenOrderService.PaymentOutcome("AWAITING_PAYMENT", order, null, null, "", false, result));
        PaymentCharge charge = mock(PaymentCharge.class);
        when(charge.pixEncodedImage()).thenReturn("cGl4");
        when(charges.findById("charge")).thenReturn(Optional.of(charge));

        mvc.perform(post(PATH + "/api/pix").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verificationCode\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.amount").value(400))
                .andExpect(jsonPath("$.copyPaste").value("payload"))
                .andExpect(jsonPath("$.qrCodeBase64").value("cGl4"))
                .andExpect(jsonPath("$.providerChargeId").doesNotExist())
                .andExpect(jsonPath("$.briefingUrl").doesNotExist());
    }

    private static FiscalFormRequest request(String orderId, long revision, Instant usedAt) {
        return new FiscalFormRequest("form", "hash", "poc:customer", "conversation",
                NOW.plusSeconds(120), usedAt, NOW, revision, orderId);
    }

    private static OpenOrderService.OrderView orderView(long revision) {
        return new OpenOrderService.OrderView(List.of(), new BigDecimal("400"), "Sala",
                true, null, revision, List.of(), false, "order-1");
    }

    @TestConfiguration
    static class CheckoutConfiguration {
        @Bean
        PrivatePixCheckout checkout(FiscalFormService forms, OpenOrderService orders, PaymentChargeGateway charges) {
            return new PrivatePixCheckout(forms, () -> orders, ExclusiveOperation.unguarded(),
                    charges, mock(JointChargeGateway.class), mock(AsaasPaymentGateway.class),
                    Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }
}
