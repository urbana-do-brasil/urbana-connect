package br.com.urbana.connect.interfaces.rest.poc;

import br.com.urbana.connect.application.payment.JointChargeResult;
import br.com.urbana.connect.application.payment.JointChargeService;
import br.com.urbana.connect.domain.payment.model.FreshAcceptanceRequiredException;
import br.com.urbana.connect.domain.payment.model.PaymentProviderUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PocJointPaymentControllerTest {
    private static final String TOKEN = "poc-token";
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    private final JointChargeService service = mock(JointChargeService.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new PocJointPaymentController(service, TOKEN)).build();

    @Test
    void refusesRequestsWithoutTheBearerToken() throws Exception {
        mvc.perform(post("/api/poc/payments/joint-charges/ana")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"termsPresentationIds\":[],\"method\":\"PIX\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsAnInvalidContactAlias() throws Exception {
        mvc.perform(post("/api/poc/payments/joint-charges/ana%20silva")
                        .header("Authorization", "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"termsPresentationIds\":[],\"method\":\"PIX\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYMENT_REQUEST"));
    }

    @Test
    void createsAChargeForTheContact() throws Exception {
        when(service.createOrResumeForContact(eq("poc:ana"), any()))
                .thenReturn(result(false), result(true));

        mvc.perform(post("/api/poc/payments/joint-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"termsPresentationIds":["terms-1","terms-2"],"method":"PIX"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.chargeId").value("joint-1"));

        mvc.perform(post("/api/poc/payments/joint-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"termsPresentationIds":["terms-1","terms-2"],"method":"PIX"}
                                """))
                .andExpect(status().isOk());
    }

    @Test
    void mapsAFreshAcceptanceConflict() throws Exception {
        when(service.createOrResumeForContact(eq("poc:ana"), any()))
                .thenThrow(new FreshAcceptanceRequiredException("evidence changed"));

        mvc.perform(post("/api/poc/payments/joint-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"termsPresentationIds":["terms-1"],"method":"PIX"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("FRESH_ACCEPTANCE_REQUIRED"));
    }

    @Test
    void mapsAProviderOutageToServiceUnavailable() throws Exception {
        when(service.createOrResumeForContact(eq("poc:ana"), any()))
                .thenThrow(new PaymentProviderUnavailableException("provider offline"));

        mvc.perform(post("/api/poc/payments/joint-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"termsPresentationIds":["terms-1"],"method":"PIX"}
                                """))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("PAYMENT_PROVIDER_UNAVAILABLE"));
    }

    @Test
    void returnsTheCurrentChargeOrNotFound() throws Exception {
        when(service.statusForContact("poc:ana")).thenReturn(result(false));
        mvc.perform(get("/api/poc/payments/joint-charges/ana")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_PAYMENT"));

        when(service.statusForContact("poc:bia"))
                .thenThrow(new IllegalStateException("missing"));
        mvc.perform(get("/api/poc/payments/joint-charges/bia")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("PAYMENT_NOT_FOUND"));
    }

    @Test
    void returnsTheChargeHistory() throws Exception {
        when(service.historyForContact("poc:ana")).thenReturn(List.of(result(false)));

        mvc.perform(get("/api/poc/payments/joint-charges/ana/history")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].chargeId").value("joint-1"));

        mvc.perform(get("/api/poc/payments/joint-charges/ana/history"))
                .andExpect(status().isUnauthorized());
    }

    private static JointChargeResult result(boolean duplicate) {
        return new JointChargeResult("joint-1", "pay-1", "AWAITING_PAYMENT", new BigDecimal("30.00"),
                "2 itens", "https://example.test/invoice", "PIX", NOW.plusSeconds(3600), duplicate,
                true, false, false, null, null, null, null, NOW, NOW, null, List.of());
    }
}
