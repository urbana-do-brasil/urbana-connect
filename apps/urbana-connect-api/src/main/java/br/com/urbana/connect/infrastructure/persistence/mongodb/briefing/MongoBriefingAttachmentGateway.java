package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;

import java.util.List;
import java.util.Optional;

public final class MongoBriefingAttachmentGateway implements BriefingAttachmentGateway {
    private final SpringDataBriefingAttachmentRepository repository;

    public MongoBriefingAttachmentGateway(SpringDataBriefingAttachmentRepository repository) {
        this.repository = repository;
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

    private BriefingAttachmentDocument toDocument(BriefingAttachment attachment) {
        BriefingAttachmentDocument document = new BriefingAttachmentDocument();
        document.setId(attachment.id());
        document.setBriefingId(attachment.briefingId());
        document.setKind(attachment.kind());
        document.setStorageKey(attachment.storageKey());
        document.setContentType(attachment.contentType());
        document.setSizeBytes(attachment.sizeBytes());
        document.setCreatedAt(attachment.createdAt());
        return document;
    }

    private BriefingAttachment toDomain(BriefingAttachmentDocument document) {
        return new BriefingAttachment(document.getId(), document.getBriefingId(), document.getKind(),
                document.getStorageKey(), document.getContentType(), document.getSizeBytes(),
                document.getCreatedAt());
    }
}
