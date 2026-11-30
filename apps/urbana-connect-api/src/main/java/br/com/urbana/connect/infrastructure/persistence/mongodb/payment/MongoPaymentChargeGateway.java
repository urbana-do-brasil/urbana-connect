package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.PaymentCharge;
import br.com.urbana.connect.domain.payment.model.PaymentChargeStatus;
import br.com.urbana.connect.domain.payment.port.out.PaymentChargeGateway;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.FindAndReplaceOptions;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Optional;

public final class MongoPaymentChargeGateway implements PaymentChargeGateway {
    private final SpringDataPaymentChargeRepository repository;
    private final MongoTemplate template;

    public MongoPaymentChargeGateway(SpringDataPaymentChargeRepository repository, MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public Optional<PaymentCharge> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<PaymentCharge> findByIdempotencyKey(String idempotencyKey) {
        return repository.findByIdempotencyKey(idempotencyKey).map(this::toDomain);
    }

    @Override
    public Optional<PaymentCharge> findCurrentByContractingUnitId(String contractingUnitId) {
        return repository.findFirstByContractingUnitIdAndCurrentTrue(contractingUnitId).map(this::toDomain);
    }

    @Override
    public Optional<PaymentCharge> findByProviderChargeId(String providerChargeId) {
        return repository.findByProviderChargeId(providerChargeId).map(this::toDomain);
    }

    @Override
    public Optional<PaymentCharge> findByBriefingTokenHash(String briefingTokenHash) {
        return repository.findByBriefingTokenHash(briefingTokenHash).map(this::toDomain);
    }

    @Override
    public java.util.List<PaymentCharge> findByConversationId(String conversationId) {
        return repository.findByConversationId(conversationId).stream().map(this::toDomain).toList();
    }

    @Override
    public PaymentCharge create(PaymentCharge charge) {
        return toDomain(repository.insert(toDocument(charge)));
    }

    @Override
    public PaymentCharge save(PaymentCharge charge) {
        PaymentChargeDocument replacement = toDocument(charge);
        replacement.setId(null);
        Query expected = Query.query(Criteria.where("_id").is(charge.id())
                .and("version").is(charge.version() - 1));
        PaymentChargeDocument saved = template.findAndReplace(expected, replacement,
                FindAndReplaceOptions.options().returnNew());
        if (saved == null) {
            throw new OptimisticLockingFailureException("unit charge changed concurrently");
        }
        return toDomain(saved);
    }

    @Override
    public boolean markReleased(String chargeId, String providerStatus, Instant now) {
        Query query = Query.query(new Criteria().andOperator(
                Criteria.where("_id").is(chargeId),
                Criteria.where("status").is(PaymentChargeStatus.AWAITING_PAYMENT),
                Criteria.where("current").is(true)));
        Update update = new Update()
                .set("status", PaymentChargeStatus.RELEASED)
                .set("providerStatus", providerStatus)
                .set("releasedAt", now)
                .set("updatedAt", now)
                .inc("version", 1);
        PaymentChargeDocument changed = template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), PaymentChargeDocument.class);
        return changed != null;
    }

    private PaymentChargeDocument toDocument(PaymentCharge charge) {
        PaymentChargeDocument d = new PaymentChargeDocument();
        d.setId(charge.id()); d.setProvider(charge.provider()); d.setProviderChargeId(charge.providerChargeId());
        d.setConversationId(charge.conversationId()); d.setContactId(charge.contactId());
        d.setContractingUnitId(charge.contractingUnitId()); d.setServiceType(charge.serviceType());
        d.setTermsPresentationId(charge.termsPresentationId()); d.setTermsResource(charge.termsResource());
        d.setExpectedAmount(charge.expectedAmount()); d.setBillingType(charge.billingType());
        d.setStatus(charge.status()); d.setCurrent(charge.current());
        d.setExternalReference(charge.externalReference()); d.setIdempotencyKey(charge.idempotencyKey());
        d.setInvoiceUrl(charge.invoiceUrl()); d.setPixPayload(charge.pixPayload());
        d.setPixEncodedImage(charge.pixEncodedImage()); d.setPixExpiresAt(charge.pixExpiresAt());
        d.setProviderStatus(charge.providerStatus()); d.setBriefingTokenHash(charge.briefingTokenHash());
        d.setRequiresHumanReview(charge.requiresHumanReview()); d.setReviewReason(charge.reviewReason());
        d.setSupersededByChargeId(charge.supersededByChargeId()); d.setCreatedAt(charge.createdAt());
        d.setUpdatedAt(charge.updatedAt()); d.setReleasedAt(charge.releasedAt()); d.setVersion(charge.version());
        return d;
    }

    private PaymentCharge toDomain(PaymentChargeDocument d) {
        return new PaymentCharge(d.getId(), d.getProvider(), d.getProviderChargeId(), d.getConversationId(),
                d.getContactId(), d.getContractingUnitId(), d.getServiceType(), d.getTermsPresentationId(),
                d.getTermsResource(), d.getExpectedAmount(), d.getBillingType(), d.getStatus(), d.isCurrent(),
                d.getExternalReference(), d.getIdempotencyKey(), d.getInvoiceUrl(), d.getPixPayload(),
                d.getPixEncodedImage(), d.getPixExpiresAt(), d.getProviderStatus(), d.getBriefingTokenHash(),
                d.isRequiresHumanReview(), d.getReviewReason(), d.getSupersededByChargeId(), d.getCreatedAt(),
                d.getUpdatedAt(), d.getReleasedAt(), d.getVersion());
    }
}
