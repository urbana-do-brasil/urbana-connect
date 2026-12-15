package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Optional;

public final class MongoHandoffConfirmationGateway implements HandoffConfirmationGateway {
    private final SpringDataHandoffConfirmationRepository repository;
    private final MongoTemplate template;

    public MongoHandoffConfirmationGateway(SpringDataHandoffConfirmationRepository repository,
                                           MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public Optional<HandoffConfirmation> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public HandoffConfirmation createIfAbsent(HandoffConfirmation confirmation) {
        Optional<HandoffConfirmation> existing = findById(confirmation.id());
        if (existing.isPresent()) {
            return existing.orElseThrow();
        }
        try {
            return toDomain(repository.insert(toDocument(confirmation)));
        } catch (DuplicateKeyException race) {
            return findById(confirmation.id()).orElseThrow(() -> race);
        }
    }

    @Override
    public Optional<HandoffConfirmation> claimIfPending(String id, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("sentAt").is(null)
                .and("claimedAt").is(null));
        Update update = new Update()
                .set("claimedAt", now)
                .set("updatedAt", now);
        HandoffConfirmationDocument changed = template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), HandoffConfirmationDocument.class);
        return Optional.ofNullable(changed).map(this::toDomain);
    }

    @Override
    public Optional<HandoffConfirmation> markSentIfClaimed(String id, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("sentAt").is(null)
                .and("claimedAt").ne(null));
        Update update = new Update()
                .set("sentAt", now)
                .set("updatedAt", now)
                .set("lastAttemptAt", now)
                .inc("attempts", 1)
                .unset("claimedAt");
        HandoffConfirmationDocument changed = template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), HandoffConfirmationDocument.class);
        if (changed != null) {
            return Optional.of(toDomain(changed));
        }
        return findById(id).filter(HandoffConfirmation::delivered);
    }

    @Override
    public Optional<HandoffConfirmation> markAttemptFailedIfClaimed(String id, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("sentAt").is(null)
                .and("claimedAt").ne(null));
        Update update = new Update()
                .set("updatedAt", now)
                .set("lastAttemptAt", now)
                .inc("attempts", 1)
                .unset("claimedAt");
        HandoffConfirmationDocument changed = template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), HandoffConfirmationDocument.class);
        return Optional.ofNullable(changed).map(this::toDomain);
    }

    private HandoffConfirmationDocument toDocument(HandoffConfirmation value) {
        HandoffConfirmationDocument document = new HandoffConfirmationDocument();
        document.setId(value.id());
        document.setHandoffId(value.handoffId());
        document.setConversationId(value.conversationId());
        document.setContactId(value.contactId());
        document.setText(value.text());
        document.setCreatedAt(value.createdAt());
        document.setUpdatedAt(value.updatedAt());
        document.setSentAt(value.sentAt());
        document.setAttempts(value.attempts());
        document.setLastAttemptAt(value.lastAttemptAt());
        document.setClaimedAt(value.claimedAt());
        return document;
    }

    private HandoffConfirmation toDomain(HandoffConfirmationDocument document) {
        return new HandoffConfirmation(document.getId(), document.getHandoffId(),
                document.getConversationId(), document.getContactId(), document.getText(),
                document.getCreatedAt(), document.getUpdatedAt(), document.getSentAt(),
                document.getAttempts(), document.getLastAttemptAt(), document.getClaimedAt());
    }
}
