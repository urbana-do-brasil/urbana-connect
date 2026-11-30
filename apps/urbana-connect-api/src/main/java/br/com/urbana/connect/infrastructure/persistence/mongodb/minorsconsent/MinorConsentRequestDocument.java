package br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * Private locator plus immutable term snapshot. Only the token hash is stored;
 * the raw token exists only in the response that creates the link. At most one
 * request exists per unit and order revision.
 */
@Data
@Document(collection = "minor_consent_requests")
@CompoundIndex(name = "minor_consent_request_unit_revision_unique",
        def = "{'contractingUnitId': 1, 'orderRevision': 1}", unique = true)
public class MinorConsentRequestDocument {
    @Id
    private String id;
    @Indexed(unique = true)
    private String tokenHash;
    private String conversationId;
    private String contactId;
    private String contractingUnitId;
    private String serviceType;
    private String environmentLabel;
    private long orderRevision;
    private String termsVersion;
    private String termsHash;
    private String termsText;
    private String status;
    private long requestRevision;
    private Instant expiresAt;
    private Instant createdAt;
    private Instant updatedAt;
    private String acceptanceId;
    private Instant acceptedAt;
    private long version;
}
