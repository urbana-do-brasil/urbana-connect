package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataBriefingAttachmentRepository
        extends MongoRepository<BriefingAttachmentDocument, String> {
    java.util.List<BriefingAttachmentDocument> findByBriefingIdOrderByCreatedAtAsc(String briefingId);

    java.util.Optional<BriefingAttachmentDocument> findByIdAndBriefingId(String id, String briefingId);

    long countByBriefingIdAndKind(String briefingId, BriefingAttachmentKind kind);

    long countByBriefingIdAndQuestionId(String briefingId, String questionId);
}
