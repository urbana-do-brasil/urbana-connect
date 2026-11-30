package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingAccessChallengeStatus;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "briefing_access_challenges")
@CompoundIndex(name = "challenge_browser_charge", def = "{'chargeId': 1, 'browserHash': 1}")
public class BriefingAccessChallengeDocument {
    @Id
    private String id;
    private String chargeId;
    private String contactId;
    private String browserHash;
    @Indexed(unique = true)
    private String publicRef;
    private String codeHash;
    private int attempts;
    private int maxAttempts;
    private BriefingAccessChallengeStatus status;
    private Instant createdAt;
    private Instant expiresAt;
    private Instant verifiedAt;
}
