package br.com.urbana.connect.interfaces.rest;

import br.com.urbana.connect.application.conversation.ConversationFlowService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Framework proof that a missing, separately configured Meta App Secret
 * rejects the webhook before any address or chat side effect while private
 * briefing authentication is enabled.
 */
@SpringBootTest(properties = {
        "urbana.payments.asaas.enabled=true",
        "urbana.payments.asaas.transport=fake",
        "urbana.payments.asaas.customer-id=cus_test_sandbox",
        "urbana.payments.asaas.api-key=test-api-key-not-used",
        "urbana.payments.asaas.webhook-token=test-webhook-token-0123456789abcdef",
        "whatsapp.webhook.verify-token=test-subscribe-verify-token",
        "whatsapp.webhook.app-secret="
})
@AutoConfigureMockMvc
@Testcontainers
class BriefingWebhookSignatureFailClosedIntegrationTest {
    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("mvp73-signature"));
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private MongoTemplate mongoTemplate;

    @MockitoBean
    private ConversationFlowService conversationFlowService;

    @Test
    void missingAppSecretRejectsPostBeforeAddressMappingOrChat() throws Exception {
        mvc.perform(post("/api/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "object":"whatsapp_business_account",
                                  "entry":[{"changes":[{"value":{"messages":[{
                                    "id":"wamid-unsigned-fail-closed",
                                    "from":"5511999999999",
                                    "type":"text",
                                    "text":{"body":"Olá"}
                                  }]}}]}]
                                }
                                """))
                .andExpect(status().isForbidden());

        assertThat(mongoTemplate.getCollection("reception_channel_addresses").countDocuments()).isZero();
        verifyNoInteractions(conversationFlowService);
    }

    @Test
    void missingAppSecretDoesNotBreakTheGetChallenge() throws Exception {
        mvc.perform(get("/api/webhook")
                        .param("hub.mode", "subscribe")
                        .param("hub.verify_token", "test-subscribe-verify-token")
                        .param("hub.challenge", "challenge-value"))
                .andExpect(status().isOk())
                .andExpect(content().string("challenge-value"));
    }
}
