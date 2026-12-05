package br.com.urbana.connect.application.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "urbana.payments")
public class PaymentProperties {
    private String briefingBaseUrl = "http://localhost:3000";
    private Asaas asaas = new Asaas();
    private PocApi pocApi = new PocApi();

    public String getBriefingBaseUrl() {
        return briefingBaseUrl;
    }

    public void setBriefingBaseUrl(String briefingBaseUrl) {
        this.briefingBaseUrl = briefingBaseUrl;
    }

    public Asaas getAsaas() {
        return asaas;
    }

    public void setAsaas(Asaas asaas) {
        this.asaas = asaas;
    }

    public PocApi getPocApi() {
        return pocApi;
    }

    public void setPocApi(PocApi pocApi) {
        this.pocApi = pocApi;
    }

    public static class Asaas {
        private boolean enabled;
        private String transport = "http";
        private String baseUrl = "https://api-sandbox.asaas.com";
        private String proxyUrl = "";
        private String apiKey = "";
        private String customerId = "";
        private String webhookToken = "";
        private String userAgent = "urbana-connect/1.0";
        private Duration timeout = Duration.ofSeconds(10);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getTransport() {
            return transport;
        }

        public void setTransport(String transport) {
            this.transport = transport;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getProxyUrl() {
            return proxyUrl;
        }

        public void setProxyUrl(String proxyUrl) {
            this.proxyUrl = proxyUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getCustomerId() {
            return customerId;
        }

        public void setCustomerId(String customerId) {
            this.customerId = customerId;
        }

        public String getWebhookToken() {
            return webhookToken;
        }

        public void setWebhookToken(String webhookToken) {
            this.webhookToken = webhookToken;
        }

        public String getUserAgent() {
            return userAgent;
        }

        public void setUserAgent(String userAgent) {
            this.userAgent = userAgent;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }
    }

    public static class PocApi {
        private boolean enabled;
        private String token = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }
    }
}
