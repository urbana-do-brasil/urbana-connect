package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "reception_handoff_confirmations")
public class HandoffConfirmationDocument {
    @Id
    private String id;
    @Indexed
    private String handoffId;
    @Indexed
    private String conversationId;
    @Indexed
    private String contactId;
    private String text;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant sentAt;
    private int attempts;
    private Instant lastAttemptAt;
    private Instant claimedAt;
}
