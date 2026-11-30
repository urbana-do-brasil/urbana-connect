package br.com.urbana.connect.infrastructure.persistence.mongodb;

import br.com.urbana.connect.application.security.ExclusiveOperation;
import com.mongodb.WriteConcern;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.time.Clock;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Persistent per-key reservation for payment and consent operations.
 * Elapsed time cannot distinguish a stopped holder from a paused one.
 * An orphaned reservation requires operational reconciliation before removal.
 */
public final class MongoExclusiveOperation implements ExclusiveOperation {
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
        try {
            acquire(key, owner);
            keys.add(key);
            try {
                return action.get();
            } finally {
                keys.remove(key);
                release(key, owner);
            }
        } finally {
            if (keys.isEmpty()) {
                held.remove();
            }
        }
    }

    private void acquire(String key, String owner) {
        Document reservation = new Document(ID, key).append(OWNER, owner)
                .append(ACQUIRED_AT, Date.from(clock.instant()));
        try {
            mongo.execute(COLLECTION, collection ->
                    collection.withWriteConcern(WriteConcern.MAJORITY).insertOne(reservation));
        } catch (DuplicateKeyException busy) {
            throw new IllegalStateException("another operation is in progress; retry later");
        }
    }

    private void release(String key, String owner) {
        try {
            mongo.execute(COLLECTION, collection -> collection.withWriteConcern(WriteConcern.MAJORITY)
                    .deleteOne(new Document(ID, key).append(OWNER, owner)));
        } catch (RuntimeException failure) {
            // Preserve the action's result; an orphaned reservation needs operational review.
            LOGGER.warn("exclusive_operation_release_failed reason={}", failure.getClass().getSimpleName());
        }
    }
}
