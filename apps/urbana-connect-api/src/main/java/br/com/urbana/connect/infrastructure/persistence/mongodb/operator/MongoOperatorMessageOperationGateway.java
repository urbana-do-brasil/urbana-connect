package br.com.urbana.connect.infrastructure.persistence.mongodb.operator;

import br.com.urbana.connect.domain.operator.model.OperatorMessageOperation;
import br.com.urbana.connect.domain.operator.model.OperatorMessageOperationState;
import br.com.urbana.connect.domain.operator.port.out.OperatorMessageOperationGateway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * MongoDB-backed reservation store. The idempotency key is the document id,
 * so concurrent inserts across processes have a single winner.
 */
public final class MongoOperatorMessageOperationGateway implements OperatorMessageOperationGateway {
    static final String COLLECTION = "operator_message_operations";
    private final MongoTemplate mongo;

    public MongoOperatorMessageOperationGateway(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public Optional<OperatorMessageOperation> findByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(mongo.findById(idempotencyKey,
                OperatorMessageOperationDocument.class, COLLECTION)).map(MongoOperatorMessageOperationGateway::toDomain);
    }

    @Override
    public boolean insertIfAbsent(OperatorMessageOperation operation) {
        try {
            mongo.insert(toDocument(operation), COLLECTION);
            return true;
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
    }

    @Override
    public Optional<OperatorMessageOperation> transition(String idempotencyKey,
                                                         Set<OperatorMessageOperationState> expectedStates,
                                                         OperatorMessageOperationState targetState,
                                                         String failureCode,
                                                         Instant attemptedAt,
                                                         Instant completedAt,
                                                         Instant reconciledAt,
                                                         Instant updatedAt) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || expectedStates == null
                || expectedStates.isEmpty() || targetState == null || updatedAt == null) {
            throw new IllegalArgumentException("invalid operation transition");
        }
        Query query = Query.query(Criteria.where("_id").is(idempotencyKey)
                .and("state").in(expectedStates));
        Update update = new Update().set("state", targetState).set("updatedAt", updatedAt);
        if (failureCode == null || failureCode.isBlank()) {
            update.unset("failureCode");
        } else {
            update.set("failureCode", failureCode);
        }
        if (attemptedAt != null) {
            update.set("attemptedAt", attemptedAt);
        }
        if (completedAt != null) {
            update.set("completedAt", completedAt);
        }
        if (reconciledAt != null) {
            update.set("reconciledAt", reconciledAt);
        }
        OperatorMessageOperationDocument updated = mongo.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), OperatorMessageOperationDocument.class,
                COLLECTION);
        return Optional.ofNullable(updated).map(MongoOperatorMessageOperationGateway::toDomain);
    }

    @Override
    public List<OperatorMessageOperation> findOpenByConversationId(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return List.of();
        }
        Query query = Query.query(Criteria.where("conversationId").is(conversationId)
                .and("state").in(OperatorMessageOperationState.RESERVED,
                        OperatorMessageOperationState.SENDING,
                        OperatorMessageOperationState.PENDING));
        return mongo.find(query, OperatorMessageOperationDocument.class, COLLECTION).stream()
                .map(MongoOperatorMessageOperationGateway::toDomain)
                .toList();
    }

    private static OperatorMessageOperationDocument toDocument(OperatorMessageOperation operation) {
        OperatorMessageOperationDocument document = new OperatorMessageOperationDocument();
        document.setIdempotencyKey(operation.idempotencyKey());
        document.setActorId(operation.actorId());
        document.setContactId(operation.contactId());
        document.setConversationId(operation.conversationId());
        document.setAction(operation.action());
        document.setContentDigest(operation.contentDigest());
        document.setText(operation.text());
        document.setEventId(operation.eventId());
        document.setState(operation.state());
        document.setFailureCode(operation.failureCode());
        document.setCreatedAt(operation.createdAt());
        document.setUpdatedAt(operation.updatedAt());
        document.setAttemptedAt(operation.attemptedAt());
        document.setCompletedAt(operation.completedAt());
        document.setReconciledAt(operation.reconciledAt());
        return document;
    }

    private static OperatorMessageOperation toDomain(OperatorMessageOperationDocument document) {
        return new OperatorMessageOperation(document.getIdempotencyKey(), document.getActorId(),
                document.getContactId(), document.getConversationId(), document.getAction(),
                document.getContentDigest(), document.getText(), document.getEventId(),
                document.getState(), document.getFailureCode(), document.getCreatedAt(),
                document.getUpdatedAt(), document.getAttemptedAt(), document.getCompletedAt(),
                document.getReconciledAt());
    }
}
