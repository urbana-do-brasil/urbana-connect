package br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent;

import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentDisposalGateway;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

public final class MongoMinorConsentDisposalGateway implements MinorConsentDisposalGateway {
    private static final String EVIDENCE_COLLECTION = "minor_consent_acceptance_evidence";
    private final MongoTemplate mongo;

    public MongoMinorConsentDisposalGateway(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void disposeForUnit(String contractingUnitId) {
        // The acceptance transaction also writes the request. Removing it
        // first prevents an in-flight acceptance from committing after disposal.
        mongo.remove(forUnit(contractingUnitId), MinorConsentRequestDocument.class);

        Query evidence = forUnit(contractingUnitId);
        evidence.fields().include("contractingUnitId").include("termsVersion").include("acceptedAt");
        for (MinorConsentAcceptanceDocument acceptance :
                mongo.find(evidence, MinorConsentAcceptanceDocument.class)) {
            Query id = Query.query(Criteria.where("_id").is(acceptance.getId()));
            mongo.upsert(id, new Update()
                    .setOnInsert("contractingUnitId", contractingUnitId)
                    .setOnInsert("termsVersion", acceptance.getTermsVersion())
                    .setOnInsert("acceptedAt", acceptance.getAcceptedAt()), EVIDENCE_COLLECTION);
            mongo.remove(Query.query(Criteria.where("_id").is(acceptance.getId())
                    .and("contractingUnitId").is(contractingUnitId)), MinorConsentAcceptanceDocument.class);
        }
        if (mongo.exists(forUnit(contractingUnitId), MinorConsentAcceptanceDocument.class)) {
            throw new IllegalStateException("private consent records remained after disposal");
        }
    }

    private static Query forUnit(String contractingUnitId) {
        return Query.query(Criteria.where("contractingUnitId").is(contractingUnitId));
    }
}
