package br.com.urbana.connect.infrastructure.persistence.mongodb.operator;

import br.com.urbana.connect.application.operator.OperatorConversationLock;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Durable short-lived lease per conversation stored in MongoDB. The lease is
 * released in finally; an abandoned lease expires and can be reclaimed so a
 * crashed process never blocks recovery forever.
 */
public final class MongoOperatorConversationLock implements OperatorConversationLock {
    private static final Logger LOGGER = LoggerFactory.getLogger(MongoOperatorConversationLock.class);
    private static final String COLLECTION = "operator_conversation_locks";
    private static final java.time.Duration LEASE = java.time.Duration.ofSeconds(30);
    private static final int MAX_ATTEMPTS = 500;
    private static final long RETRY_DELAY_MILLIS = 10L;

    private final MongoTemplate mongo;
    private final Clock clock;

    public MongoOperatorConversationLock(MongoTemplate mongo, Clock clock) {
        this.mongo = Objects.requireNonNull(mongo, "mongo");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    public <T> T withLock(String conversationId, Supplier<T> action) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("conversationId must not be blank");
        }
        Objects.requireNonNull(action, "action");
        String owner = UUID.randomUUID().toString();
        acquire(conversationId, owner);
        try {
            return action.get();
        } finally {
            release(conversationId, owner);
        }
    }

    private void acquire(String key, String owner) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Instant now = clock.instant();
            Document lease = new Document("_id", key)
                    .append("owner", owner)
                    .append("acquiredAt", Date.from(now))
                    .append("expiresAt", Date.from(now.plus(LEASE)));
            try {
                mongo.insert(lease, COLLECTION);
                return;
            } catch (DuplicateKeyException busy) {
                Query reclaim = Query.query(Criteria.where("_id").is(key)
                        .and("expiresAt").lte(Date.from(now)));
                Update update = new Update()
                        .set("owner", owner)
                        .set("acquiredAt", Date.from(now))
                        .set("expiresAt", Date.from(now.plus(LEASE)));
                Document taken = mongo.findAndModify(reclaim, update,
                        FindAndModifyOptions.options().returnNew(true), Document.class, COLLECTION);
                if (taken != null) {
                    return;
                }
            }
            if (attempt < MAX_ATTEMPTS - 1) {
                try {
                    Thread.sleep(RETRY_DELAY_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new BusyException();
                }
            }
        }
        throw new BusyException();
    }

    private void release(String key, String owner) {
        try {
            mongo.remove(Query.query(Criteria.where("_id").is(key).and("owner").is(owner)), COLLECTION);
        } catch (RuntimeException failure) {
            // The short lease expires and can be reclaimed; never mask the action result.
            LOGGER.warn("operator_conversation_lock_release_failed reason={}", failure.getClass().getSimpleName());
        }
    }
}
