package br.com.urbana.connect.infrastructure.ai.openrouter;

import br.com.urbana.connect.domain.funds.model.AiFundsBalance;
import br.com.urbana.connect.domain.funds.model.AiFundsProviderUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpStatus.FORBIDDEN;

class OpenRouterCreditsGatewayTest {
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void readsAccountBalanceFromTheOfficialReadOnlyCreditsEndpoint() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenRouterCreditsGateway gateway = new OpenRouterCreditsGateway(builder,
                "https://openrouter.test/api/v1/", "management-key-value",
                Clock.fixed(NOW, ZoneOffset.UTC));
        server.expect(once(), requestTo("https://openrouter.test/api/v1/credits"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer management-key-value"))
                .andRespond(withSuccess("""
                        {"data":{"total_credits":100.5,"total_usage":25.75}}
                        """, MediaType.APPLICATION_JSON));

        AiFundsBalance balance = gateway.fetch();

        assertThat(balance.totalCreditsUsd()).isEqualByComparingTo("100.50");
        assertThat(balance.totalUsageUsd()).isEqualByComparingTo("25.75");
        assertThat(balance.remainingUsd()).isEqualByComparingTo("74.75");
        assertThat(balance.observedAt()).isEqualTo(NOW);
        server.verify();
    }

    @Test
    void aProviderRejectionFailsClosedWithoutLeakingTheManagementKey() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenRouterCreditsGateway gateway = new OpenRouterCreditsGateway(builder,
                "https://openrouter.test/api/v1", "super-secret-management-key",
                Clock.fixed(NOW, ZoneOffset.UTC));
        server.expect(requestTo("https://openrouter.test/api/v1/credits"))
                .andRespond(withStatus(FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":403,\"message\":\"Only management keys can perform this operation\"}}"));

        assertThatThrownBy(gateway::fetch)
                .isInstanceOf(AiFundsProviderUnavailableException.class)
                .satisfies(failure -> assertThat(((AiFundsProviderUnavailableException) failure).status())
                        .isEqualTo(403))
                .hasMessageNotContaining("super-secret-management-key");
        server.verify();
    }

    @Test
    void aMissingManagementKeyIsRejectedWhenTheMonitorIsExplicitlyEnabled() {
        assertThatThrownBy(() -> new OpenRouterCreditsGateway(RestClient.builder(),
                "https://openrouter.test/api/v1", " ",
                Clock.fixed(NOW, ZoneOffset.UTC)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("management key");
    }
}
