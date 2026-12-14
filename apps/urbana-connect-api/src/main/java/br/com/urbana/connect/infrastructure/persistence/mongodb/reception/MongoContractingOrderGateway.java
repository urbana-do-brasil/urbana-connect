package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.ContractingOrder;
import br.com.urbana.connect.domain.reception.model.ContractingOrderItem;
import br.com.urbana.connect.domain.reception.model.ContractingOrderRevision;
import br.com.urbana.connect.domain.reception.port.out.ContractingOrderGateway;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.List;
import java.util.Optional;

public class MongoContractingOrderGateway implements ContractingOrderGateway {
    private final SpringDataContractingOrderRepository repository;
    private final MongoTemplate template;

    public MongoContractingOrderGateway(SpringDataContractingOrderRepository repository,
                                        MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public Optional<ContractingOrder> findById(String id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<ContractingOrder> findByConversationId(String conversationId) {
        return repository.findFirstByConversationIdOrderByCreatedAtDescIdDesc(conversationId)
                .map(this::toDomain);
    }

    @Override
    public Optional<ContractingOrder> findByContactId(String contactId) {
        return repository.findFirstByContactIdOrderByCreatedAtDescIdDesc(contactId)
                .map(this::toDomain);
    }

    @Override
    public List<ContractingOrder> findAllByConversationId(String conversationId) {
        return repository.findByConversationIdOrderByCreatedAtAscIdAsc(conversationId).stream()
                .map(this::toDomain).toList();
    }

    @Override
    public Optional<ContractingOrder> findByContractingUnitId(String contractingUnitId) {
        return repository.findByContractingUnitId(contractingUnitId).stream()
                .map(this::toDomain)
                .reduce((first, last) -> last);
    }

    @Override
    public ContractingOrder save(ContractingOrder order) {
        return toDomain(repository.save(toDocument(order)));
    }

    @Override
    public ContractingOrder saveExpected(ContractingOrder order, long expectedVersion) {
        if (template == null) {
            return ContractingOrderGateway.super.saveExpected(order, expectedVersion);
        }
        Query query = Query.query(new Criteria().andOperator(
                Criteria.where("_id").is(order.id()),
                Criteria.where("version").is(expectedVersion)));
        Update update = new Update()
                .set("contactId", order.contactId())
                .set("items", order.items().stream().map(this::toItemDocument).toList())
                .set("revision", order.revision())
                .set("version", order.version())
                .set("history", order.history().stream().map(this::toRevisionDocument).toList())
                .set("createdAt", order.createdAt())
                .set("updatedAt", order.updatedAt());
        ContractingOrderDocument updated = template.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), ContractingOrderDocument.class);
        if (updated == null) {
            throw new IllegalStateException("contracting order changed concurrently");
        }
        return toDomain(updated);
    }

    private ContractingOrderDocument toDocument(ContractingOrder order) {
        ContractingOrderDocument document = new ContractingOrderDocument();
        document.setId(order.id());
        document.setConversationId(order.conversationId());
        document.setContactId(order.contactId());
        document.setItems(order.items().stream().map(this::toItemDocument).toList());
        document.setRevision(order.revision());
        document.setVersion(order.version());
        document.setHistory(order.history().stream().map(this::toRevisionDocument).toList());
        document.setCreatedAt(order.createdAt());
        document.setUpdatedAt(order.updatedAt());
        return document;
    }

    private ContractingOrderItemDocument toItemDocument(ContractingOrderItem item) {
        ContractingOrderItemDocument document = new ContractingOrderItemDocument();
        document.setItemId(item.itemId());
        document.setServiceType(item.serviceType());
        document.setServiceName(item.serviceName());
        document.setEnvironmentLabel(item.environmentLabel());
        document.setEnvironmentSourceMessageId(item.environmentSourceMessageId());
        document.setContractingUnitId(item.contractingUnitId());
        document.setAmount(item.amount());
        document.setAddedAt(item.addedAt());
        document.setUpdatedAt(item.updatedAt());
        document.setAcceptanceRequiredSince(item.acceptanceRequiredSince());
        document.setTermsPresentationId(item.termsPresentationId());
        document.setTermsResource(item.termsResource());
        document.setAcceptedAt(item.acceptedAt());
        return document;
    }

    private ContractingOrderRevisionDocument toRevisionDocument(ContractingOrderRevision revision) {
        ContractingOrderRevisionDocument document = new ContractingOrderRevisionDocument();
        document.setRevision(revision.revision());
        document.setChangeType(revision.changeType());
        document.setSummary(revision.summary());
        document.setTotal(revision.total());
        document.setRecordedAt(revision.recordedAt());
        return document;
    }

    private ContractingOrder toDomain(ContractingOrderDocument document) {
        List<ContractingOrderItem> items = document.getItems() == null ? List.of()
                : document.getItems().stream().map(this::toDomain).toList();
        List<ContractingOrderRevision> history = document.getHistory() == null ? List.of()
                : document.getHistory().stream().map(this::toDomain).toList();
        return new ContractingOrder(document.getId(), document.getConversationId(),
                document.getContactId(), items, document.getRevision(), document.getVersion(),
                history, document.getCreatedAt(), document.getUpdatedAt());
    }

    private ContractingOrderItem toDomain(ContractingOrderItemDocument document) {
        return new ContractingOrderItem(document.getItemId(), document.getServiceType(),
                document.getServiceName(), document.getEnvironmentLabel(),
                document.getEnvironmentSourceMessageId(), document.getContractingUnitId(),
                document.getAmount(), document.getAddedAt(), document.getUpdatedAt(),
                document.getAcceptanceRequiredSince(), document.getTermsPresentationId(),
                document.getTermsResource(), document.getAcceptedAt());
    }

    private ContractingOrderRevision toDomain(ContractingOrderRevisionDocument document) {
        return new ContractingOrderRevision(document.getRevision(), document.getChangeType(),
                document.getSummary(), document.getTotal(), document.getRecordedAt());
    }
}
