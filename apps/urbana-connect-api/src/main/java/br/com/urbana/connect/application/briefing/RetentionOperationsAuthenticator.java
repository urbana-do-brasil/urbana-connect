package br.com.urbana.connect.application.briefing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;

/**
 * Separate bearer identity for final retention operations. It is distinct from
 * the architect review credential and from the customer link. When no token is
 * configured every request is denied, so a half-configured deployment cannot
 * approve a destructive operation.
 */
public final class RetentionOperationsAuthenticator {
    private final String expectedToken;
    private final String principalId;

    public RetentionOperationsAuthenticator(String expectedToken, String principalId) {
        this.expectedToken = expectedToken == null ? "" : expectedToken.trim();
        this.principalId = principalId == null || principalId.isBlank()
                ? "retention-operations" : principalId.trim();
    }

    public Optional<RetentionOperationsPrincipal> authenticate(String authorization) {
        if (expectedToken.isBlank() || authorization == null
                || !authorization.startsWith("Bearer ")) {
            return Optional.empty();
        }
        String presented = authorization.substring("Bearer ".length()).trim();
        if (presented.isBlank()) {
            return Optional.empty();
        }
        boolean matches = MessageDigest.isEqual(expectedToken.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
        return matches ? Optional.of(new RetentionOperationsPrincipal(principalId)) : Optional.empty();
    }

    public record RetentionOperationsPrincipal(String id) {
        public RetentionOperationsPrincipal {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("principal id must not be blank");
            }
        }
    }
}
