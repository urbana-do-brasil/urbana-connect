package br.com.urbana.connect.interfaces.rest.poc;

import br.com.urbana.connect.application.payment.FiscalDataInput;
import br.com.urbana.connect.application.payment.FiscalDataService;
import br.com.urbana.connect.domain.payment.model.FiscalDataLockedException;
import br.com.urbana.connect.domain.payment.model.FiscalDataTooEarlyException;
import br.com.urbana.connect.domain.payment.model.FiscalReviewRequiredException;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import br.com.urbana.connect.domain.payment.model.ProviderAuthorizationException;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PocFiscalDataControllerTest {
    private static final String BODY = """
            {"personType":"PF","name":"Ana Souza","taxId":"52998224725",
             "email":"ana@example.com","postalCode":"01310000","street":"Rua A",
             "number":"10","district":"Centro","city":"São Paulo","state":"SP"}
            """;

    private final FiscalDataService fiscalData = mock(FiscalDataService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new PocFiscalDataController(fiscalData, "test-token")).build();

    @Test
    void differentiatesReviewAuthorizationTransientInvalidAndLockedFailures() throws Exception {
        when(fiscalData.submit(eq("poc:ana"), any(FiscalDataInput.class)))
                .thenThrow(new FiscalReviewRequiredException("private duplicate"))
                .thenThrow(new ProviderAuthorizationException("private unauthorized"))
                .thenThrow(new PaymentProviderUnavailableException("private unavailable"))
                .thenThrow(new IllegalArgumentException("private invalid"))
                .thenThrow(new FiscalDataLockedException("private locked"))
                .thenThrow(new FiscalDataTooEarlyException("private too early"));
        var request = post("/api/poc/payments/fiscal-data/ana")
                .header("Authorization", "Bearer test-token")
                .contentType(MediaType.APPLICATION_JSON).content(BODY);

        mvc.perform(request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.message").doesNotExist());
        mvc.perform(request).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("PROVIDER_AUTHORIZATION_FAILED"));
        mvc.perform(request).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("PAYMENT_PROVIDER_UNAVAILABLE"));
        mvc.perform(request).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_FISCAL_DATA"));
        mvc.perform(request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FISCAL_DATA_LOCKED"));
        mvc.perform(request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("TERMS_NOT_ACCEPTED"));
    }

    @Test
    void rejectsMissingOrWrongBearerTokenWithUnauthorized() throws Exception {
        mvc.perform(post("/api/poc/payments/fiscal-data/ana")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/poc/payments/fiscal-data/ana")
                        .header("Authorization", "Bearer wrong-token")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
    }
}
