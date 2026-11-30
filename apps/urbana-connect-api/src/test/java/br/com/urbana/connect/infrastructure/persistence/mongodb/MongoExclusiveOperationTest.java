package br.com.urbana.connect.infrastructure.persistence.mongodb;

import br.com.urbana.connect.application.security.ExclusiveOperation;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class MongoExclusiveOperationTest {
    private static final String DATABASE = "exclusive_operation_test";
    private static final String COLLECTION = "exclusive_operations";
    private static final Instant START = Instant.parse("2026-11-19T12:00:00Z");
    private static final Instant LATER = START.plusSeconds(3600);
    private static final String CONSENT = ExclusiveOperation.minorConsentKey("unit-1");
    private static final String PAYMENT = ExclusiveOperation.paymentKey("contact-1");

    @Container
    static MongoDBContainer mongoContainer = new MongoDBContainer("mongo:6.0.5");

    private MongoClient client;
    private MongoTemplate mongo;
    private MongoExclusiveOperation holder;
    private MongoExclusiveOperation contender;

    @BeforeEach
    void setUp() {
        client = MongoClients.create(mongoContainer.getReplicaSetUrl(DATABASE));
        mongo = new MongoTemplate(client, DATABASE);
        mongo.getCollection(COLLECTION).deleteMany(new Document());
        holder = new MongoExclusiveOperation(mongo, Clock.fixed(START, ZoneOffset.UTC));
        contender = new MongoExclusiveOperation(mongo, Clock.fixed(LATER, ZoneOffset.UTC));
    }

    @AfterEach
    void closeClient() {
        client.close();
    }

    @Test
    void elapsedTimeCannotLetDisposalPassAStillRunningConsentOperation() {
        holder.run(CONSENT, () -> {
            Document reservation = reservation(CONSENT);
            assertThat(reservation.getDate("acquiredAt")).isEqualTo(Date.from(START));
            assertBusy(() -> contender.run(CONSENT, MongoExclusiveOperationTest::unexpectedAction));
            assertThat(reservation(CONSENT)).isEqualTo(reservation);
            return null;
        });

        assertThat(reservation(CONSENT)).isNull();
        assertThat(contender.run(CONSENT, () -> "disposed")).isEqualTo("disposed");
    }

    @Test
    void legacyOrphanRemainsReservedUntilExplicitRecovery() {
        Document orphan = new Document("_id", PAYMENT).append("owner", "stopped-holder")
                .append("acquiredAt", Date.from(START));
        mongo.getCollection(COLLECTION).insertOne(orphan);

        assertBusy(() -> contender.run(PAYMENT, MongoExclusiveOperationTest::unexpectedAction));
        assertThat(reservation(PAYMENT)).isEqualTo(orphan);

        // Simulate the final recovery step after stopping the holder and reconciling.
        assertThat(mongo.getCollection(COLLECTION)
                .deleteOne(new Document("_id", PAYMENT).append("owner", "stopped-holder"))
                .getDeletedCount()).isEqualTo(1);
        assertThat(contender.run(PAYMENT, () -> "recovered")).isEqualTo("recovered");
    }

    @Test
    void failedNestedAcquisitionPreservesReentrancyAndAnActionErrorReleasesTheKey() {
        assertThatThrownBy(() -> holder.run(PAYMENT, () -> {
            contender.run(CONSENT, () -> {
                assertBusy(() -> holder.run(CONSENT, MongoExclusiveOperationTest::unexpectedAction));
                assertThat(holder.run(PAYMENT, () -> "reentrant")).isEqualTo("reentrant");
                assertBusy(() -> contender.run(PAYMENT, MongoExclusiveOperationTest::unexpectedAction));
                return null;
            });
            throw new IllegalArgumentException("failed action");
        })).isInstanceOf(IllegalArgumentException.class).hasMessage("failed action");

        assertThat(contender.run(PAYMENT, () -> "available")).isEqualTo("available");
        assertThat(holder.run(CONSENT, () -> "available")).isEqualTo("available");
    }

    private Document reservation(String key) {
        return mongo.getCollection(COLLECTION).find(new Document("_id", key)).first();
    }

    private static void assertBusy(Supplier<?> attempt) {
        assertThatThrownBy(attempt::get).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("another operation is in progress");
    }

    private static Object unexpectedAction() {
        throw new AssertionError("the protected action must not run while the key is reserved");
    }
}
