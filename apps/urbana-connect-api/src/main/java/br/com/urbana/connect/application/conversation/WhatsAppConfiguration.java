package br.com.urbana.connect.application.conversation;

import br.com.urbana.connect.domain.conversation.port.out.ConversationContentGateway;
import br.com.urbana.connect.domain.conversation.port.out.ConversationGateway;
import br.com.urbana.connect.domain.conversation.port.out.ConversationMessageGateway;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import br.com.urbana.connect.infrastructure.whatsapp.WhatsAppCloudApiGateway;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class WhatsAppConfiguration {

    @Bean("whatsAppRestClient")
    public RestClient whatsAppRestClient(
            RestClient.Builder builder,
            @Value("${whatsapp.api.base-url:https://graph.facebook.com}") String baseUrl,
            @Value("${whatsapp.api.proxy-url:}") String proxyUrl,
            @Value("${whatsapp.api.timeout:15s}") Duration timeout) {
        return builder.clone()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory(timeout, proxyUrl))
                .build();
    }

    private static JdkClientHttpRequestFactory requestFactory(Duration timeout, String proxyUrl) {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("WhatsApp timeout must be positive");
        }
        HttpClient.Builder httpClient = HttpClient.newBuilder().connectTimeout(timeout);
        if (proxyUrl != null && !proxyUrl.isBlank()) {
            httpClient.proxy(ProxySelector.of(proxyAddress(proxyUrl)));
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient.build());
        factory.setReadTimeout(timeout);
        return factory;
    }

    private static InetSocketAddress proxyAddress(String value) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("WhatsApp proxy URL must be http://host:port");
        }
        if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getUserInfo() != null
                || (!uri.getPath().isEmpty() && !"/".equals(uri.getPath()))
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("WhatsApp proxy URL must be http://host:port");
        }
        return InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort());
    }

    @Bean
    public WhatsAppMessageGateway whatsAppMessageGateway(
            @Qualifier("whatsAppRestClient") RestClient whatsAppRestClient,
            ConversationGateway conversationGateway,
            ConversationMessageGateway conversationMessageGateway,
            ConversationContentGateway conversationContentGateway,
            @Value("${whatsapp.api.phone-number-id:}") String phoneNumberId,
            @Value("${whatsapp.api.access-token:}") String accessToken) {
        return new WhatsAppCloudApiGateway(
            whatsAppRestClient,
            phoneNumberId,
            accessToken,
            conversationGateway,
            conversationMessageGateway,
            conversationContentGateway
        );
    }
}
