package br.com.urbana.connect.infrastructure.http;

import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Builds the HTTP client used by the homologation egress proxies. The host has
 * no direct internet access, so external providers are reached through the
 * dedicated Squid proxy declared in the Compose overlay.
 */
public final class EgressProxy {

    private EgressProxy() {
    }

    public static JdkClientHttpRequestFactory requestFactory(Duration timeout, String proxyUrl, String component) {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException(component + " timeout must be positive");
        }
        HttpClient.Builder httpClient = HttpClient.newBuilder().connectTimeout(timeout);
        if (proxyUrl != null && !proxyUrl.isBlank()) {
            httpClient.proxy(ProxySelector.of(proxyAddress(proxyUrl, component)));
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient.build());
        factory.setReadTimeout(timeout);
        return factory;
    }

    private static InetSocketAddress proxyAddress(String value, String component) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(component + " proxy URL must be http://host:port");
        }
        if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getUserInfo() != null
                || (!uri.getPath().isEmpty() && !"/".equals(uri.getPath()))
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException(component + " proxy URL must be http://host:port");
        }
        return InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort());
    }
}
