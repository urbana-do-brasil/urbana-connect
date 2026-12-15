package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HandoffConfirmation;
import br.com.urbana.connect.domain.reception.port.out.HandoffConfirmationGateway;
import org.springframework.dao.DuplicateKeyException;

import java.util.Optional;

public final class MongoHandoffConfirmationGateway implements HandoffConfirmationGateway {
    private final SpringDataHandoffConfirmationRepository repository;

    public MongoHandoffConfirmationGateway(SpringDataHandoffConfirmationRepository repository) {
        this.repository = repository;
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
    public HandoffConfirmation save(HandoffConfirmation confirmation) {
        return toDomain(repository.save(toDocument(confirmation)));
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
        return document;
    }

    private HandoffConfirmation toDomain(HandoffConfirmationDocument document) {
        return new HandoffConfirmation(document.getId(), document.getHandoffId(),
                document.getConversationId(), document.getContactId(), document.getText(),
                document.getCreatedAt(), document.getUpdatedAt(), document.getSentAt(),
                document.getAttempts(), document.getLastAttemptAt());
    }
}
