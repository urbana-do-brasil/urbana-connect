package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;
import br.com.urbana.connect.domain.payment.port.out.FiscalFormGateway;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Optional;

public final class MongoFiscalFormGateway implements FiscalFormGateway {
    private final SpringDataFiscalFormRepository repository;
    private final MongoTemplate template;

    public MongoFiscalFormGateway(SpringDataFiscalFormRepository repository, MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public FiscalFormRequest save(FiscalFormRequest request) {
        return toDomain(repository.save(toDocument(request)));
    }

    @Override
    public Optional<FiscalFormRequest> findByTokenHash(String tokenHash) {
        return repository.findByTokenHash(tokenHash).map(this::toDomain);
    }

    @Override
    public FiscalFormRequest markUsed(FiscalFormRequest request) {
        Query query = Query.query(Criteria.where("_id").is(request.id()).and("usedAt").is(null));
        Update update = new Update().set("usedAt", request.usedAt());
        FiscalFormRequestDocument changed = template.findAndModify(query, update,
                org.springframework.data.mongodb.core.FindAndModifyOptions.options().returnNew(true),
                FiscalFormRequestDocument.class);
        return changed == null ? request : toDomain(changed);
    }

    private FiscalFormRequestDocument toDocument(FiscalFormRequest request) {
        FiscalFormRequestDocument document = new FiscalFormRequestDocument();
        document.setId(request.id());
        document.setTokenHash(request.tokenHash());
        document.setContactId(request.contactId());
        document.setConversationId(request.conversationId());
        document.setExpiresAt(request.expiresAt());
        document.setUsedAt(request.usedAt());
        document.setCreatedAt(request.createdAt());
        document.setOrderRevision(request.orderRevision());
        document.setOrderId(request.orderId());
        document.setPaymentMethod(request.paymentMethod());
        return document;
    }

    private FiscalFormRequest toDomain(FiscalFormRequestDocument document) {
        return new FiscalFormRequest(document.getId(), document.getTokenHash(), document.getContactId(),
                document.getConversationId(), document.getExpiresAt(), document.getUsedAt(),
                document.getCreatedAt(), document.getOrderRevision(), document.getOrderId(), document.getPaymentMethod());
    }
}
