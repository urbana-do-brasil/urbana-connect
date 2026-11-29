package br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * Immutable acceptance evidence. {@code guardianCpf} contains only the eleven
 * normalized digits; no formatted CPF and no token are stored here.
 */
@Data
@Document(collection = "minor_consent_acceptances")
@CompoundIndex(name = "minor_consent_acceptance_unit_revision_unique",
        def = "{'contractingUnitId': 1, 'orderRevision': 1}", unique = true)
public class MinorConsentAcceptanceDocument {
    @Id
    private String id;
    @Indexed(unique = true)
    private String requestId;
    private long requestRevision;
    private String conversationId;
    private String contactId;
    private String contractingUnitId;
    private String serviceType;
    private String environmentLabel;
    private long orderRevision;
    private String termsVersion;
    private String termsHash;
    private String guardianName;
    private String guardianCpf;
    private String guardianAddress;
    private String guardianContact;
    private String guardianEmail;
    private String childName;
    private String childBirthDate;
    private String declarationText;
    private Instant acceptedAt;
    private Instant recordedAt;
    private long version;
}
