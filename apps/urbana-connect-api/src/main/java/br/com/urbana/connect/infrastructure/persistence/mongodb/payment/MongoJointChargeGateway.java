package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.JointCharge;
import br.com.urbana.connect.domain.payment.model.JointChargeItem;
import br.com.urbana.connect.domain.payment.model.JointChargeItemStatus;
import br.com.urbana.connect.domain.payment.model.JointChargeStatus;
import br.com.urbana.connect.domain.payment.port.out.JointChargeGateway;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.FindAndReplaceOptions;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public final class MongoJointChargeGateway implements JointChargeGateway {
    private final SpringDataJointChargeRepository repository;
    private final MongoTemplate template;

    public MongoJointChargeGateway(SpringDataJointChargeRepository repository, MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public Optional<JointCharge> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<JointCharge> findByIdempotencyKey(String idempotencyKey) {
        return repository.findByIdempotencyKey(idempotencyKey).map(this::toDomain);
    }

    @Override
    public Optional<JointCharge> findCurrentByContactId(String contactId) {
        // A contact can have one released current charge from an earlier
        // purchase and a newer current charge from a recurring purchase.
        List<JointChargeDocument> current = repository.findByContactIdOrderByCreatedAtDesc(contactId)
                .stream().filter(JointChargeDocument::isCurrent).toList();
        return current.stream()
                .filter(charge -> charge.getStatus() != JointChargeStatus.RELEASED
                        && charge.getStatus() != JointChargeStatus.SUPERSEDED)
                .findFirst()
                .or(() -> current.stream().findFirst())
                .map(this::toDomain);
    }

    @Override
    public Optional<JointCharge> findByProviderChargeId(String providerChargeId) {
        return repository.findFirstByProviderChargeId(providerChargeId).map(this::toDomain);
    }

    @Override
    public Optional<JointCharge> findByBriefingTokenHash(String briefingTokenHash) {
        return repository.findFirstByItemsBriefingTokenHash(briefingTokenHash).map(this::toDomain);
    }

    @Override
    public List<JointCharge> findByContactId(String contactId) {
        return repository.findByContactIdOrderByCreatedAtDesc(contactId).stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public JointCharge create(JointCharge charge) {
        return toDomain(repository.insert(toDocument(charge)));
    }

    @Override
    public JointCharge save(JointCharge charge) {
        JointChargeDocument replacement = toDocument(charge);
        replacement.setId(null);
        Query expected = Query.query(Criteria.where("_id").is(charge.id())
                .and("version").is(charge.version() - 1));
        JointChargeDocument saved = template.findAndReplace(expected, replacement,
                FindAndReplaceOptions.options().returnNew());
        if (saved == null) {
            throw new OptimisticLockingFailureException("joint charge changed concurrently");
        }
        return toDomain(saved);
    }

    @Override
    public boolean markReleased(String chargeId, String providerStatus, Instant now) {
        Query query = Query.query(new Criteria().andOperator(
                Criteria.where("_id").is(chargeId),
                Criteria.where("status").is(JointChargeStatus.AWAITING_PAYMENT),
                Criteria.where("current").is(true)));
        Update update = new Update()
                .set("status", JointChargeStatus.RELEASED)
                .set("providerStatus", providerStatus)
                .set("releasedAt", now)
                .set("updatedAt", now)
                .set("requiresHumanReview", false)
                .set("reviewReason", null)
                .set("items.$[].status", JointChargeItemStatus.RELEASED)
                .set("items.$[].releasedAt", now)
                .set("items.$[].requiresHumanReview", false)
                .set("items.$[].reviewReason", null)
                .inc("version", 1);
        JointChargeDocument changed = template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), JointChargeDocument.class);
        return changed != null;
    }

    private JointChargeDocument toDocument(JointCharge charge) {
        JointChargeDocument document = new JointChargeDocument();
        document.setId(charge.id());
        document.setProvider(charge.provider());
        document.setProviderChargeId(charge.providerChargeId());
        document.setContactId(charge.contactId());
        document.setConversationId(charge.conversationId());
        document.setItems(charge.items().stream().map(this::toDocument).toList());
        document.setExpectedAmount(charge.expectedAmount());
        document.setBillingType(charge.billingType());
        document.setStatus(charge.status());
        document.setCurrent(charge.current());
        document.setExternalReference(charge.externalReference());
        document.setIdempotencyKey(charge.idempotencyKey());
        document.setInvoiceUrl(charge.invoiceUrl());
        document.setPixPayload(charge.pixPayload());
        document.setPixEncodedImage(charge.pixEncodedImage());
        document.setPixExpiresAt(charge.pixExpiresAt());
        document.setProviderStatus(charge.providerStatus());
        document.setPaidAmount(charge.paidAmount());
        document.setPaidAt(charge.paidAt());
        document.setRequiresHumanReview(charge.requiresHumanReview());
        document.setReviewReason(charge.reviewReason());
        document.setSupersededByChargeId(charge.supersededByChargeId());
        document.setCreatedAt(charge.createdAt());
        document.setUpdatedAt(charge.updatedAt());
        document.setReleasedAt(charge.releasedAt());
        document.setVersion(charge.version());
        return document;
    }

    private JointChargeItemDocument toDocument(JointChargeItem item) {
        JointChargeItemDocument document = new JointChargeItemDocument();
        document.setItemId(item.itemId());
        document.setContractingUnitId(item.contractingUnitId());
        document.setConversationId(item.conversationId());
        document.setServiceType(item.serviceType());
        document.setServiceName(item.serviceName());
        document.setEnvironmentLabel(item.environmentLabel());
        document.setEnvironmentSourceMessageId(item.environmentSourceMessageId());
        document.setTermsPresentationId(item.termsPresentationId());
        document.setTermsResource(item.termsResource());
        document.setTermsVersion(item.termsVersion());
        document.setAcceptanceMessageId(item.acceptanceMessageId());
        document.setAcceptanceEventId(item.acceptanceEventId());
        document.setAcceptanceTextExact(item.acceptanceTextExact());
        document.setAcceptedAt(item.acceptedAt());
        document.setAmount(item.amount());
        document.setBriefingTokenHash(item.briefingTokenHash());
        document.setStatus(item.status());
        document.setRequiresHumanReview(item.requiresHumanReview());
        document.setReviewReason(item.reviewReason());
        document.setReleasedAt(item.releasedAt());
        return document;
    }

    private JointCharge toDomain(JointChargeDocument document) {
        return new JointCharge(document.getId(), document.getProvider(),
                document.getProviderChargeId(), document.getContactId(),
                document.getConversationId(),
                document.getItems().stream().map(this::toDomain).toList(),
                document.getExpectedAmount(), document.getBillingType(), document.getStatus(),
                document.isCurrent(), document.getExternalReference(), document.getIdempotencyKey(),
                document.getInvoiceUrl(), document.getPixPayload(), document.getPixEncodedImage(),
                document.getPixExpiresAt(), document.getProviderStatus(),
                document.getPaidAmount(), document.getPaidAt(),
                document.isRequiresHumanReview(), document.getReviewReason(),
                document.getSupersededByChargeId(), document.getCreatedAt(),
                document.getUpdatedAt(), document.getReleasedAt(), document.getVersion());
    }

    private JointChargeItem toDomain(JointChargeItemDocument document) {
        return new JointChargeItem(document.getItemId(), document.getContractingUnitId(),
                document.getConversationId(), document.getServiceType(), document.getServiceName(),
                document.getEnvironmentLabel(), document.getEnvironmentSourceMessageId(),
                document.getTermsPresentationId(), document.getTermsResource(),
                document.getTermsVersion(), document.getAcceptanceMessageId(),
                document.getAcceptanceEventId(), document.getAcceptanceTextExact(),
                document.getAcceptedAt(), document.getAmount(), document.getBriefingTokenHash(),
                document.getStatus(), document.isRequiresHumanReview(), document.getReviewReason(),
                document.getReleasedAt());
    }
}
