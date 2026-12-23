package br.com.urbana.connect.infrastructure.persistence.mongodb.operator;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "operator_conversation_returns")
public class OperatorConversationReturnDocument {
    @Id
    private String id;
    private String actorId;
    private String contactId;
    private String conversationId;
    private String action;
    private long expectedVersion;
    private String state;
    private String outcome;
    private String ownership;
    private String resumeStatus;
    private String resumeId;
    private long resultingVersion;
    private String proactiveStatus;
    private boolean proactiveDelivered;
    private Instant createdAt;
    private Instant updatedAt;
}
