package br.com.urbana.connect.application.config;

import org.bson.Document;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.index.MongoPersistentEntityIndexResolver;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

import java.util.List;

/** Ensures Mongo indexes declared by the persistence documents exist at startup. */
@Configuration(proxyBeanMethods = false)
@Profile("!test")
public class MongoIndexConfiguration {

    @Bean
    ApplicationRunner mongoIndexInitializer(MongoTemplate mongoTemplate, MongoMappingContext mappingContext) {
        return args -> {
            MongoPersistentEntityIndexResolver resolver = new MongoPersistentEntityIndexResolver(mappingContext);

            try {
                migrateConversationOrdersToMultiplePurchases(mongoTemplate);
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
    private static void migrateConversationOrdersToMultiplePurchases(MongoTemplate mongoTemplate) {
        IndexOperations orderIndexes = mongoTemplate.indexOps("reception_contracting_orders");
        List<org.springframework.data.mongodb.core.index.IndexInfo> existing = orderIndexes.getIndexInfo();
        for (org.springframework.data.mongodb.core.index.IndexInfo index : existing) {
            if (index.isUnique() && new Document("conversationId", 1).equals(index.getIndexFields())) {
                orderIndexes.dropIndex(index.getName());
            }
        }
    }
}
