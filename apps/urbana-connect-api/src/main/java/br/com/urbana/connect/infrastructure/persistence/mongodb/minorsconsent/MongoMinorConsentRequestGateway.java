package br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent;

import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentRequest;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentStatus;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentTerms;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentRequestGateway;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.Optional;

public final class MongoMinorConsentRequestGateway implements MinorConsentRequestGateway {
    private final SpringDataMinorConsentRequestRepository repository;
    private final MongoTemplate template;

    public MongoMinorConsentRequestGateway(SpringDataMinorConsentRequestRepository repository,
                                           MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public Optional<MinorConsentRequest> findByTokenHash(String tokenHash) {
        return repository.findByTokenHash(tokenHash).map(this::toDomain);
    }

    @Override
    public Optional<MinorConsentRequest> findByContractingUnitIdAndOrderRevision(
            String contractingUnitId, long orderRevision) {
        return repository.findByContractingUnitIdAndOrderRevision(contractingUnitId, orderRevision)
                .map(this::toDomain);
    }

    @Override
    public Optional<MinorConsentRequest> findLatestByContractingUnitId(String contractingUnitId) {
        return repository.findFirstByContractingUnitIdOrderByOrderRevisionDesc(contractingUnitId)
                .map(this::toDomain);
    }

    @Override
    public MinorConsentRequest create(MinorConsentRequest request) {
        return toDomain(repository.insert(toDocument(request)));
    }

    @Override
    public Optional<MinorConsentRequest> update(MinorConsentRequest request, long expectedVersion) {
        Query query = Query.query(new Criteria().andOperator(
                Criteria.where("_id").is(request.id()),
                Criteria.where("version").is(expectedVersion)));
        Update update = new Update()
                .set("tokenHash", request.tokenHash())
                .set("termsVersion", request.terms().version())
                .set("termsHash", request.terms().hash())
                .set("termsText", request.terms().text())
                .set("status", request.status().name())
                .set("requestRevision", request.requestRevision())
                .set("expiresAt", request.expiresAt())
                .set("updatedAt", request.updatedAt())
                .set("acceptanceId", request.acceptanceId())
                .set("acceptedAt", request.acceptedAt())
                .set("version", request.version());
        return Optional.ofNullable(template.findAndModify(query, update,
                        FindAndModifyOptions.options().returnNew(true),
                        MinorConsentRequestDocument.class))
                .map(this::toDomain);
    }

    private MinorConsentRequestDocument toDocument(MinorConsentRequest request) {
        MinorConsentRequestDocument document = new MinorConsentRequestDocument();
        document.setId(request.id());
        document.setTokenHash(request.tokenHash());
        document.setConversationId(request.conversationId());
        document.setContactId(request.contactId());
        document.setContractingUnitId(request.contractingUnitId());
        document.setServiceType(request.serviceType());
        document.setEnvironmentLabel(request.environmentLabel());
        document.setOrderRevision(request.orderRevision());
        document.setTermsVersion(request.terms().version());
        document.setTermsHash(request.terms().hash());
        document.setTermsText(request.terms().text());
        document.setStatus(request.status().name());
        document.setRequestRevision(request.requestRevision());
        document.setExpiresAt(request.expiresAt());
        document.setCreatedAt(request.createdAt());
        document.setUpdatedAt(request.updatedAt());
        document.setAcceptanceId(request.acceptanceId());
        document.setAcceptedAt(request.acceptedAt());
        document.setVersion(request.version());
        return document;
    }

    private MinorConsentRequest toDomain(MinorConsentRequestDocument document) {
        return new MinorConsentRequest(document.getId(), document.getTokenHash(),
                document.getConversationId(), document.getContactId(),
                document.getContractingUnitId(), document.getServiceType(),
                document.getEnvironmentLabel(), document.getOrderRevision(),
                new MinorConsentTerms(document.getTermsVersion(), document.getTermsText(),
                        document.getTermsHash()),
                MinorConsentStatus.valueOf(document.getStatus()), document.getRequestRevision(),
                document.getExpiresAt(), document.getCreatedAt(), document.getUpdatedAt(),
                document.getAcceptanceId(), document.getAcceptedAt(), document.getVersion());
    }
}
