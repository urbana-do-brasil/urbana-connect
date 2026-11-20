package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Explicit local/demo identity only. Each token maps to one architect id; the
 * briefing must also be assigned to that id. This is not wired unless
 * urbana.briefing.architect.mode=local-simulated and a separate token is
 * configured. Production provisioning remains pending.
 */
public final class LocalSimulatedBriefingArchitectAuthenticator implements BriefingArchitectAuthenticator {
    private final Map<String, BriefingArchitectPrincipal> byToken;

    public LocalSimulatedBriefingArchitectAuthenticator(Map<String, BriefingArchitectPrincipal> byToken) {
        if (byToken == null || byToken.isEmpty()) {
            throw new IllegalArgumentException("at least one local architect principal is required");
        }
        this.byToken = new LinkedHashMap<>(byToken);
    }

    @Override
    public Optional<BriefingArchitectPrincipal> authenticate(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            return Optional.empty();
        }
        String presented = authorizationHeader.substring("Bearer ".length()).trim();
        if (presented.isBlank()) {
            return Optional.empty();
        }
        for (Map.Entry<String, BriefingArchitectPrincipal> entry : byToken.entrySet()) {
            if (BriefingSecrets.constantTimeEquals(entry.getKey(), presented)) {
                return Optional.of(entry.getValue());
            }
        }
        return Optional.empty();
    }
}
