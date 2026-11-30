package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;

import java.util.Optional;

/** Identity boundary for the responsible architect; default implementations deny. */
public interface BriefingArchitectAuthenticator {
    Optional<BriefingArchitectPrincipal> authenticate(String authorizationHeader);
}
