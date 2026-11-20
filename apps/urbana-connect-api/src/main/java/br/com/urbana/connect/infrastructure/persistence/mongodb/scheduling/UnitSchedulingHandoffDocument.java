package br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "unit_scheduling_handoffs")
@CompoundIndex(name = "scheduling_architect_queue",
        def = "{'architectId': 1, 'status': 1, 'queuedAt': 1}")
public class UnitSchedulingHandoffDocument {
    @Id
    private String id;
    @Indexed(unique = true)
    private String briefingRevisionKey;
    private String briefingId;
    private long briefingRevision;
    private String chargeId;
    private String contractingUnitId;
    private String conversationId;
    private String contactId;
    private String architectId;
    private String serviceType;
    private String serviceName;
    private String environmentName;
    private String bookingUrl;
    private String status;
    private Instant queuedAt;
    private Instant sentAt;
    private Instant handoffReadyAt;
    private String deliveryBlockedReason;
    private Instant lastAttemptAt;
    private int deliveryAttempts;
    private Instant createdAt;
    private Instant updatedAt;
    private long version;
}
