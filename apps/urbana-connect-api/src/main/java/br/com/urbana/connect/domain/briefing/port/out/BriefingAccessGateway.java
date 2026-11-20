package br.com.urbana.connect.domain.briefing.port.out;

import br.com.urbana.connect.domain.briefing.model.BriefingAccessChallenge;
import br.com.urbana.connect.domain.briefing.model.BriefingAccessSession;

import java.util.Optional;

public interface BriefingAccessGateway {
    BriefingAccessChallenge createChallenge(BriefingAccessChallenge challenge);

    Optional<BriefingAccessChallenge> findChallengeByPublicRef(String publicRef);

    void revokePendingChallenges(String chargeId, String browserHash, java.time.Instant now);

    BriefingAccessChallenge saveChallenge(BriefingAccessChallenge challenge);

    Optional<BriefingAccessSession> findSession(String chargeId, String browserHash);

    BriefingAccessSession saveSession(BriefingAccessSession session);
}
