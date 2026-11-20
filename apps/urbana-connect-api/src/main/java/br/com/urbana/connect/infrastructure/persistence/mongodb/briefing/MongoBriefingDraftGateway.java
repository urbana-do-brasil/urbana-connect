package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;

import java.util.Optional;

public final class MongoBriefingDraftGateway implements BriefingDraftGateway {
    private final SpringDataBriefingDraftRepository repository;

    public MongoBriefingDraftGateway(SpringDataBriefingDraftRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<BriefingDraft> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<BriefingDraft> findByContractingUnitId(String contractingUnitId) {
        return repository.findByContractingUnitId(contractingUnitId).map(this::toDomain);
    }

    @Override
    public BriefingDraft save(BriefingDraft draft) {
        return toDomain(repository.save(toDocument(draft)));
    }

    private BriefingDraftDocument toDocument(BriefingDraft draft) {
        BriefingDraftDocument document = new BriefingDraftDocument();
        document.setId(draft.id());
        document.setChargeId(draft.chargeId());
        document.setContractingUnitId(draft.contractingUnitId());
        document.setConversationId(draft.conversationId());
        document.setContactId(draft.contactId());
        document.setServiceType(draft.serviceType());
        document.setArchitectId(draft.architectId());
        document.setEnvironmentName(draft.environmentName());
        document.setWidthMeters(draft.widthMeters());
        document.setLengthMeters(draft.lengthMeters());
        document.setCeilingMeters(draft.ceilingMeters());
        document.setNotes(draft.notes());
        document.setStatus(draft.status());
        document.setCreatedAt(draft.createdAt());
        document.setUpdatedAt(draft.updatedAt());
        document.setVersion(draft.version());
        return document;
    }

    private BriefingDraft toDomain(BriefingDraftDocument document) {
        return new BriefingDraft(document.getId(), document.getChargeId(), document.getContractingUnitId(),
                document.getConversationId(), document.getContactId(), document.getServiceType(),
                document.getArchitectId(), document.getEnvironmentName(), document.getWidthMeters(),
                document.getLengthMeters(), document.getCeilingMeters(), document.getNotes(),
                document.getStatus(), document.getCreatedAt(), document.getUpdatedAt(), document.getVersion());
    }
}
