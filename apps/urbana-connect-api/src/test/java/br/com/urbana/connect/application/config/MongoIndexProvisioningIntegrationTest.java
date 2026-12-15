package br.com.urbana.connect.application.config;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "spring.data.mongodb.auto-index-creation=false")
@Testcontainers
class MongoIndexProvisioningIntegrationTest {

    @Container
    static final MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("pee104-indexes"));
    }

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private MongoMappingContext mappingContext;

    @Test
    void provisionsReceptionMessageIdentityIndexesWhenAutoCreationIsDisabled() {
        List<Document> indexes = mongoTemplate.getCollection("reception_messages")
                .listIndexes()
                .into(new ArrayList<>());

        Document providerMessageIdIndex = indexWithKey(indexes, "providerMessageId");
        assertThat(providerMessageIdIndex).isNotNull();
        assertThat(providerMessageIdIndex.getBoolean("unique", false)).isTrue();
        assertThat(providerMessageIdIndex.getBoolean("sparse", false)).isTrue();

        Document eventIdIndex = indexWithKey(indexes, "eventId");
        assertThat(eventIdIndex).isNotNull();
        assertThat(eventIdIndex.getBoolean("unique", false)).isTrue();
    }

    @Test
    void provisionsJointChargeIndexesWhenAutoCreationIsDisabled() {
        List<Document> indexes = mongoTemplate.getCollection("joint_charges")
                .listIndexes()
                .into(new ArrayList<>());

        Document currentContactIndex = indexWithKey(indexes, "contactId");
        assertThat(currentContactIndex).isNotNull();
        assertThat(currentContactIndex.getBoolean("unique", false)).isTrue();
        assertThat(currentContactIndex.get("partialFilterExpression", Document.class))
                .isEqualTo(Document.parse("{ 'current': true, 'status': { '$in': ['PENDING_CREATION', 'AWAITING_PAYMENT', 'REVIEW_REQUIRED'] } }"));

        Document providerChargeIndex = indexWithKey(indexes, "providerChargeId");
        assertThat(providerChargeIndex).isNotNull();
        assertThat(providerChargeIndex.getBoolean("unique", false)).isTrue();
        assertThat(providerChargeIndex.getBoolean("sparse", false)).isTrue();

        Document tokenIndex = indexes.stream()
                .filter(index -> new Document("items.briefingTokenHash", 1).equals(index.get("key")))
                .findFirst()
                .orElse(null);
        assertThat(tokenIndex).isNotNull();
        assertThat(tokenIndex.getBoolean("unique", false)).isTrue();
    }

    @Test
    void provisionsSchedulingHandoffRevisionIndexWhenAutoCreationIsDisabled() {
        List<Document> indexes = mongoTemplate.getCollection("unit_scheduling_handoffs")
                .listIndexes()
                .into(new ArrayList<>());

        Document revisionIndex = indexWithKey(indexes, "briefingRevisionKey");
        assertThat(revisionIndex).isNotNull();
        assertThat(revisionIndex.getBoolean("unique", false)).isTrue();
    }


    @Test
    void migratesLegacyConversationAndJointChargeIndexesWithoutFailingOnExistingData() throws Exception {
        mongoTemplate.dropCollection("reception_contracting_orders");
        mongoTemplate.indexOps("reception_contracting_orders").ensureIndex(
                new Index().on("conversationId", Sort.Direction.ASC).unique().named("conversationId_1"));
        mongoTemplate.getCollection("reception_contracting_orders").insertOne(
                new Document("_id", "order-1").append("conversationId", "conversation-1"));

        mongoTemplate.dropCollection("joint_charges");
        mongoTemplate.indexOps("joint_charges").ensureIndex(new Index()
                .on("contactId", Sort.Direction.ASC).unique().named("contactId_1")
                .partial(PartialIndexFilter.of(Document.parse("{ 'current': true }"))));
        mongoTemplate.getCollection("joint_charges").insertOne(
                new Document("_id", "released-joint").append("contactId", "contact-1")
                        .append("idempotencyKey", "released-joint-idempotency")
                        .append("current", true).append("status", "RELEASED"));

        new MongoIndexConfiguration().mongoIndexInitializer(mongoTemplate, mappingContext).run(null);

        IndexInfo orderIndex = mongoTemplate.indexOps("reception_contracting_orders")
                .getIndexInfo().stream()
                .filter(index -> index.getIndexFields().size() == 1
                        && "conversationId".equals(index.getIndexFields().getFirst().getKey()))
                .findFirst().orElseThrow();
        assertThat(orderIndex.isUnique()).isFalse();
        mongoTemplate.getCollection("reception_contracting_orders").insertOne(
                new Document("_id", "order-2").append("conversationId", "conversation-1"));
        assertThat(mongoTemplate.getCollection("reception_contracting_orders").countDocuments()).isEqualTo(2);

        List<Document> jointIndexes = mongoTemplate.getCollection("joint_charges")
                .listIndexes().into(new ArrayList<>());
        Document jointContactIndex = indexWithKey(jointIndexes, "contactId");
        assertThat(jointContactIndex).isNotNull();
        assertThat(jointContactIndex.getBoolean("unique", false)).isTrue();
        assertThat(jointContactIndex.get("partialFilterExpression", Document.class))
                .isEqualTo(Document.parse("{ 'current': true, 'status': { '$in': ['PENDING_CREATION', 'AWAITING_PAYMENT', 'REVIEW_REQUIRED'] } }"));
        mongoTemplate.getCollection("joint_charges").insertOne(
                new Document("_id", "new-joint").append("contactId", "contact-1")
                        .append("idempotencyKey", "new-joint-idempotency")
                        .append("current", true).append("status", "PENDING_CREATION"));
        assertThat(mongoTemplate.getCollection("joint_charges").countDocuments()).isEqualTo(2);
    }

    private static Document indexWithKey(List<Document> indexes, String field) {
        return indexes.stream()
                .filter(index -> new Document(field, 1).equals(index.get("key")))
                .findFirst()
                .orElse(null);
    }
}
