package br.com.urbana.connect.infrastructure.whatsapp;

import br.com.urbana.connect.domain.conversation.model.ConversationContentKey;
import br.com.urbana.connect.domain.conversation.model.ConversationMessage;
import br.com.urbana.connect.domain.conversation.model.ConversationStep;
import br.com.urbana.connect.domain.conversation.port.out.ConversationContentGateway;
import br.com.urbana.connect.domain.conversation.port.out.ConversationGateway;
import br.com.urbana.connect.domain.conversation.port.out.ConversationMessageGateway;
import br.com.urbana.connect.domain.conversation.model.Conversation;
import br.com.urbana.connect.domain.servicecatalog.model.ServiceCatalogItem;
import br.com.urbana.connect.domain.servicecatalog.model.ServiceType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class WhatsAppCloudApiGatewayTest {

    @ParameterizedTest
    @CsvSource({
        "558391234567, 5583991234567",
        "+558381234567, +5583981234567",
        "5583991234567, 5583991234567",
        "558331234567, 558331234567",
        "447911123456, 447911123456"
    })
    void sendsTextToTheExpectedCloudApiRecipient(String conversationPhoneNumber, String recipient) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");
        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.to").value(recipient))
                .andRespond(withSuccess());

        gateway.sendTextMessage(conversationPhoneNumber, "Mensagem de teste");

        server.verify();
    }

    @ExtendWith(OutputCaptureExtension.class)
    @Test
    void shouldLogSendFailureWithMessageTypeAndDestination(CapturedOutput output) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> gateway.sendGreeting("+5583999999999"))
            .isInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(org.springframework.web.client.RestClientException.class);

        assertThat(output.getOut()).contains("Falha ao enviar mensagem WhatsApp: type=GREETING destination=+5583***9999");
        server.verify();
    }

    @Test
    void shouldSendGreetingButtonsToWhatsAppCloudApi() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().json("""
                {
                  "messaging_product": "whatsapp",
                  "to": "+5583999999999",
                  "type": "interactive",
                  "interactive": {
                    "type": "button",
                    "body": {
                      "text": "Olá! Tudo bem?\\n\\nNossas boas-vindas! 💜\\n\\nSou a Urba e irei te atender hoje. 😃\\n\\nPrecisa de ajuda para encontrar o serviço perfeito para você?"
                    },
                    "action": {
                      "buttons": [
                        {
                          "type": "reply",
                          "reply": {
                            "id": "YES_HELP",
                            "title": "Preciso de ajuda"
                          }
                        },
                        {
                          "type": "reply",
                          "reply": {
                            "id": "NO_HELP",
                            "title": "Já sei o que quero"
                          }
                        }
                      ]
                    }
                  }
                }
                """))
            .andRespond(withSuccess());

        gateway.sendGreeting("+5583999999999");

        server.verify();
    }

    @Test
    void shouldSendGuidedTriageListToWhatsAppCloudApi() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().json("""
                {
                  "messaging_product": "whatsapp",
                  "to": "+5583999999999",
                  "type": "interactive",
                  "interactive": {
                    "type": "list",
                    "body": {
                      "text": "Das opções abaixo, qual você se identifica mais?"
                    },
                    "action": {
                      "button": "Ver opções",
                      "sections": [
                        {
                          "rows": [
                            {
                              "id": "DECOR",
                              "title": "🛋️ Decor",
                              "description": "Quero renovar meu espaço interno sem gastar muito, nada de quebra-que..."
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
                """))
            .andRespond(withSuccess());

        gateway.sendGuidedTriageOptions("+5583999999999", List.of(decor()));

        server.verify();
    }

    @Test
    void shouldSendServicePresentationButtonsToWhatsAppCloudApi() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().json("""
                {
                  "messaging_product": "whatsapp",
                  "to": "+5583999999999",
                  "type": "interactive",
                  "interactive": {
                    "type": "button",
                    "body": {
                      "text": "Acho que encontramos o serviço certo para você! 😃\\n\\nPara espaços de até 20m², temos a Decor 🛋️\\n\\nCriamos uma solução de espaço, de acordo com seu estilo e orçamento.\\n\\nInclusive, se você coloca a mão na massa, para economizar, criamos uma solução faça você mesmo, com vídeos e tutoriais.\\n\\nR$ 400,00 por ambiente\\n\\nEra isso que você estava buscando?"
                    },
                    "action": {
                      "buttons": [
                        {
                          "type": "reply",
                          "reply": {
                            "id": "CONFIRM_SERVICE",
                            "title": "Sim, é isso"
                          }
                        },
                        {
                          "type": "reply",
                          "reply": {
                            "id": "RESELECT_SERVICE",
                            "title": "Não, refazer"
                          }
                        }
                      ]
                    }
                  }
                }
                """))
            .andRespond(withSuccess());

        gateway.sendServicePresentation("+5583999999999", decor());

        server.verify();
    }

    @Test
    void shouldSendTermsOfUseTextMessage() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().string(containsString("\"type\":\"interactive\"")))
            .andExpect(content().string(containsString("o último check é no nosso Termo de Uso")))
            .andExpect(content().string(containsString("Dá uma olhadinha nele")))
            .andExpect(content().string(containsString("você aceita seguir com o termo?")))
            .andExpect(content().string(containsString("\"id\":\"TERMS_ACCEPT\"")))
            .andExpect(content().string(containsString("\"title\":\"Sim\"")))
            .andExpect(content().string(containsString("\"id\":\"TERMS_DECLINE\"")))
            .andExpect(content().string(containsString("\"title\":\"Não\"")))
            .andRespond(withSuccess());

        gateway.sendTermsOfUse("+5583999999999");

        server.verify();
    }

    @Test
    void shouldTruncateConfiguredTermsTextToMetaInteractiveLimit() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ConversationContentGateway conversationContentGateway = mock(ConversationContentGateway.class);
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(
            builder.build(),
            "phone-number-id",
            "access-token",
            null,
            null,
            conversationContentGateway
        );
        String overlongTermsText = "A".repeat(1100);
        String expectedTruncated = "A".repeat(1021) + "...";

        when(conversationContentGateway.findActiveValue(ConversationContentKey.TERMS_TEXT))
            .thenReturn(Optional.of(overlongTermsText));

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().string(containsString(expectedTruncated)))
            .andRespond(withSuccess());

        gateway.sendTermsOfUse("+5583999999999");

        server.verify();
    }

    @Test
    void shouldSendPaymentMethodButtons() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().json("""
                {
                  "messaging_product": "whatsapp",
                  "to": "+5583999999999",
                  "type": "interactive",
                  "interactive": {
                    "type": "button",
                    "body": {
                      "text": "Você irá realizar o pagamento via PIX ou cartão de crédito?"
                    },
                    "action": {
                      "buttons": [
                        {
                          "type": "reply",
                          "reply": {
                            "id": "PAYMENT_PIX",
                            "title": "PIX"
                          }
                        },
                        {
                          "type": "reply",
                          "reply": {
                            "id": "PAYMENT_CARD",
                            "title": "Cartão"
                          }
                        }
                      ]
                    }
                  }
                }
                """))
            .andRespond(withSuccess());

        gateway.sendPaymentMethodOptions("+5583999999999");

        server.verify();
    }

    @Test
    void shouldSendPaymentLinkMessage() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().string(containsString("\"type\":\"text\"")))
            .andExpect(content().string(containsString("Para efetuar o pagamento para a")))
            .andExpect(content().string(containsString("Decor")))
            .andExpect(content().string(containsString("https://mpago.la/1TbJFYx")))
            .andRespond(withSuccess());

        gateway.sendPaymentLink("+5583999999999", decor());

        server.verify();
    }

    @Test
    void shouldSendClosingMessage() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().string(containsString("Assim que o pagamento for confirmado")))
            .andRespond(withSuccess());

        gateway.sendClosingMessage("+5583999999999");

        server.verify();
    }

    @Test
    void shouldSendHumanHandoffAcknowledgement() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().string(containsString("Iremos repassar sua dúvida para nossa equipe")))
            .andRespond(withSuccess());

        gateway.sendHumanHandoffAcknowledgement("+5583999999999");

        server.verify();
    }

    @Test
    void sendsPrivateCredentialsWithoutWritingToOutboundHistory() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ConversationGateway conversations = mock(ConversationGateway.class);
        ConversationMessageGateway messages = mock(ConversationMessageGateway.class);
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(),
                "phone-number-id", "access-token", conversations, messages,
                mock(ConversationContentGateway.class));
        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.to").value("5583991234567"))
                .andExpect(content().string(containsString("Código: 123456")))
                .andRespond(withSuccess());

        gateway.sendPrivateTextMessage("558391234567", "Código: 123456");

        server.verify();
        verifyNoInteractions(conversations, messages);
    }

    @Test
    void shouldUseConfiguredGreetingAndPersistOutboundMessage() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ConversationGateway conversationGateway = mock(ConversationGateway.class);
        ConversationMessageGateway conversationMessageGateway = mock(ConversationMessageGateway.class);
        ConversationContentGateway conversationContentGateway = mock(ConversationContentGateway.class);
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(
            builder.build(),
            "phone-number-id",
            "access-token",
            conversationGateway,
            conversationMessageGateway,
            conversationContentGateway
        );

        when(conversationContentGateway.findActiveValue(ConversationContentKey.GREETING_TEXT)).thenReturn(Optional.of("Oi, sou a Urba"));
        when(conversationGateway.findLatestByPhoneNumber("558391234567")).thenReturn(Optional.of(new Conversation(
            "conversation-1",
            "558391234567",
            br.com.urbana.connect.domain.conversation.model.ConversationStatus.ACTIVE,
            ConversationStep.GREETING,
            null,
            br.com.urbana.connect.domain.conversation.model.ConversationContext.empty(),
            java.time.Instant.parse("2026-04-28T12:00:00Z"),
            java.time.Instant.parse("2026-04-28T12:00:00Z"),
            java.time.Instant.parse("2026-04-29T12:00:00Z")
        )));
        when(conversationMessageGateway.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.to").value("5583991234567"))
            .andExpect(content().string(containsString("Oi, sou a Urba")))
            .andRespond(withSuccess());

        gateway.sendGreeting("558391234567");

        verify(conversationMessageGateway).save(any(ConversationMessage.class));
        server.verify();
    }

    @Test
    void shouldNotFailSendWhenOutboundHistoryPersistenceFails() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ConversationGateway conversationGateway = mock(ConversationGateway.class);
        ConversationMessageGateway conversationMessageGateway = mock(ConversationMessageGateway.class);
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(
            builder.build(),
            "phone-number-id",
            "access-token",
            conversationGateway,
            conversationMessageGateway,
            null
        );

        when(conversationGateway.findLatestByPhoneNumber("+5583999999999")).thenReturn(Optional.of(new Conversation(
            "conversation-1",
            "+5583999999999",
            br.com.urbana.connect.domain.conversation.model.ConversationStatus.ACTIVE,
            ConversationStep.GREETING,
            null,
            br.com.urbana.connect.domain.conversation.model.ConversationContext.empty(),
            java.time.Instant.parse("2026-04-28T12:00:00Z"),
            java.time.Instant.parse("2026-04-28T12:00:00Z"),
            java.time.Instant.parse("2026-04-29T12:00:00Z")
        )));
        doThrow(new RuntimeException("mongo down")).when(conversationMessageGateway).save(any());

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess());

        assertThatCode(() -> gateway.sendClosingMessage("+5583999999999")).doesNotThrowAnyException();

        server.verify();
    }

    @Test
    void shouldTruncateOverlongGuidedTriageFieldsToMetaLimits() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://graph.facebook.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudApiGateway gateway = new WhatsAppCloudApiGateway(builder.build(), "phone-number-id", "access-token");

        server.expect(requestTo("https://graph.facebook.com/v18.0/phone-number-id/messages"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().string(containsString("\"button\":\"Ver opções\"")))
            .andExpect(content().string(containsString("\"title\":\"X Decor com um nome m...\"")))
            .andExpect(content().string(containsString(
                "\"description\":\"Quero renovar meu espaço interno sem gastar muito, nada de quebra-que...\""
            )))
            .andRespond(withSuccess());

        gateway.sendGuidedTriageOptions("+5583999999999", List.of(new ServiceCatalogItem(
            ServiceType.DECOR,
            "Decor com um nome muito grande",
            "X",
            "Quero renovar meu espaço interno sem gastar muito, nada de quebra-quebra.",
            "Apresentação",
            new BigDecimal("400.00"),
            "https://mpago.la/1TbJFYx",
            "https://forms.gle/W4zBPwusPZeJ2cnD7",
            true
        )));

        server.verify();
    }

    private ServiceCatalogItem decor() {
        return new ServiceCatalogItem(
            ServiceType.DECOR,
            "Decor",
            "🛋️",
            "Quero renovar meu espaço interno sem gastar muito, nada de quebra-quebra.",
            "Para espaços de até 20m², temos a Decor 🛋️\n\nCriamos uma solução de espaço, de acordo com seu estilo e orçamento.\n\nInclusive, se você coloca a mão na massa, para economizar, criamos uma solução faça você mesmo, com vídeos e tutoriais.",
            new BigDecimal("400.00"),
            "https://mpago.la/1TbJFYx",
            "https://forms.gle/W4zBPwusPZeJ2cnD7",
            true
        );
    }
}
