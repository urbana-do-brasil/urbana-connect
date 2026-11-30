package br.com.urbana.connect.infrastructure.persistence.mongodb;

import br.com.urbana.connect.application.security.ExclusiveOperation;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Durable per-key mutex for payment and consent operations. A holder that
 * crashed cannot block its key forever: once its lease is older than
 * {@link #LEASE}, the next caller takes it over. The lease is longer than any
 * provider call timeout, so a live holder keeps exclusivity.
 */
public final class MongoExclusiveOperation implements ExclusiveOperation {
    static final Duration LEASE = Duration.ofMinutes(5);
    private static final Logger LOGGER = LoggerFactory.getLogger(MongoExclusiveOperation.class);
    private static final String COLLECTION = "exclusive_operations";
    private static final String ID = "_id";
    private static final String OWNER = "owner";
    private static final String ACQUIRED_AT = "acquiredAt";
    private final MongoTemplate mongo;
    private final Clock clock;
    private final ThreadLocal<Set<String>> held = ThreadLocal.withInitial(HashSet::new);

    public MongoExclusiveOperation(MongoTemplate mongo) {
        this(mongo, Clock.systemUTC());
    }

    public MongoExclusiveOperation(MongoTemplate mongo, Clock clock) {
        this.mongo = mongo;
        this.clock = clock;
    }

    @Override
    public <T> T run(String key, Supplier<T> action) {
        Set<String> keys = held.get();
        if (keys.contains(key)) {
            return action.get();
        }
        String owner = UUID.randomUUID().toString();
        acquire(key, owner);
        keys.add(key);
        try {
            return action.get();
        } finally {
            keys.remove(key);
            if (keys.isEmpty()) {
                held.remove();
            }
            release(key, owner);
        }
    }

    private void acquire(String key, String owner) {
        Instant now = clock.instant();
        try {
            mongo.insert(new Document(ID, key).append(OWNER, owner)
                    .append(ACQUIRED_AT, Date.from(now)), COLLECTION);
            return;
        } catch (DuplicateKeyException busy) {
            // Another holder owns the key; only an expired lease may be taken over.
        }
        Query expired = Query.query(Criteria.where(ID).is(key)
                .and(ACQUIRED_AT).lt(Date.from(now.minus(LEASE))));
        boolean taken = mongo.updateFirst(expired,
                new Update().set(OWNER, owner).set(ACQUIRED_AT, Date.from(now)), COLLECTION)
                .getMatchedCount() == 1;
        if (!taken) {
            throw new IllegalStateException("another operation is in progress; retry later");
        }
    }

    private void release(String key, String owner) {
        try {
            mongo.remove(Query.query(Criteria.where(ID).is(key).and(OWNER).is(owner)), COLLECTION);
        } catch (RuntimeException failure) {
            // The completed action must not be reported as failed; the lease expires on its own.
            LOGGER.warn("exclusive_operation_release_failed reason={}", failure.getClass().getSimpleName());
        }
    }
}
