package br.com.urbana.connect.infrastructure.ai.openrouter;

import br.com.urbana.connect.domain.funds.model.AiFundsBalance;
import br.com.urbana.connect.domain.funds.model.AiFundsProviderUnavailableException;
import br.com.urbana.connect.domain.funds.port.out.AiFundsBalanceGateway;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Objects;

/**
 * Official read-only OpenRouter credits endpoint:
 * {@code GET /api/v1/credits} (management key required) returns purchased and
 * lifetime-used account credits. The remaining account balance is their
 * difference. The API-key credit cap from {@code GET /api/v1/key} is a
 * different limit and is deliberately not used for account exhaustion.
 *
 * <p>This adapter has no purchase, recharge or spend operation.</p>
 */
public final class OpenRouterCreditsGateway implements AiFundsBalanceGateway {
    private final RestClient client;
    private final Clock clock;

    public OpenRouterCreditsGateway(RestClient.Builder builder, String baseUrl,
                                    String managementApiKey, Clock clock) {
        if (managementApiKey == null || managementApiKey.isBlank()) {
            throw new IllegalStateException(
                    "OpenRouter management key is required when AI funds monitoring is enabled");
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException(
                    "OpenRouter base URL is required when AI funds monitoring is enabled");
        }
        String normalizedBaseUrl = baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.client = Objects.requireNonNull(builder, "builder").clone()
                .baseUrl(normalizedBaseUrl)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + managementApiKey)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    public AiFundsBalance fetch() {
        JsonNode response;
        try {
            response = client.get().uri("/credits").retrieve().body(JsonNode.class);
        } catch (RestClientResponseException rejected) {
            throw new AiFundsProviderUnavailableException(rejected.getStatusCode().value());
        } catch (RestClientException unavailable) {
            throw new AiFundsProviderUnavailableException(0);
        }
        JsonNode data = response == null ? null : response.get("data");
        if (data == null || !data.hasNonNull("total_credits") || !data.hasNonNull("total_usage")) {
            throw new AiFundsProviderUnavailableException(0);
        }
        try {
            return new AiFundsBalance(new BigDecimal(data.get("total_credits").asText()),
                    new BigDecimal(data.get("total_usage").asText()), clock.instant());
        } catch (NumberFormatException invalid) {
            throw new AiFundsProviderUnavailableException(0);
        }
    }
}
