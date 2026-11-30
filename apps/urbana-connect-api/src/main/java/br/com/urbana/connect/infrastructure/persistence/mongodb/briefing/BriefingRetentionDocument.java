package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * Flattened, content-free retention tombstone. It never stores answers,
 * measures, notes, attachment names or object keys, so it remains safe to keep
 * after the private briefing has been expunged.
 */
@Data
@Document(collection = "briefing_retention_dispositions")
public class BriefingRetentionDocument {
    @Id
    private String id;
    @Indexed(unique = true)
    private String briefingId;
    private String chargeId;
    @Indexed(unique = true)
    private String contractingUnitId;
    private String status;
    private String retentionBasis;
    private String deliveryDate;
    private String supportEndsOn;
    private String deliveryRegisteredBy;
    private Instant deliveryRegisteredAt;
    private String cancellationStatus;
    private String cancellationReason;
    private String cancellationRequestedBy;
    private Instant cancellationRequestedAt;
    private String cancellationDecisionReason;
    private String cancellationDecidedBy;
    private Instant cancellationDecidedAt;
    private boolean holdActive;
    private String holdReason;
    private String holdPlacedBy;
    private Instant holdPlacedAt;
    private String holdReleasedBy;
    private Instant holdReleasedAt;
    private String disposalStartedBy;
    private Instant disposalStartedAt;
    private String disposalReason;
    private String disposedBy;
    private Instant disposedAt;
    private String lastFailure;
    private int purgedAttachments;
    private int purgedFiles;
    private Instant createdAt;
    private Instant updatedAt;
    private long version;
}
