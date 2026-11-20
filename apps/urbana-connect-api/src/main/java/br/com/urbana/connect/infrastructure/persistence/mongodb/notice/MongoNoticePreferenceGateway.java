package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import br.com.urbana.connect.domain.notice.model.NoticePreference;
import br.com.urbana.connect.domain.notice.model.NoticePreferenceStatus;
import br.com.urbana.connect.domain.notice.port.out.NoticePreferenceGateway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Optional;

public final class MongoNoticePreferenceGateway implements NoticePreferenceGateway {
    private final SpringDataNoticePreferenceRepository repository;
    private final MongoTemplate template;

    public MongoNoticePreferenceGateway(SpringDataNoticePreferenceRepository repository,
                                        MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public Optional<NoticePreference> find(String contactId, String contractingUnitId) {
        return repository.findById(NoticePreference.idFor(contactId, contractingUnitId))
                .map(this::toDomain);
    }

    @Override
    public NoticePreference offerIfAbsent(NoticePreference offer) {
        try {
            return toDomain(repository.insert(toDocument(offer)));
        } catch (DuplicateKeyException duplicate) {
            return repository.findById(offer.id())
                    .map(this::toDomain)
                    .orElseThrow(() -> new IllegalStateException(
                            "notice preference exists without its deterministic id", duplicate));
        }
    }

    @Override
    public Optional<NoticePreference> applyChoice(String id, long expectedVersion,
                                                  NoticePreference decision, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id).and("version").is(expectedVersion));
        Update update = new Update()
                .set("status", decision.status().name())
                .set("choiceMessageId", decision.choiceMessageId())
                .set("choiceEventId", decision.choiceEventId())
                .set("choiceTextExact", decision.choiceTextExact())
                .set("decidedAt", decision.decidedAt() == null ? now : decision.decidedAt())
                .set("version", decision.version())
                .set("updatedAt", now);
        return Optional.ofNullable(template.findAndModify(query, update,
                        FindAndModifyOptions.options().returnNew(true), NoticePreferenceDocument.class))
                .map(this::toDomain);
    }

    private NoticePreferenceDocument toDocument(NoticePreference preference) {
        NoticePreferenceDocument document = new NoticePreferenceDocument();
        document.setId(preference.id());
        document.setContactId(preference.contactId());
        document.setContractingUnitId(preference.contractingUnitId());
        document.setConversationId(preference.conversationId());
        document.setTermsPresentationId(preference.termsPresentationId());
        document.setStatus(preference.status().name());
        document.setOfferedAt(preference.offeredAt());
        document.setOfferMessageId(preference.offerMessageId());
        document.setChoiceMessageId(preference.choiceMessageId());
        document.setChoiceEventId(preference.choiceEventId());
        document.setChoiceTextExact(preference.choiceTextExact());
        document.setDecidedAt(preference.decidedAt());
        document.setVersion(preference.version());
        return document;
    }

    private NoticePreference toDomain(NoticePreferenceDocument document) {
        return new NoticePreference(document.getId(), document.getContactId(),
                document.getContractingUnitId(), document.getConversationId(),
                document.getTermsPresentationId(),
                NoticePreferenceStatus.valueOf(document.getStatus()), document.getOfferedAt(),
                document.getOfferMessageId(), document.getChoiceMessageId(),
                document.getChoiceEventId(), document.getChoiceTextExact(),
                document.getDecidedAt(), document.getVersion());
    }
}
