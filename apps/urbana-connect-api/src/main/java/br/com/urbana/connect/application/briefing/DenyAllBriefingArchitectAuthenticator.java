package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;

import java.util.Optional;

/** Safe default when no production identity provider is provisioned. */
public final class DenyAllBriefingArchitectAuthenticator implements BriefingArchitectAuthenticator {
    @Override
    public Optional<BriefingArchitectPrincipal> authenticate(String authorizationHeader) {
        return Optional.empty();
    }
}
