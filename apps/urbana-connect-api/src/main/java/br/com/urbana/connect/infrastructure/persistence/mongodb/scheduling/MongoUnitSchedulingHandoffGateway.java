package br.com.urbana.connect.infrastructure.persistence.mongodb.scheduling;

import br.com.urbana.connect.domain.scheduling.model.UnitSchedulingHandoff;
import br.com.urbana.connect.domain.scheduling.port.out.UnitSchedulingHandoffGateway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public final class MongoUnitSchedulingHandoffGateway implements UnitSchedulingHandoffGateway {
    private final SpringDataUnitSchedulingHandoffRepository repository;
    private final MongoTemplate template;

    public MongoUnitSchedulingHandoffGateway(SpringDataUnitSchedulingHandoffRepository repository,
                                             MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public InsertResult insertIfAbsent(UnitSchedulingHandoff handoff) {
        try {
            return new InsertResult(toDomain(repository.insert(toDocument(handoff))), true);
        } catch (DuplicateKeyException duplicate) {
            UnitSchedulingHandoff existing = repository.findByBriefingRevisionKey(handoff.briefingRevisionKey())
                    .map(this::toDomain)
                    .orElseThrow(() -> new IllegalStateException(
                            "scheduling handoff exists without its briefing revision key", duplicate));
            return new InsertResult(existing, false);
        }
    }

    @Override
    public Optional<UnitSchedulingHandoff> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<UnitSchedulingHandoff> findByBriefingRevision(String briefingId, long briefingRevision) {
        return repository.findByBriefingRevisionKey(briefingId + ":" + briefingRevision).map(this::toDomain);
    }

    @Override
    public List<UnitSchedulingHandoff> findByArchitectId(String architectId) {
        return repository.findByArchitectIdOrderByQueuedAtAscIdAsc(architectId).stream()
                .map(this::toDomain).toList();
    }

    @Override
    public List<UnitSchedulingHandoff> findByContactId(String contactId) {
        if (contactId == null || contactId.isBlank()) {
            return List.of();
        }
        return repository.findByContactIdOrderByQueuedAtAscIdAsc(contactId).stream()
                .map(this::toDomain).toList();
    }

    @Override
    public List<UnitSchedulingHandoff> findQueued() {
        return repository.findByStatusOrderByQueuedAtAscIdAsc(UnitSchedulingHandoff.QUEUED).stream()
                .map(this::toDomain).toList();
    }

    @Override
    public List<UnitSchedulingHandoff> findSent() {
        return repository.findByStatusOrderBySentAtAscIdAsc(UnitSchedulingHandoff.SENT).stream()
                .map(this::toDomain).toList();
    }

    @Override
    public Optional<UnitSchedulingHandoff> markHandoffAccepted(String id, long expectedVersion,
                                                               Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(UnitSchedulingHandoff.QUEUED)
                .and("version").is(expectedVersion));
        Update update = new Update()
                .set("status", UnitSchedulingHandoff.HANDOFF_READY)
                .set("sentAt", now)
                .set("handoffReadyAt", now)
                .set("deliveryBlockedReason", null)
                .set("lastAttemptAt", now)
                .set("updatedAt", now)
                .inc("deliveryAttempts", 1)
                .inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), UnitSchedulingHandoffDocument.class))
                .map(this::toDomain);
    }

    @Override
    public Optional<UnitSchedulingHandoff> markSent(String id, long expectedVersion, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(UnitSchedulingHandoff.QUEUED)
                .and("version").is(expectedVersion));
        Update update = new Update()
                .set("status", UnitSchedulingHandoff.SENT)
                .set("sentAt", now)
                .set("handoffReadyAt", null)
                .set("deliveryBlockedReason", null)
                .set("lastAttemptAt", now)
                .set("updatedAt", now)
                .inc("deliveryAttempts", 1)
                .inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), UnitSchedulingHandoffDocument.class))
                .map(this::toDomain);
    }

    @Override
    public Optional<UnitSchedulingHandoff> markHandoffReady(String id, long expectedVersion, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(UnitSchedulingHandoff.SENT)
                .and("version").is(expectedVersion));
        Update update = new Update()
                .set("status", UnitSchedulingHandoff.HANDOFF_READY)
                .set("handoffReadyAt", now)
                .set("updatedAt", now)
                .inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), UnitSchedulingHandoffDocument.class))
                .map(this::toDomain);
    }

    @Override
    public Optional<UnitSchedulingHandoff> recordBlocked(String id, long expectedVersion, String reason,
                                                         Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and("status").is(UnitSchedulingHandoff.QUEUED)
                .and("version").is(expectedVersion));
        Update update = new Update()
                .set("deliveryBlockedReason", reason)
                .set("lastAttemptAt", now)
                .set("updatedAt", now)
                .inc("deliveryAttempts", 1)
                .inc("version", 1);
        return Optional.ofNullable(template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), UnitSchedulingHandoffDocument.class))
                .map(this::toDomain);
    }

    private UnitSchedulingHandoffDocument toDocument(UnitSchedulingHandoff handoff) {
        UnitSchedulingHandoffDocument document = new UnitSchedulingHandoffDocument();
        document.setId(handoff.id());
        document.setBriefingRevisionKey(handoff.briefingRevisionKey());
        document.setBriefingId(handoff.briefingId());
        document.setBriefingRevision(handoff.briefingRevision());
        document.setChargeId(handoff.chargeId());
        document.setContractingUnitId(handoff.contractingUnitId());
        document.setConversationId(handoff.conversationId());
        document.setContactId(handoff.contactId());
        document.setArchitectId(handoff.architectId());
        document.setServiceType(handoff.serviceType());
        document.setServiceName(handoff.serviceName());
        document.setEnvironmentName(handoff.environmentName());
        document.setBookingUrl(handoff.bookingUrl());
        document.setStatus(handoff.status());
        document.setQueuedAt(handoff.queuedAt());
        document.setSentAt(handoff.sentAt());
        document.setHandoffReadyAt(handoff.handoffReadyAt());
        document.setDeliveryBlockedReason(handoff.deliveryBlockedReason());
        document.setLastAttemptAt(handoff.lastAttemptAt());
        document.setDeliveryAttempts(handoff.deliveryAttempts());
        document.setCreatedAt(handoff.createdAt());
        document.setUpdatedAt(handoff.updatedAt());
        document.setVersion(handoff.version());
        return document;
    }

    private UnitSchedulingHandoff toDomain(UnitSchedulingHandoffDocument document) {
        return new UnitSchedulingHandoff(document.getId(), document.getBriefingId(),
                document.getBriefingRevision(), document.getChargeId(), document.getContractingUnitId(),
                document.getConversationId(), document.getContactId(), document.getArchitectId(),
                document.getServiceType(), document.getServiceName(), document.getEnvironmentName(),
                document.getBookingUrl(), document.getStatus(), document.getQueuedAt(),
                document.getSentAt(), document.getHandoffReadyAt(), document.getDeliveryBlockedReason(),
                document.getLastAttemptAt(), document.getDeliveryAttempts(), document.getCreatedAt(),
                document.getUpdatedAt(), document.getVersion());
    }
}
