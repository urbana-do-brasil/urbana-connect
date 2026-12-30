package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import br.com.urbana.connect.domain.notice.model.NoticeKind;
import br.com.urbana.connect.domain.notice.model.NoticeStatus;
import br.com.urbana.connect.domain.notice.model.OperationalNotice;
import br.com.urbana.connect.domain.notice.port.out.OperationalNoticeGateway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public final class MongoOperationalNoticeGateway implements OperationalNoticeGateway {
    private static final String STATUS = "status";
    private static final String CLAIM_ID = "claimId";
    private static final String UPDATED_AT = "updatedAt";
    private static final String VERSION = "version";

    private final SpringDataOperationalNoticeRepository repository;
    private final MongoTemplate template;

    public MongoOperationalNoticeGateway(SpringDataOperationalNoticeRepository repository,
                                         MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public InsertResult insertIfAbsent(OperationalNotice notice) {
        try {
            return new InsertResult(toDomain(repository.insert(toDocument(notice))), true);
        } catch (DuplicateKeyException duplicate) {
            OperationalNotice existing = repository.findById(notice.id())
                    .map(this::toDomain)
                    .orElseThrow(() -> new IllegalStateException(
                            "operational notice exists without its deterministic id", duplicate));
            return new InsertResult(existing, false);
        }
    }

    @Override
    public Optional<OperationalNotice> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public List<OperationalNotice> findPending() {
        return repository.findByStatusOrderByCreatedAtAscIdAsc(NoticeStatus.PENDING.name())
                .stream().map(this::toDomain).toList();
    }

    @Override
    public List<OperationalNotice> findOpenByChargeAndUnit(String chargeId,
                                                           String contractingUnitId) {
        if (chargeId == null || chargeId.isBlank() || contractingUnitId == null
                || contractingUnitId.isBlank()) {
            return List.of();
        }
        return repository
                .findByChargeIdAndContractingUnitIdAndStatusInOrderByCreatedAtAscIdAsc(
                        chargeId, contractingUnitId,
                        List.of(NoticeStatus.PENDING.name(), NoticeStatus.CLAIMED.name()))
                .stream().map(this::toDomain).toList();
    }

    @Override
    public List<OperationalNotice> findClaimedExpired(Instant now) {
        return repository
                .findByStatusAndClaimExpiresAtLessThanEqualOrderByCreatedAtAscIdAsc(
                        NoticeStatus.CLAIMED.name(), now)
                .stream().map(this::toDomain).toList();
    }

    @Override
    public List<OperationalNotice> findSendingOlderThan(Instant cutoff) {
        return repository
                .findByStatusAndLastAttemptAtLessThanEqualOrderByCreatedAtAscIdAsc(
                        NoticeStatus.SENDING.name(), cutoff)
                .stream().map(this::toDomain).toList();
    }

    @Override
    public Optional<OperationalNotice> claim(String id, long expectedVersion, String claimId,
                                             Instant now, Instant leaseUntil) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.PENDING.name())
                .and(VERSION).is(expectedVersion));
        Update update = new Update()
                .set(STATUS, NoticeStatus.CLAIMED.name())
                .set(CLAIM_ID, claimId)
                .set("claimedAt", now)
                .set("claimExpiresAt", leaseUntil)
                .set("blockedReason", null)
                .set("lastAttemptAt", now)
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> markSending(String id, String claimId,
                                                   String deliveryMode, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.CLAIMED.name())
                .and(CLAIM_ID).is(claimId));
        Update update = new Update()
                .set(STATUS, NoticeStatus.SENDING.name())
                .set("deliveryMode", deliveryMode)
                .set("lastAttemptAt", now)
                .set("claimExpiresAt", null)
                .set("blockedReason", null)
                .set("failureCode", null)
                .set(UPDATED_AT, now)
                .inc("attemptCount", 1)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> markSent(String id, String claimId, String providerMessageId,
                                                Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.SENDING.name())
                .and(CLAIM_ID).is(claimId));
        Update update = new Update()
                .set(STATUS, NoticeStatus.SENT.name())
                .set("sentAt", now)
                .set("providerMessageId", providerMessageId)
                .set("claimId", null)
                .set("claimedAt", null)
                .set("claimExpiresAt", null)
                .set("blockedReason", null)
                .set("failureCode", null)
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> markRejected(String id, String claimId, String failureCode,
                                                    Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.SENDING.name())
                .and(CLAIM_ID).is(claimId));
        Update update = new Update()
                .set(STATUS, NoticeStatus.PENDING.name())
                .set("claimId", null)
                .set("claimedAt", null)
                .set("claimExpiresAt", null)
                .set("blockedReason", "DELIVERY_REJECTED")
                .set("failureCode", failureCode)
                .set("lastAttemptAt", now)
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> markUnknown(String id, String claimId, String failureCode,
                                                   Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.SENDING.name())
                .and(CLAIM_ID).is(claimId));
        Update update = new Update()
                .set(STATUS, NoticeStatus.UNKNOWN.name())
                .set("claimId", null)
                .set("claimedAt", null)
                .set("claimExpiresAt", null)
                .set("blockedReason", "DELIVERY_UNKNOWN")
                .set("failureCode", failureCode)
                .set("lastAttemptAt", now)
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> suppress(String id, long expectedVersion, String reason,
                                                Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.PENDING.name())
                .and(VERSION).is(expectedVersion));
        Update update = new Update()
                .set("blockedReason", reason)
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> abandonClaim(String id, String claimId, String reason,
                                                    Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(CLAIM_ID).is(claimId)
                .and(STATUS).in(NoticeStatus.CLAIMED.name(), NoticeStatus.SENDING.name()));
        Update update = new Update()
                .set(STATUS, NoticeStatus.PENDING.name())
                .set("claimId", null)
                .set("claimedAt", null)
                .set("claimExpiresAt", null)
                .set("blockedReason", reason)
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> cancel(String id, long expectedVersion, String reason,
                                              Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(VERSION).is(expectedVersion)
                .and(STATUS).in(NoticeStatus.PENDING.name(), NoticeStatus.CLAIMED.name(),
                        NoticeStatus.SENDING.name()));
        Update update = new Update()
                .set(STATUS, NoticeStatus.CANCELLED.name())
                .set("claimId", null)
                .set("claimedAt", null)
                .set("claimExpiresAt", null)
                .set("blockedReason", reason)
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> releaseExpiredClaim(String id, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.CLAIMED.name())
                .and("claimExpiresAt").lte(now));
        Update update = new Update()
                .set(STATUS, NoticeStatus.PENDING.name())
                .set("claimId", null)
                .set("claimedAt", null)
                .set("claimExpiresAt", null)
                .set("blockedReason", "CLAIM_EXPIRED")
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> expireUncertainSending(String id, Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.SENDING.name()));
        Update update = new Update()
                .set(STATUS, NoticeStatus.UNKNOWN.name())
                .set("claimId", null)
                .set("claimedAt", null)
                .set("claimExpiresAt", null)
                .set("blockedReason", "DELIVERY_UNKNOWN")
                .set("failureCode", "DELIVERY_UNCERTAIN")
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> resolveUnknown(String id, long expectedVersion,
                                                       boolean accepted, String reference,
                                                       Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.UNKNOWN.name())
                .and(VERSION).is(expectedVersion));
        Update update = new Update()
                .set(STATUS, accepted ? NoticeStatus.SENT.name() : NoticeStatus.CANCELLED.name())
                .set("providerMessageId", accepted ? reference : null)
                .set("sentAt", accepted ? now : null)
                .set("failureCode", null)
                .set("blockedReason", accepted ? null : "OPERATOR_CANCELLED")
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    @Override
    public Optional<OperationalNotice> rearmCancelledBriefingApproval(String id, long expectedVersion,
                                                                      Instant now) {
        Query query = Query.query(Criteria.where("_id").is(id)
                .and(STATUS).is(NoticeStatus.CANCELLED.name())
                .and("kind").is(NoticeKind.BRIEFING_APPROVED.name())
                .and("blockedReason").is("CONSENT_WITHDRAWN")
                .and(VERSION).is(expectedVersion));
        Update update = new Update()
                .set(STATUS, NoticeStatus.PENDING.name())
                .set("blockedReason", null)
                .set("claimId", null)
                .set("claimedAt", null)
                .set("claimExpiresAt", null)
                .set("failureCode", null)
                .set("providerMessageId", null)
                .set("sentAt", null)
                .set(UPDATED_AT, now)
                .inc(VERSION, 1);
        return modify(query, update);
    }

    private Optional<OperationalNotice> modify(Query query, Update update) {
        return Optional.ofNullable(template.findAndModify(query, update,
                        FindAndModifyOptions.options().returnNew(true), OperationalNoticeDocument.class))
                .map(this::toDomain);
    }

    private OperationalNoticeDocument toDocument(OperationalNotice notice) {
        OperationalNoticeDocument document = new OperationalNoticeDocument();
        document.setId(notice.id());
        document.setKind(notice.kind().name());
        document.setContactId(notice.contactId());
        document.setConversationId(notice.conversationId());
        document.setContractingUnitId(notice.contractingUnitId());
        document.setChargeId(notice.chargeId());
        document.setBriefingId(notice.briefingId());
        document.setBriefingRevision(notice.briefingRevision());
        document.setHandoffId(notice.handoffId());
        document.setServiceType(notice.serviceType());
        document.setServiceName(notice.serviceName());
        document.setEnvironmentName(notice.environmentName());
        document.setBookingUrl(notice.bookingUrl());
        document.setStatus(notice.status().name());
        document.setBlockedReason(notice.blockedReason());
        document.setClaimId(notice.claimId());
        document.setClaimedAt(notice.claimedAt());
        document.setClaimExpiresAt(notice.claimExpiresAt());
        document.setDeliveryMode(notice.deliveryMode());
        document.setFailureCode(notice.failureCode());
        document.setProviderMessageId(notice.providerMessageId());
        document.setAttemptCount(notice.attemptCount());
        document.setLastAttemptAt(notice.lastAttemptAt());
        document.setSentAt(notice.sentAt());
        document.setCreatedAt(notice.createdAt());
        document.setUpdatedAt(notice.updatedAt());
        document.setVersion(notice.version());
        return document;
    }

    private OperationalNotice toDomain(OperationalNoticeDocument document) {
        return new OperationalNotice(document.getId(), NoticeKind.valueOf(document.getKind()),
                document.getContactId(), document.getConversationId(),
                document.getContractingUnitId(), document.getChargeId(), document.getBriefingId(),
                document.getBriefingRevision(), document.getHandoffId(), document.getServiceType(),
                document.getServiceName(), document.getEnvironmentName(), document.getBookingUrl(),
                NoticeStatus.valueOf(document.getStatus()), document.getBlockedReason(),
                document.getClaimId(), document.getClaimedAt(), document.getClaimExpiresAt(),
                document.getDeliveryMode(), document.getFailureCode(),
                document.getProviderMessageId(), document.getAttemptCount(),
                document.getLastAttemptAt(), document.getSentAt(), document.getCreatedAt(),
                document.getUpdatedAt(), document.getVersion());
    }
}
