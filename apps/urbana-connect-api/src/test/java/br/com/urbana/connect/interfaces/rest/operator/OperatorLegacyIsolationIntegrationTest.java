package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorPanelService;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import jakarta.servlet.http.Cookie;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "operator.identity.enabled=true",
        "operator.identity.origin=https://panel.example.test",
        "operator.panel.enabled=true",
        "operator.panel.api-token=legacy-shared-token",
        "operator.panel.notifications.enabled=false",
        "hermes.poc.enabled=true",
        "hermes.poc.batch-flush-interval=24h"
})
@AutoConfigureMockMvc
@Testcontainers
class OperatorLegacyIsolationIntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-isolation"));
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired OperatorIdentity identity;
    @Autowired ApplicationContext context;

    @Test
    void keepsTheLegacyControllerIsolatedWhenIndividualIdentityIsEnabled() throws Exception {
        assertThat(context.getBeansOfType(OperatorPanelController.class)).isEmpty();
        assertThat(context.getBeansOfType(OperatorPanelService.class)).isEmpty();
        identity.bootstrapCeo("ceo@example.test", "CEO de teste", "example long test password");
        Instant now = Instant.parse("2026-12-23T12:00:00Z");
        mongoTemplate.insert(new Document("_id", "conv-isolation")
                .append("contactId", "poc:isolation")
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

        mvc.perform(get("/api/operator/conversations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer legacy-shared-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));

        ResultActions login = mvc.perform(post(SESSION)
                        .header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType("application/json")
                        .content("{\"email\":\"ceo@example.test\",\"password\":\"example long test password\"}"))
                .andExpect(status().isOk());
        String header = login.andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        Cookie cookie = new Cookie("__Host-urbana-operator",
                header.split(";", 2)[0].split("=", 2)[1]);

        mvc.perform(get("/api/operator/conversations").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversations[0].contactId").value("poc:isolation"));
    }
}
