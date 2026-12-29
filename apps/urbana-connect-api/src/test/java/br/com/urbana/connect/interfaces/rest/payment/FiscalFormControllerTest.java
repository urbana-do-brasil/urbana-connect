package br.com.urbana.connect.interfaces.rest.payment;

import br.com.urbana.connect.application.payment.PrivatePixCheckout;
import br.com.urbana.connect.domain.payment.model.PaymentMethod;
import br.com.urbana.connect.domain.payment.model.FiscalDataLockedException;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import java.math.BigDecimal;
import java.util.List;
import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.ProviderAuthorizationException;
import br.com.urbana.connect.application.payment.FiscalDataInput;
import br.com.urbana.connect.application.payment.FiscalFormService;
import br.com.urbana.connect.domain.payment.model.FiscalPersonType;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FiscalFormControllerTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    private final FiscalFormService service = mock(FiscalFormService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FiscalFormController(service)).build();

    @Test
    void servesThePrivatePageWithoutCachingOrIndexing() throws Exception {
        when(service.view("token-1")).thenReturn(new FiscalFormService.Presentation("PENDING", NOW));

        mvc.perform(get(FiscalFormService.BASE_PATH + "/token-1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Robots-Tag", "noindex, nofollow"));
    }

    @Test
    void servesTheSafeErrorPageInsteadOfRawJsonForAnInvalidToken() throws Exception {
        when(service.view("missing-token")).thenThrow(new IllegalStateException("fiscal form link is invalid"));

        mvc.perform(get(FiscalFormService.BASE_PATH + "/missing-token"))
                .andExpect(status().isGone())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Type", "text/html;charset=UTF-8"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Robots-Tag", "noindex, nofollow"))
                .andExpect(content().string(containsString("id=\"error\"")));
    }

    @Test
    void exposesTheCurrentStateAsJson() throws Exception {
        when(service.view("token-1")).thenReturn(new FiscalFormService.Presentation("USED", NOW));

        mvc.perform(get(FiscalFormService.BASE_PATH + "/token-1/api"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("USED"));
    }

    @Test
    void rejectsASubmissionWithoutABody() throws Exception {
        mvc.perform(post(FiscalFormService.BASE_PATH + "/token-1/api")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_FISCAL_DATA"));
    }

    @Test
    void submitsTheVerificationCodeAndTheFiscalData() throws Exception {
        when(service.submit(eq("token-1"), eq("123456"), any(FiscalDataInput.class)))
                .thenReturn(new FiscalFormService.Receipt("SAVED", "PF", "***.456.789-**"));

        mvc.perform(post(FiscalFormService.BASE_PATH + "/token-1/api")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"verificationCode":"123456","personType":"PF","name":"Ana Silva",
                                 "taxId":"12345678901","email":"ana@example.com","postalCode":"58400000",
                                 "street":"Rua A","number":"10","district":"Centro","city":"Campina Grande",
                                 "state":"PB"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SAVED"))
                .andExpect(jsonPath("$.taxIdMasked").value("***.456.789-**"));

        verify(service).submit(eq("token-1"), eq("123456"), any(FiscalDataInput.class));
    }

    @Test
    void anInvalidSubmissionBecomesAConflictFreeBadRequest() throws Exception {
        when(service.submit(eq("token-1"), eq("000000"), any(FiscalDataInput.class)))
                .thenThrow(new IllegalArgumentException("invalid code"));

        mvc.perform(post(FiscalFormService.BASE_PATH + "/token-1/api")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"verificationCode":"000000","personType":"PF","name":"Ana Silva",
                                 "taxId":"12345678901","email":"ana@example.com","postalCode":"58400000",
                                 "street":"Rua A","number":"10","district":"Centro","city":"Campina Grande",
                                 "state":"PB"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_FISCAL_DATA"));
    }

    @Test
    void pixIsUnavailableWhenTheCheckoutIsNotWired() throws Exception {
        mvc.perform(post(FiscalFormService.BASE_PATH + "/token-1/api/pix")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verificationCode\":\"123456\"}"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.error").value("FISCAL_FORM_UNAVAILABLE"));
    }

    @Test
    void anUnavailableLinkBecomesGone() throws Exception {
        when(service.submit(eq("token-1"), eq("123456"), any(FiscalDataInput.class)))
                .thenThrow(new IllegalStateException("expired"));

        mvc.perform(post(FiscalFormService.BASE_PATH + "/token-1/api")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"verificationCode":"123456","personType":"PJ","name":"Urbana Ltda",
                                 "taxId":"12345678000199","email":"fin@example.com","postalCode":"58400000",
                                 "street":"Rua A","number":"10","district":"Centro","city":"Campina Grande",
                                 "state":"PB"}
                                """))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.error").value("FISCAL_FORM_UNAVAILABLE"));
    }

    @Test
    void distinguishesReviewFromTransientFailureAndNeverLeaksProviderDetails() throws Exception {
        when(service.submit(eq("token-1"), eq("123456"), any(FiscalDataInput.class)))
                .thenThrow(new FiscalReviewRequiredException("private"))
                .thenThrow(new PaymentProviderUnavailableException("private"))
                .thenThrow(new ProviderAuthorizationException("private"))
                .thenThrow(new FiscalFormService.InvalidCodeException())
                .thenThrow(new FiscalDataLockedException("private"));
        var request = post(FiscalFormService.BASE_PATH + "/token-1/api")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"verificationCode":"123456","personType":"PF"}
                        """);
        mvc.perform(request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.message").doesNotExist());
        mvc.perform(request).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("PROVIDER_UNAVAILABLE"));
        mvc.perform(request).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("PROVIDER_AUTHORIZATION_FAILED"));
        mvc.perform(request).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("INVALID_CODE"));
        mvc.perform(request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_PROFILE_LOCKED"));
    }

    @Test
    void verifiesCodeBeforeReturningOnlyPublicSummaryFieldsWithoutCaching() throws Exception {
        var checkout = mock(PrivatePixCheckout.class);
        var client = MockMvcBuilders.standaloneSetup(new FiscalFormController(service, checkout)).build();
        var amount = new BigDecimal("400");
        when(checkout.summary("token-1", "123456")).thenReturn(new PrivatePixCheckout.Summary(
                List.of(new PrivatePixCheckout.Line("Decor Interiores", "Sala", amount)), amount, PaymentMethod.PIX));
        var request = post(FiscalFormService.BASE_PATH + "/token-1/api/summary")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"verificationCode":"123456"}
                        """);
        client.perform(request).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].environment").value("Sala"))
                .andExpect(jsonPath("$.total").value(400))
                .andExpect(jsonPath("$.paymentMethod").value("PIX"))
                .andExpect(jsonPath("$.orderId").doesNotExist());
        mvc.perform(request).andExpect(status().isGone());
    }
}
