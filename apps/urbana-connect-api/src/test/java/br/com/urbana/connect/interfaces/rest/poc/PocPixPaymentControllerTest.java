package br.com.urbana.connect.interfaces.rest.poc;

import br.com.urbana.connect.application.payment.PixCheckoutResult;
import br.com.urbana.connect.application.payment.PixCheckoutService;
import br.com.urbana.connect.application.payment.PixCheckoutStatus;
import br.com.urbana.connect.domain.payment.model.TermsNotAcceptedException;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PocPixPaymentControllerTest {
    private static final String TOKEN = "poc-token";
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    private final PixCheckoutService checkout = mock(PixCheckoutService.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new PocPixPaymentController(checkout, TOKEN)).build();

    @Test
    void refusesRequestsWithoutTheBearerToken() throws Exception {
        mvc.perform(post("/api/poc/payments/unit-charges/ana"))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/api/poc/payments/unit-charges/ana"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsAnInvalidContactAlias() throws Exception {
        mvc.perform(post("/api/poc/payments/unit-charges/ana%20silva")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isBadRequest());

        mvc.perform(get("/api/poc/payments/unit-charges/ana%20silva")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createsAUnitChargeAndUsesTheBodyMethodWhenTheQueryIsEmpty() throws Exception {
        when(checkout.createOrResumeForContact(eq("poc:ana"), eq("CREDIT_CARD")))
                .thenReturn(result(false), result(true));

        mvc.perform(post("/api/poc/payments/unit-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\":\"CREDIT_CARD\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.chargeId").value("charge-1"));

        mvc.perform(post("/api/poc/payments/unit-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\":\"CREDIT_CARD\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void defaultsToPixWhenNoMethodIsInformed() throws Exception {
        when(checkout.createOrResumeForContact(eq("poc:ana"), eq("PIX"))).thenReturn(result(false));

        mvc.perform(post("/api/poc/payments/pix-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isCreated());

        verify(checkout).createOrResumeForContact("poc:ana", "PIX");
    }

    @Test
    void theQueryMethodWinsOverTheBody() throws Exception {
        when(checkout.createOrResumeForContact(eq("poc:ana"), eq("PIX"))).thenReturn(result(false));

        mvc.perform(post("/api/poc/payments/unit-charges/ana?method=PIX")
                        .header("Authorization", "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\":\"CREDIT_CARD\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void mapsTermsAndStateConflicts() throws Exception {
        when(checkout.createOrResumeForContact(eq("poc:ana"), any()))
                .thenThrow(new TermsNotAcceptedException("missing"));

        mvc.perform(post("/api/poc/payments/unit-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("TERMS_NOT_ACCEPTED"));

        when(checkout.createOrResumeForContact(eq("poc:bia"), any()))
                .thenThrow(new IllegalArgumentException("invalid"));
        mvc.perform(post("/api/poc/payments/unit-charges/bia")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYMENT_REQUEST"));
    }

    @Test
    void returnsTheCurrentStatusOrNotFound() throws Exception {
        when(checkout.statusForContact("poc:ana"))
                .thenReturn(new PixCheckoutStatus("charge-1", "AWAITING_PAYMENT", false, false, 0));

        mvc.perform(get("/api/poc/payments/unit-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_PAYMENT"));

        when(checkout.statusForContact("poc:bia"))
                .thenThrow(new IllegalStateException("missing"));
        mvc.perform(get("/api/poc/payments/unit-charges/bia")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("PAYMENT_NOT_FOUND"));
    }

    private static PixCheckoutResult result(boolean duplicate) {
        return new PixCheckoutResult("charge-1", "pay-1", "AWAITING_PAYMENT",
                new BigDecimal("400.00"), "https://example.test/invoice", "PIX", NOW.plusSeconds(3600),
                "https://example.test/briefing", duplicate, false, "CREDIT_CARD");
    }
}
