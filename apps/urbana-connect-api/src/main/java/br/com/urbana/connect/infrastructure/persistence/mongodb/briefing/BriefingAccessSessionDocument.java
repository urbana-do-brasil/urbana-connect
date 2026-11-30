package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "briefing_access_sessions")
@CompoundIndex(name = "session_browser_charge", def = "{'chargeId': 1, 'browserHash': 1}", unique = true)
public class BriefingAccessSessionDocument {
    @Id
    private String id;
    private String chargeId;
    private String contactId;
    private String browserHash;
    private Instant createdAt;
    private Instant expiresAt;
    private Instant revokedAt;
}
