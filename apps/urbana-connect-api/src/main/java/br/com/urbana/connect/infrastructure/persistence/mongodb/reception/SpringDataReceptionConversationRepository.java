package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.ReceptionMode;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface SpringDataReceptionConversationRepository extends MongoRepository<ReceptionConversationDocument, String> {
    Optional<ReceptionConversationDocument> findByContactId(String contactId);

    List<ReceptionConversationDocument> findByModeOrderByUpdatedAtAsc(ReceptionMode mode);
}
