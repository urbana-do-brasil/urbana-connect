package br.com.urbana.connect.application.config;

import org.bson.Document;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.index.MongoPersistentEntityIndexResolver;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

/** Ensures Mongo indexes declared by the persistence documents exist at startup. */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
public class MongoIndexConfiguration {

    private static final Document OPEN_JOINT_CHARGE_FILTER = Document.parse(
            "{ 'current': true, 'status': { '$in': ['PENDING_CREATION', 'AWAITING_PAYMENT', 'REVIEW_REQUIRED'] } }");

    @Bean
    ApplicationRunner mongoIndexInitializer(MongoTemplate mongoTemplate, MongoMappingContext mappingContext) {
        return args -> {
            MongoPersistentEntityIndexResolver resolver = new MongoPersistentEntityIndexResolver(mappingContext);

            try {
                migrateConversationOrdersToMultiplePurchases(mongoTemplate);
                migrateJointChargeCurrentIndex(mongoTemplate);
                mappingContext.getPersistentEntities().stream()
                        .filter(entity -> entity.getType().isAnnotationPresent(
                                org.springframework.data.mongodb.core.mapping.Document.class))
                        .flatMap(entity -> resolver.resolveIndexForEntity(entity).stream())
                        .forEach(index -> mongoTemplate.indexOps(index.getCollection()).ensureIndex(index));
            } catch (RuntimeException exception) {
                throw new IllegalStateException(
                        "Mongo index provisioning failed; application startup cannot continue", exception);
            }
        };
    }

    /**
     * A conversation may now own more than one purchase (an already paid order
     * plus a new one). Remove the legacy unique conversation index before the
     * non-unique index is ensured; existing order documents stay untouched.
     */
    static void migrateConversationOrdersToMultiplePurchases(MongoTemplate mongoTemplate) {
        IndexOperations orderIndexes = mongoTemplate.indexOps("reception_contracting_orders");
        for (IndexInfo index : orderIndexes.getIndexInfo()) {
            if (index.isUnique() && isSingleAscendingField(index, "conversationId")) {
                orderIndexes.dropIndex(index.getName());
            }
        }
    }

    /**
     * Only one open current joint charge may exist per contact, while released
     * charges stay current for briefing and history lookups. Replace the old
     * {@code current: true} unique partial index with one restricted to open
     * statuses before the new index is ensured.
     */
    static void migrateJointChargeCurrentIndex(MongoTemplate mongoTemplate) {
        IndexOperations chargeIndexes = mongoTemplate.indexOps("joint_charges");
        for (IndexInfo index : chargeIndexes.getIndexInfo()) {
            if (!index.isUnique() || !isSingleAscendingField(index, "contactId")) {
                continue;
            }
            String existingFilter = index.getPartialFilterExpression();
            if (existingFilter == null || !OPEN_JOINT_CHARGE_FILTER.equals(Document.parse(existingFilter))) {
                chargeIndexes.dropIndex(index.getName());
            }
        }
    }

    private static boolean isSingleAscendingField(IndexInfo index, String field) {
        return index.getIndexFields().size() == 1
                && field.equals(index.getIndexFields().getFirst().getKey())
                && Sort.Direction.ASC == index.getIndexFields().getFirst().getDirection();
    }
}
