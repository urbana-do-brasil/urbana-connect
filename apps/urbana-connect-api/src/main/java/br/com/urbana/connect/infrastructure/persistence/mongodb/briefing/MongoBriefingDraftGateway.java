package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.PhotoPublication;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class MongoBriefingDraftGateway implements BriefingDraftGateway {
    private final SpringDataBriefingDraftRepository repository;
    private final MongoTemplate template;

    public MongoBriefingDraftGateway(SpringDataBriefingDraftRepository repository,
                                     MongoTemplate template) {
        this.repository = repository;
        this.template = template;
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
    public List<BriefingDraft> findAwaitingReviewByArchitectId(String architectId) {
        Query query = Query.query(Criteria.where("status").is(BriefingDraft.AWAITING_REVIEW)
                .and("architectId").is(architectId));
        query.with(Sort.by(Sort.Direction.ASC, "submittedAt"));
        return template.find(query, BriefingDraftDocument.class).stream().map(this::toDomain).toList();
    }

    @Override
    public Optional<BriefingDraft> decidePublication(String id, long expectedVersion, PhotoPublication choice) {
        Query query = Query.query(Criteria.where("_id").is(id).and("version").is(expectedVersion));
        Update update = new Update().set("photoPublication", choice)
                .set("updatedAt", choice.decidedAt()).inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), BriefingDraftDocument.class))
                .map(this::toDomain);
    }

    @Override
    public BriefingDraft create(BriefingDraft draft) {
        return toDomain(repository.save(toDocument(draft)));
    }

    @Override
    public Optional<BriefingDraft> updateContent(String id, long expectedVersion, String environmentName,
                                                 BigDecimal widthMeters, BigDecimal lengthMeters,
                                                 BigDecimal ceilingMeters, String notes,
                                                 Map<String, List<String>> answers, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(BriefingDraft.DRAFT)
                .and("version").is(expectedVersion));
        Update update = new Update()
                .set("environmentName", environmentName)
                .set("widthMeters", widthMeters)
                .set("lengthMeters", lengthMeters)
                .set("ceilingMeters", ceilingMeters)
                .set("notes", notes)
                .set("answers", answers)
                .set("updatedAt", now)
                .inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), BriefingDraftDocument.class))
                .map(this::toDomain);
    }

    @Override
    public Optional<BriefingDraft> updateCorrectionContent(String id, long expectedVersion,
                                                           String environmentName, BigDecimal widthMeters,
                                                           BigDecimal lengthMeters,
                                                           BigDecimal ceilingMeters, String notes,
                                                           Map<String, List<String>> answers,
                                                           Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(BriefingDraft.CHANGES_REQUESTED)
                .and("version").is(expectedVersion));
        Update update = new Update()
                .set("environmentName", environmentName)
                .set("widthMeters", widthMeters)
                .set("lengthMeters", lengthMeters)
                .set("ceilingMeters", ceilingMeters)
                .set("notes", notes)
                .set("answers", answers)
                .set("updatedAt", now)
                .inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), BriefingDraftDocument.class))
                .map(this::toDomain);
    }

    @Override
    public Optional<BriefingDraft> submitForReview(String id, long expectedVersion, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(BriefingDraft.DRAFT)
                .and("version").is(expectedVersion));
        Update update = new Update()
                .set("status", BriefingDraft.AWAITING_REVIEW)
                .set("submittedAt", now)
                .set("reviewedAt", null)
                .set("reviewedBy", null)
                .set("missingItems", List.of())
                .set("correctionFields", List.of())
                .set("correctionQuestionIds", List.of())
                .set("updatedAt", now)
                .inc("version", 1)
                .inc("revision", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), BriefingDraftDocument.class))
                .map(this::toDomain);
    }

    @Override
    public Optional<BriefingDraft> resubmitForReview(String id, long expectedVersion, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(BriefingDraft.CHANGES_REQUESTED)
                .and("version").is(expectedVersion));
        Update update = new Update()
                .set("status", BriefingDraft.AWAITING_REVIEW)
                .set("submittedAt", now)
                .set("reviewedAt", null)
                .set("reviewedBy", null)
                .set("missingItems", List.of())
                .set("correctionFields", List.of())
                .set("correctionQuestionIds", List.of())
                .set("updatedAt", now)
                .inc("version", 1)
                .inc("revision", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), BriefingDraftDocument.class))
                .map(this::toDomain);
    }

    @Override
    public Optional<BriefingDraft> recordReview(String id, String decision, String reviewerId,
                                                List<String> missingItems, List<String> correctionFields,
                                                List<String> correctionQuestionIds, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(BriefingDraft.AWAITING_REVIEW));
        Update update = new Update()
                .set("status", decision)
                .set("reviewedAt", now)
                .set("reviewedBy", reviewerId)
                .set("missingItems", missingItems == null ? List.of() : List.copyOf(missingItems))
                .set("correctionFields",
                        correctionFields == null ? List.of() : List.copyOf(correctionFields))
                .set("correctionQuestionIds",
                        correctionQuestionIds == null ? List.of() : List.copyOf(correctionQuestionIds))
                .set("updatedAt", now)
                .inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), BriefingDraftDocument.class))
                .map(this::toDomain);
    }

    @Override
    public void deleteById(String id) {
        template.remove(Query.query(Criteria.where("_id").is(id)), BriefingDraftDocument.class);
    }

    private BriefingDraftDocument toDocument(BriefingDraft draft) {
        BriefingDraftDocument document = new BriefingDraftDocument();
        document.setId(draft.id());
        document.setChargeId(draft.chargeId());
        document.setContractingUnitId(draft.contractingUnitId());
        document.setConversationId(draft.conversationId());
        document.setContactId(draft.contactId());
        document.setServiceType(draft.serviceType());
        document.setFormVersion(draft.formVersion());
        document.setArchitectId(draft.architectId());
        document.setEnvironmentName(draft.environmentName());
        document.setWidthMeters(draft.widthMeters());
        document.setLengthMeters(draft.lengthMeters());
        document.setCeilingMeters(draft.ceilingMeters());
        document.setNotes(draft.notes());
        document.setAnswers(draft.answers());
        document.setStatus(draft.status());
        document.setSubmittedAt(draft.submittedAt());
        document.setReviewedAt(draft.reviewedAt());
        document.setReviewedBy(draft.reviewedBy());
        document.setMissingItems(draft.missingItems());
        document.setCorrectionFields(draft.correctionFields());
        document.setCorrectionQuestionIds(draft.correctionQuestionIds());
        document.setRevision(draft.revision());
        document.setCreatedAt(draft.createdAt());
        document.setUpdatedAt(draft.updatedAt());
        document.setVersion(draft.version());
        document.setPhotoPublication(draft.photoPublication());
        return document;
    }

    private BriefingDraft toDomain(BriefingDraftDocument document) {
        return new BriefingDraft(document.getId(), document.getChargeId(), document.getContractingUnitId(),
                document.getConversationId(), document.getContactId(), document.getServiceType(),
                document.getFormVersion(), document.getArchitectId(), document.getEnvironmentName(),
                document.getWidthMeters(), document.getLengthMeters(), document.getCeilingMeters(),
                document.getNotes(),
                document.getAnswers() == null ? Map.of() : document.getAnswers(),
                document.getStatus(), document.getSubmittedAt(), document.getReviewedAt(),
                document.getReviewedBy(),
                document.getMissingItems() == null ? List.of() : document.getMissingItems(),
                document.getCorrectionFields() == null ? List.of() : document.getCorrectionFields(),
                document.getCorrectionQuestionIds() == null ? List.of()
                        : document.getCorrectionQuestionIds(),
                document.getRevision(), document.getCreatedAt(), document.getUpdatedAt(),
                document.getVersion(), document.getPhotoPublication());
    }
}
