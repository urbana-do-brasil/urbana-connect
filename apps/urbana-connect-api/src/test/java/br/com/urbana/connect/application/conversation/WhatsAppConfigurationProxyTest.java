package br.com.urbana.connect.application.conversation;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhatsAppConfigurationProxyTest {

    private final WhatsAppConfiguration configuration = new WhatsAppConfiguration();

    @Test
    void rejectsProxyWithoutHttpScheme() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configuration.whatsAppRestClient(RestClient.builder(), "https://graph.facebook.com",
                        "graph.facebook.com:3128", Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("WhatsApp proxy URL"));
    }

    @Test
    void rejectsProxyWithPath() {
        assertThrows(IllegalArgumentException.class,
                () -> configuration.whatsAppRestClient(RestClient.builder(), "https://graph.facebook.com",
                        "http://proxy:3128/extra", Duration.ofSeconds(5)));
    }

    @Test
    void rejectsNonPositiveTimeout() {
        assertThrows(IllegalArgumentException.class,
                () -> configuration.whatsAppRestClient(RestClient.builder(), "https://graph.facebook.com",
                        "", Duration.ZERO));
    }

    @Test
    void sendsGraphApiRequestsThroughConfiguredProxy() throws Exception {
        AtomicReference<String> requestLine = new AtomicReference<>();
        try (ServerSocket proxy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread server = new Thread(() -> {
                try (Socket socket = proxy.accept()) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    requestLine.set(reader.readLine());
                    OutputStream output = socket.getOutputStream();
                    output.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    output.flush();
                } catch (Exception ignored) {
                    // The assertion below reports whether the proxy was reached.
                }
            });
            server.start();

            RestClient client = configuration.whatsAppRestClient(RestClient.builder(),
                    "https://graph.facebook.com", "http://127.0.0.1:" + proxy.getLocalPort(),
                    Duration.ofSeconds(5));
            assertThrows(Exception.class, () -> client.get().uri("/v21.0/me").retrieve().toBodilessEntity());
            server.join(5_000);

            assertEquals("CONNECT graph.facebook.com:443 HTTP/1.1", requestLine.get());
        }
    }
}
