package br.com.urbana.connect.application.notice;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Opt-in Meta Graph transport configuration. Nothing here is read while
 * {@code urbana.notices.transport} is {@code disabled}; the production client
 * always targets the fixed HTTPS Graph host and never an environment-supplied
 * base URL.
 */
@ConfigurationProperties(prefix = "urbana.notices.meta")
public class MetaNoticeTransportProperties {
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private String apiVersion = "v25.0";
    private String phoneNumberId = "";
    private String accessToken = "";
    private Duration connectTimeout = DEFAULT_CONNECT_TIMEOUT;
    private Duration requestTimeout = DEFAULT_REQUEST_TIMEOUT;

    public String getApiVersion() {
        return apiVersion;
    }

    public void setApiVersion(String apiVersion) {
        this.apiVersion = apiVersion == null ? "" : apiVersion.trim();
    }

    public String getPhoneNumberId() {
        return phoneNumberId;
    }

    public void setPhoneNumberId(String phoneNumberId) {
        this.phoneNumberId = phoneNumberId == null ? "" : phoneNumberId.trim();
    }

    public String getAccessToken() {
        return accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken == null ? "" : accessToken;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    /** Never include the access token in a log line or diagnostics dump. */
    @Override
    public String toString() {
        return "MetaNoticeTransportProperties[apiVersion=" + apiVersion + "]";
    }
}
