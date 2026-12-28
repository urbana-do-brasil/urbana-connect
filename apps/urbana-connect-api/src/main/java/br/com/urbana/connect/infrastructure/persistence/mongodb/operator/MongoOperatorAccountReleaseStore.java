package br.com.urbana.connect.infrastructure.persistence.mongodb.operator;

import br.com.urbana.connect.application.operator.OperatorAccountReleaseStore;
import org.bson.Document;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.Optional;

/** MongoDB-backed durable release job, keyed by the deactivated account id. */
public final class MongoOperatorAccountReleaseStore implements OperatorAccountReleaseStore {
    private static final String COLLECTION = "operator_account_releases";
    public static final String PENDING = "PENDING";
    public static final String COMPLETED = "COMPLETED";

    private final MongoTemplate mongo;

    public MongoOperatorAccountReleaseStore(MongoTemplate mongo) {
        this.mongo = Objects.requireNonNull(mongo, "mongo");
    }

    @Override
    public void startOrReset(String accountId, String actorId, Instant now) {
        Update update = new Update()
                .set("actorId", actorId)
                .set("status", PENDING)
                .set("requestedAt", Date.from(now))
                .set("updatedAt", Date.from(now))
                .set("attempts", 0)
                .set("examined", 0)
                .set("released", 0)
                .set("skipped", 0);
        mongo.findAndModify(Query.query(Criteria.where("_id").is(accountId)), update,
                FindAndModifyOptions.options().upsert(true).returnNew(true), Document.class, COLLECTION);
    }

    @Override
    public Optional<Job> find(String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return Optional.empty();
        }
        Document document = mongo.findById(accountId, Document.class, COLLECTION);
        if (document == null) {
            return Optional.empty();
        }
        return Optional.of(new Job(document.getString("_id"), document.getString("actorId"),
                document.getString("status"), instant(document.get("requestedAt")),
                instant(document.get("updatedAt")), intValue(document.get("attempts")),
                intValue(document.get("examined")), intValue(document.get("released")),
                intValue(document.get("skipped"))));
    }

    @Override
    public void recordAttempt(String accountId, Instant now) {
        mongo.updateFirst(Query.query(Criteria.where("_id").is(accountId)),
                new Update().inc("attempts", 1).set("updatedAt", Date.from(now)), COLLECTION);
    }

    @Override
    public void recordOutcome(String accountId, Instant now, int examined, int released,
                              int skipped, boolean completed) {
        Query query = Query.query(Criteria.where("_id").is(accountId).and("status").is(PENDING));
        Update update = new Update()
                .inc("examined", examined)
                .inc("released", released)
                .inc("skipped", skipped)
                .set("updatedAt", Date.from(now));
        if (completed) {
            update.set("status", COMPLETED);
        }
        mongo.updateFirst(query, update, COLLECTION);
    }

    private static Instant instant(Object value) {
        if (value instanceof Date date) {
            return date.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        return null;
    }

    private static int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
