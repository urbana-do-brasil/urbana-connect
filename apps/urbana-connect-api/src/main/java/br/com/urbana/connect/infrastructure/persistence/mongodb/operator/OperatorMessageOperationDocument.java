package br.com.urbana.connect.infrastructure.persistence.mongodb.operator;

import br.com.urbana.connect.domain.operator.model.OperatorMessageOperationState;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "operator_message_operations")
@CompoundIndex(name = "operator_message_operations_conversation_state",
        def = "{'conversationId': 1, 'state': 1}")
public class OperatorMessageOperationDocument {
    @Id
    private String idempotencyKey;
    private String actorId;
    private String contactId;
    private String conversationId;
    private String action;
    private String contentDigest;
    private String text;
    private String eventId;
    private OperatorMessageOperationState state;
    private String failureCode;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant attemptedAt;
    private Instant completedAt;
    private Instant reconciledAt;
}
