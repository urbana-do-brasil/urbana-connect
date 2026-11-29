package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.List;
import java.util.Optional;

public final class MongoBriefingAttachmentGateway implements BriefingAttachmentGateway {
    private final SpringDataBriefingAttachmentRepository repository;
    private final MongoTemplate template;

    public MongoBriefingAttachmentGateway(SpringDataBriefingAttachmentRepository repository,
                                          MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public BriefingAttachment save(BriefingAttachment attachment) {
        return toDomain(repository.save(toDocument(attachment)));
    }

    @Override
    public Optional<BriefingAttachment> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<BriefingAttachment> findByIdAndBriefingId(String id, String briefingId) {
        return repository.findByIdAndBriefingId(id, briefingId).map(this::toDomain);
    }

    @Override
    public List<BriefingAttachment> findByBriefingId(String briefingId) {
        return repository.findByBriefingIdOrderByCreatedAtAsc(briefingId).stream().map(this::toDomain).toList();
    }

    @Override
    public long countByBriefingIdAndKind(String briefingId, String kind) {
        return repository.countByBriefingIdAndKind(briefingId, BriefingAttachmentKind.valueOf(kind));
    }

    @Override
    public long countByBriefingIdAndQuestionId(String briefingId, String questionId) {
        return repository.countByBriefingIdAndQuestionId(briefingId, questionId);
    }

    @Override
    public Optional<BriefingAttachment> replace(String id, long expectedVersion,
                                                String expectedStorageKey,
                                                BriefingAttachment replacement) {
        Criteria version = expectedVersion == 0
                ? new Criteria().orOperator(Criteria.where("version").is(0),
                        Criteria.where("version").exists(false))
                : Criteria.where("version").is(expectedVersion);
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("briefingId").is(replacement.briefingId())
                .and("kind").is(replacement.kind())
                .and("storageKey").is(expectedStorageKey)
                .andOperator(version));
        Update update = new Update()
                .set("storageKey", replacement.storageKey())
                .set("contentType", replacement.contentType())
                .set("sizeBytes", replacement.sizeBytes())
                .set("createdAt", replacement.createdAt())
                .addToSet("supersededStorageKeys", expectedStorageKey)
                .inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), BriefingAttachmentDocument.class))
                .map(this::toDomain);
    }

    @Override
    public boolean deleteByIdAndBriefingId(String id, String briefingId) {
        Query query = Query.query(Criteria.where("_id").is(id).and("briefingId").is(briefingId));
        return template.remove(query, BriefingAttachmentDocument.class).getDeletedCount() > 0;
    }

    private BriefingAttachmentDocument toDocument(BriefingAttachment attachment) {
        BriefingAttachmentDocument document = new BriefingAttachmentDocument();
        document.setId(attachment.id());
        document.setBriefingId(attachment.briefingId());
        document.setKind(attachment.kind());
        document.setQuestionId(attachment.questionId());
        document.setStorageKey(attachment.storageKey());
        document.setContentType(attachment.contentType());
        document.setSizeBytes(attachment.sizeBytes());
        document.setCreatedAt(attachment.createdAt());
        document.setVersion(attachment.version());
        document.setSupersededStorageKeys(attachment.supersededStorageKeys());
        return document;
    }

    private BriefingAttachment toDomain(BriefingAttachmentDocument document) {
        return new BriefingAttachment(document.getId(), document.getBriefingId(), document.getKind(),
                document.getStorageKey(), document.getContentType(), document.getSizeBytes(),
                document.getCreatedAt(), document.getVersion(), document.getQuestionId(),
                document.getSupersededStorageKeys() == null ? List.of()
                        : document.getSupersededStorageKeys());
    }
}
