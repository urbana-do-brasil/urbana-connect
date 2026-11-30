package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public final class MongoBriefingRetentionGateway implements BriefingRetentionGateway {
    private final SpringDataBriefingRetentionRepository repository;
    private final MongoTemplate template;

    public MongoBriefingRetentionGateway(SpringDataBriefingRetentionRepository repository,
                                         MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public Optional<BriefingRetention> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<BriefingRetention> findByBriefingId(String briefingId) {
        return repository.findByBriefingId(briefingId).map(this::toDomain);
    }

    @Override
    public Optional<BriefingRetention> findByContractingUnitId(String contractingUnitId) {
        return repository.findByContractingUnitId(contractingUnitId).map(this::toDomain);
    }

    @Override
    public List<BriefingRetention> findAll() {
        return repository.findAllByOrderByUpdatedAtDesc().stream().map(this::toDomain).toList();
    }

    @Override
    public BriefingRetention create(BriefingRetention retention) {
        return toDomain(repository.save(toDocument(retention)));
    }

    @Override
    public Optional<BriefingRetention> update(BriefingRetention retention, long expectedVersion) {
        Criteria version = expectedVersion == 0
                ? new Criteria().orOperator(Criteria.where("version").is(0),
                        Criteria.where("version").exists(false))
                : Criteria.where("version").is(expectedVersion);
        Query query = Query.query(Criteria.where("_id").is(retention.id()).andOperator(version));
        Update update = new Update()
                .set("status", retention.status())
                .set("retentionBasis", retention.retentionBasis())
                .set("deliveryDate", dateText(retention.deliveryDate()))
                .set("supportEndsOn", dateText(retention.supportEndsOn()))
                .set("deliveryRegisteredBy", retention.deliveryRegisteredBy())
                .set("deliveryRegisteredAt", retention.deliveryRegisteredAt())
                .set("cancellationStatus", retention.cancellation().status())
                .set("cancellationReason", retention.cancellation().reason())
                .set("cancellationRequestedBy", retention.cancellation().requestedBy())
                .set("cancellationRequestedAt", retention.cancellation().requestedAt())
                .set("cancellationDecisionReason", retention.cancellation().decisionReason())
                .set("cancellationDecidedBy", retention.cancellation().decidedBy())
                .set("cancellationDecidedAt", retention.cancellation().decidedAt())
                .set("holdActive", retention.hold().active())
                .set("holdReason", retention.hold().reason())
                .set("holdPlacedBy", retention.hold().placedBy())
                .set("holdPlacedAt", retention.hold().placedAt())
                .set("holdReleasedBy", retention.hold().releasedBy())
                .set("holdReleasedAt", retention.hold().releasedAt())
                .set("disposalStartedBy", retention.disposal().startedBy())
                .set("disposalStartedAt", retention.disposal().startedAt())
                .set("disposalReason", retention.disposal().reason())
                .set("disposedBy", retention.disposal().disposedBy())
                .set("disposedAt", retention.disposal().disposedAt())
                .set("lastFailure", retention.disposal().lastFailure())
                .set("purgedAttachments", retention.disposal().purgedAttachments())
                .set("purgedFiles", retention.disposal().purgedFiles())
                .set("updatedAt", retention.updatedAt())
                .set("version", retention.version());
        return Optional.ofNullable(template.findAndModify(query, update,
                        FindAndModifyOptions.options().returnNew(true),
                        BriefingRetentionDocument.class))
                .map(this::toDomain);
    }

    private BriefingRetentionDocument toDocument(BriefingRetention retention) {
        BriefingRetentionDocument document = new BriefingRetentionDocument();
        document.setId(retention.id());
        document.setBriefingId(retention.briefingId());
        document.setChargeId(retention.chargeId());
        document.setContractingUnitId(retention.contractingUnitId());
        document.setStatus(retention.status());
        document.setRetentionBasis(retention.retentionBasis());
        document.setDeliveryDate(dateText(retention.deliveryDate()));
        document.setSupportEndsOn(dateText(retention.supportEndsOn()));
        document.setDeliveryRegisteredBy(retention.deliveryRegisteredBy());
        document.setDeliveryRegisteredAt(retention.deliveryRegisteredAt());
        document.setCancellationStatus(retention.cancellation().status());
        document.setCancellationReason(retention.cancellation().reason());
        document.setCancellationRequestedBy(retention.cancellation().requestedBy());
        document.setCancellationRequestedAt(retention.cancellation().requestedAt());
        document.setCancellationDecisionReason(retention.cancellation().decisionReason());
        document.setCancellationDecidedBy(retention.cancellation().decidedBy());
        document.setCancellationDecidedAt(retention.cancellation().decidedAt());
        document.setHoldActive(retention.hold().active());
        document.setHoldReason(retention.hold().reason());
        document.setHoldPlacedBy(retention.hold().placedBy());
        document.setHoldPlacedAt(retention.hold().placedAt());
        document.setHoldReleasedBy(retention.hold().releasedBy());
        document.setHoldReleasedAt(retention.hold().releasedAt());
        document.setDisposalStartedBy(retention.disposal().startedBy());
        document.setDisposalStartedAt(retention.disposal().startedAt());
        document.setDisposalReason(retention.disposal().reason());
        document.setDisposedBy(retention.disposal().disposedBy());
        document.setDisposedAt(retention.disposal().disposedAt());
        document.setLastFailure(retention.disposal().lastFailure());
        document.setPurgedAttachments(retention.disposal().purgedAttachments());
        document.setPurgedFiles(retention.disposal().purgedFiles());
        document.setCreatedAt(retention.createdAt());
        document.setUpdatedAt(retention.updatedAt());
        document.setVersion(retention.version());
        return document;
    }

    private BriefingRetention toDomain(BriefingRetentionDocument document) {
        String cancellationStatus = document.getCancellationStatus() == null
                ? BriefingRetention.CANCELLATION_NONE : document.getCancellationStatus();
        return new BriefingRetention(document.getId(), document.getBriefingId(),
                document.getChargeId(), document.getContractingUnitId(), document.getStatus(),
                document.getRetentionBasis(), date(document.getDeliveryDate()),
                date(document.getSupportEndsOn()), document.getDeliveryRegisteredBy(),
                document.getDeliveryRegisteredAt(),
                new BriefingRetention.Cancellation(cancellationStatus,
                        document.getCancellationReason(), document.getCancellationRequestedBy(),
                        document.getCancellationRequestedAt(),
                        document.getCancellationDecisionReason(),
                        document.getCancellationDecidedBy(), document.getCancellationDecidedAt()),
                new BriefingRetention.Hold(document.isHoldActive(), document.getHoldReason(),
                        document.getHoldPlacedBy(), document.getHoldPlacedAt(),
                        document.getHoldReleasedBy(), document.getHoldReleasedAt()),
                new BriefingRetention.Disposal(document.getDisposalStartedBy(),
                        document.getDisposalStartedAt(), document.getDisposalReason(),
                        document.getDisposedBy(), document.getDisposedAt(), document.getLastFailure(),
                        document.getPurgedAttachments(), document.getPurgedFiles()),
                document.getCreatedAt(), document.getUpdatedAt(), document.getVersion());
    }

    private static String dateText(LocalDate date) {
        return date == null ? null : date.toString();
    }

    private static LocalDate date(String value) {
        return value == null || value.isBlank() ? null : LocalDate.parse(value);
    }
}
