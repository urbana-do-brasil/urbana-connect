package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "operational_notices")
@CompoundIndex(name = "operational_notice_dispatch_queue",
        def = "{'status': 1, 'createdAt': 1}")
public class OperationalNoticeDocument {
    @Id
    private String id;
    private String kind;
    private String contactId;
    private String conversationId;
    private String contractingUnitId;
    private String chargeId;
    private String briefingId;
    private long briefingRevision;
    private String handoffId;
    private String serviceType;
    private String serviceName;
    private String environmentName;
    private String bookingUrl;
    @Indexed
    private String status;
    private String blockedReason;
    private String claimId;
    private Instant claimedAt;
    private Instant claimExpiresAt;
    private String deliveryMode;
    private String failureCode;
    private String providerMessageId;
    private int attemptCount;
    private Instant lastAttemptAt;
    private Instant sentAt;
    private Instant createdAt;
    private Instant updatedAt;
    private long version;
}
