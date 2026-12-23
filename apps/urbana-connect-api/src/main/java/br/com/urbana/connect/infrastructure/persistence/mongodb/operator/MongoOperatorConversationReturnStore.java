package br.com.urbana.connect.infrastructure.persistence.mongodb.operator;

import br.com.urbana.connect.application.operator.OperatorConversationReturnRecord;
import br.com.urbana.connect.application.operator.OperatorConversationReturnStore;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.Optional;

public final class MongoOperatorConversationReturnStore implements OperatorConversationReturnStore {
    private static final String COLLECTION = "operator_conversation_returns";
    private final MongoTemplate template;

    public MongoOperatorConversationReturnStore(MongoTemplate template) {
        this.template = template;
    }

    @Override
    public Optional<OperatorConversationReturnRecord> find(String keyHash) {
        return Optional.ofNullable(template.findById(keyHash, OperatorConversationReturnDocument.class,
                COLLECTION)).map(MongoOperatorConversationReturnStore::toRecord);
    }

    @Override
    public boolean reserve(OperatorConversationReturnRecord record) {
        try {
            template.insert(toDocument(record), COLLECTION);
            return true;
        } catch (DuplicateKeyException alreadyReserved) {
            return false;
        }
    }

    @Override
    public OperatorConversationReturnRecord complete(String keyHash,
                                                     OperatorConversationReturnRecord completed) {
        Query query = Query.query(Criteria.where("_id").is(keyHash)
                .and("state").is(OperatorConversationReturnRecord.State.RESERVED.name()));
        Update update = new Update()
                .set("state", completed.state().name())
                .set("outcome", completed.outcome() == null ? null : completed.outcome().name())
                .set("ownership", completed.ownership())
                .set("resumeStatus", completed.resumeStatus())
                .set("resumeId", completed.resumeId())
                .set("resultingVersion", completed.resultingVersion())
                .set("proactiveStatus", completed.proactiveStatus())
                .set("proactiveDelivered", completed.proactiveDelivered())
                .set("updatedAt", completed.updatedAt());
        OperatorConversationReturnDocument saved = template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true),
                OperatorConversationReturnDocument.class, COLLECTION);
        if (saved == null) {
            throw new IllegalStateException("return idempotency reservation changed unexpectedly");
        }
        return toRecord(saved);
    }

    private static OperatorConversationReturnDocument toDocument(OperatorConversationReturnRecord record) {
        OperatorConversationReturnDocument document = new OperatorConversationReturnDocument();
        document.setId(record.keyHash());
        document.setActorId(record.actorId());
        document.setContactId(record.contactId());
        document.setConversationId(record.conversationId());
        document.setAction(record.action());
        document.setExpectedVersion(record.expectedVersion());
        document.setState(record.state().name());
        document.setOutcome(record.outcome() == null ? null : record.outcome().name());
        document.setOwnership(record.ownership());
        document.setResumeStatus(record.resumeStatus());
        document.setResumeId(record.resumeId());
        document.setResultingVersion(record.resultingVersion());
        document.setProactiveStatus(record.proactiveStatus());
        document.setProactiveDelivered(record.proactiveDelivered());
        document.setCreatedAt(record.createdAt());
        document.setUpdatedAt(record.updatedAt());
        return document;
    }

    private static OperatorConversationReturnRecord toRecord(OperatorConversationReturnDocument document) {
        return new OperatorConversationReturnRecord(document.getId(), document.getActorId(),
                document.getContactId(), document.getConversationId(), document.getAction(),
                document.getExpectedVersion(),
                OperatorConversationReturnRecord.State.valueOf(document.getState()),
                document.getOutcome() == null ? null
                        : OperatorConversationReturnRecord.Outcome.valueOf(document.getOutcome()),
                document.getOwnership(), document.getResumeStatus(), document.getResumeId(),
                document.getResultingVersion(), document.getProactiveStatus(),
                document.isProactiveDelivered(), document.getCreatedAt(), document.getUpdatedAt());
    }
}
