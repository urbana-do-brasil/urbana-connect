package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "operator.identity.enabled=false",
        "operator.panel.enabled=true",
        "operator.panel.api-token=legacy-shared-token",
        "operator.panel.notifications.enabled=false",
        "hermes.poc.enabled=true",
        "hermes.poc.batch-flush-interval=24h"
})
@AutoConfigureMockMvc
@Testcontainers
class OperatorLegacyFunctionalIntegrationTest {
    private static final String CONVERSATIONS = "/api/operator/conversations";

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-legacy-functional"));
    }

    @MockitoBean
    WhatsAppMessageGateway whatsAppMessageGateway;

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired ApplicationContext context;

    @Test
    void keepsTheLegacySharedTokenSurfaceFunctionalWhenIndividualIdentityIsDisabled() throws Exception {
        assertThat(context.getBeansOfType(OperatorIdentity.class)).isEmpty();
        assertThat(context.getBeansOfType(OperatorConversationController.class)).isEmpty();
        assertThat(context.getBeansOfType(OperatorLegacyReconciliationController.class)).isEmpty();
        Instant now = Instant.parse("2026-12-23T12:00:00Z");
        mongoTemplate.insert(new Document("_id", "conv-legacy-functional")
                .append("contactId", "poc:legacy-functional")
                .append("mode", "HUMAN")
                .append("commercialStage", "ICP")
                .append("selectedService", "DECOR_INTERIORES")
                .append("termsStatus", "NOT_PRESENTED")
                .append("paymentStatus", "NOT_STARTED")
                .append("handoffReason", "dúvida técnica")
                .append("createdAt", now)
                .append("updatedAt", now)
                .append("version", 1)
                .append("resumeStatus", "NONE")
                .append("resumeBoundarySequence", 0), "reception_conversations");

        mvc.perform(post(CONVERSATIONS + "/poc:legacy-functional/assume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(CONVERSATIONS + "/poc:legacy-functional/assume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactId").value("poc:legacy-functional"))
                .andExpect(jsonPath("$.status").value("ASSUMED"))
                .andExpect(jsonPath("$.duplicate").value(false));
        mvc.perform(post(CONVERSATIONS + "/poc:legacy-functional/assume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
        mvc.perform(get(CONVERSATIONS)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversations[0].contactId").value("poc:legacy-functional"))
                .andExpect(jsonPath("$.conversations[0].status").value("ASSUMED"));
        verifyNoInteractions(whatsAppMessageGateway);
    }
}
