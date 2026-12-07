package br.com.urbana.connect.application.conversation;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhatsAppConfigurationProxyTest {

    private final WhatsAppConfiguration configuration = new WhatsAppConfiguration();

    @Test
    void rejectsInvalidProxyBeforeBuildingTheClient() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configuration.whatsAppRestClient(RestClient.builder(), "https://graph.facebook.com",
                        "https://proxy.invalid:3128", Duration.ofSeconds(5)));

        assertTrue(error.getMessage().contains("WhatsApp proxy URL"));
    }
}
